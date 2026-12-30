package com.reservex.payment;

import java.util.UUID;

import com.reservex.db.ShortTransactions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

// Internal only. Provider success records a capture. Booking and applying it are a separate step.
@Component
class PaymentCallbacks {
    record Message(String eventId, String reference, long amount, String currency, String outcome) {}
    private record Attempt(UUID id, String status, long amount, String currency, boolean verified) {}

    private final JdbcTemplate db;
    private final ShortTransactions transactions;

    PaymentCallbacks(JdbcTemplate db, ShortTransactions transactions) {
        this.db = db;
        this.transactions = transactions;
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
        // Serialize different notification IDs for one attempt. No order or seat writes here.
        var matches = db.query("""
                SELECT p.id, p.status, p.amount_paise, p.currency,
                       EXISTS (
                           SELECT 1 FROM simulator_operations s
                           WHERE s.operation_key = 'charge/' || p.id AND s.operation_type = 'CHARGE'
                             AND s.external_ref = p.provider_ref AND s.outcome = ?
                             AND s.amount_paise = p.amount_paise AND s.currency = p.currency
                       ) AS verified
                FROM payments p WHERE p.provider = 'SIMULATOR' AND p.provider_ref = ? FOR UPDATE OF p
                """, (rs, row) -> new Attempt(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3),
                rs.getString(4), rs.getBoolean(5)), message.outcome(), message.reference());
        if (matches.isEmpty()) return;
        var attempt = matches.getFirst();
        String disposition = disposition(attempt, message);
        int inserted = db.update("""
                INSERT INTO payment_events (payment_id, external_event_id, event_type,
                    observed_amount_paise, observed_currency, disposition, processed_at)
                VALUES (?, ?, ?, ?, ?, ?, CASE WHEN ? <> 'RECEIVED' THEN clock_timestamp() END)
                ON CONFLICT (provider, external_event_id) DO NOTHING
                """, attempt.id(), message.eventId(), "CHARGE_" + message.outcome(),
                message.amount(), message.currency(), disposition, disposition);
        if (inserted == 0 || !"RECEIVED".equals(disposition)) return;

        db.update("""
                UPDATE payments SET status = ?, settled_at = clock_timestamp(), next_check_at = NULL,
                    failure_code = ?, updated_at = clock_timestamp() WHERE id = ? AND status = 'PENDING'
                """, message.outcome(), "FAILED".equals(message.outcome()) ? "SIMULATED_DECLINE" : null, attempt.id());
    }

    private static String disposition(Attempt attempt, Message message) {
        if (!attempt.verified() || attempt.amount() != message.amount() || !attempt.currency().equals(message.currency())) {
            return "REVIEW";
        }
        if ("PENDING".equals(attempt.status())) return "RECEIVED";
        return attempt.status().equals(message.outcome()) ? "DUPLICATE_EFFECT" : "REVIEW";
    }
}
