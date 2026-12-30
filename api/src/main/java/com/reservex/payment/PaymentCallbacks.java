package com.reservex.payment;

import java.sql.Timestamp;
import java.util.UUID;

import com.reservex.db.ShortTransactions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

// Internal only. Notification, financial outcome and booking decision commit together.
@Component
class PaymentCallbacks {
    record Message(String eventId, String reference, long amount, String currency, String outcome) {}
    private record Attempt(UUID id, String status, long amount, String currency, boolean verified, boolean handled) {}

    private final JdbcTemplate db;
    private final ShortTransactions transactions;
    private final BookingSettlement bookings;

    PaymentCallbacks(JdbcTemplate db, ShortTransactions transactions, BookingSettlement bookings) {
        this.db = db;
        this.transactions = transactions;
        this.bookings = bookings;
    }

    void receive(Message message) {
        if (!"SUCCEEDED".equals(message.outcome()) && !"FAILED".equals(message.outcome())) {
            throw new IllegalArgumentException("Only final outcomes can be delivered.");
        }
        transactions.run("PAYMENT_BUSY", () -> {
            recordResult(message);
            return null;
        });
    }

    private void recordResult(Message message) {
        var orders = db.queryForList("""
                SELECT order_id FROM payments WHERE provider = 'SIMULATOR' AND provider_ref = ?
                """, UUID.class, message.reference());
        if (orders.isEmpty()) return;
        var group = bookings.lock(orders.getFirst());
        var payment = db.queryForObject("""
                SELECT p.id, p.status, p.amount_paise, p.currency,
                       EXISTS (
                           SELECT 1 FROM simulator_operations s
                           WHERE s.operation_key = 'charge/' || p.id AND s.operation_type = 'CHARGE'
                             AND s.external_ref = p.provider_ref AND s.outcome = ?
                             AND s.amount_paise = p.amount_paise AND s.currency = p.currency
                       ) AS verified,
                       p.applied_at IS NOT NULL OR EXISTS (SELECT 1 FROM refunds r WHERE r.payment_id = p.id)
                FROM payments p WHERE p.provider = 'SIMULATOR' AND p.provider_ref = ? AND p.order_id = ?
                FOR UPDATE OF p
                """, (rs, row) -> new Attempt(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3),
                rs.getString(4), rs.getBoolean(5), rs.getBoolean(6)),
                message.outcome(), message.reference(), group.order());
        // The order lock serializes callbacks for this order. The unique event key also guards other orders.
        if (db.queryForObject("""
                SELECT EXISTS (SELECT FROM payment_events WHERE provider = 'SIMULATOR' AND external_event_id = ?)
                """, Boolean.class, message.eventId())) return;

        String disposition;
        Timestamp at;
        if (!payment.verified() || payment.amount() != message.amount() || !payment.currency().equals(message.currency())
                || group.total() != payment.amount() || !group.currency().equals(payment.currency())
                || (!"PENDING".equals(payment.status()) && !payment.status().equals(message.outcome()))) {
            disposition = "REVIEW";
            at = bookings.now();
        } else if (payment.handled() || "FAILED".equals(payment.status())) {
            disposition = "DUPLICATE_EFFECT";
            at = bookings.now();
        } else if ("FAILED".equals(message.outcome())) {
            disposition = "RECEIVED";
            at = bookings.now();
            db.update("""
                    UPDATE payments SET status = 'FAILED', settled_at = ?, next_check_at = NULL,
                        failure_code = 'SIMULATED_DECLINE', updated_at = ? WHERE id = ?
                    """, at, at, payment.id());
        } else {
            var decision = bookings.decide(group);
            disposition = decision.disposition();
            at = decision.at();
            // A pre-upgrade capture may already be settled but still need a booking or a refund.
            db.update("""
                    UPDATE payments SET status = 'SUCCEEDED', settled_at = coalesce(settled_at, ?),
                        applied_at = ?, next_check_at = NULL, updated_at = ? WHERE id = ?
                    """, at, "APPLIED".equals(disposition) ? at : null, at, payment.id());
            bookings.finish(group, payment.id(), decision);
        }
        db.update("""
                INSERT INTO payment_events (payment_id, external_event_id, event_type, observed_amount_paise,
                    observed_currency, disposition, received_at, processed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, payment.id(), message.eventId(), "CHARGE_" + message.outcome(),
                message.amount(), message.currency(), disposition, at, at);
    }
}
