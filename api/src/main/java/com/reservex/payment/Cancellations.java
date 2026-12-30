package com.reservex.payment;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import com.reservex.db.ShortTransactions;
import com.reservex.http.ApiFailure;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public class Cancellations {
    record Receipt(UUID orderId, String status, UUID refundId, long amountPaise, String currency, String refundStatus) {}
    private record Result(Receipt receipt, String code, String detail) {
        static Result refused(String code, String detail) {
            return new Result(null, code, detail);
        }
    }

    private final JdbcTemplate db;
    private final BookingSettlement settlement;
    private final ShortTransactions transactions;
    private final ObjectMapper json;

    Cancellations(JdbcTemplate db, BookingSettlement settlement, ShortTransactions transactions, ObjectMapper json) {
        this.db = db;
        this.settlement = settlement;
        this.transactions = transactions;
        this.json = json;
    }

    public static boolean withinCutoff(Instant decision, Instant cutoff) {
        return !decision.isAfter(cutoff);
    }

    Receipt cancel(UUID owner, UUID order, String key) {
        var result = transactions.run("CANCELLATION_BUSY", () -> once(owner, order, key));
        // Persist definitive refusals too. A retry of a request made on a hold must never cancel a later sale.
        if (result.receipt() == null) throw new ApiFailure(HttpStatus.CONFLICT, result.code(), result.detail());
        return result.receipt();
    }

    private Result once(UUID owner, UUID order, String key) {
        var claim = db.queryForList("""
                INSERT INTO idempotency_keys (user_id, operation, client_key, request_fingerprint)
                VALUES (?, 'CANCEL_BOOKING', ?, ?) ON CONFLICT (user_id, operation, client_key)
                DO NOTHING RETURNING id
                """, UUID.class, owner, key, order.toString());
        if (claim.isEmpty()) {
            return db.queryForObject("""
                    SELECT request_fingerprint, safe_result FROM idempotency_keys
                    WHERE user_id = ? AND operation = 'CANCEL_BOOKING' AND client_key = ?
                    """, (rs, row) -> {
                if (!order.toString().equals(rs.getString(1))) {
                    throw new ApiFailure(HttpStatus.CONFLICT, "KEY_REUSED", "Use a different key for another booking.");
                }
                return json.readValue(rs.getString(2), Result.class);
            }, owner, key);
        }
        if (!db.queryForObject("SELECT EXISTS (SELECT FROM orders WHERE id = ? AND customer_id = ?)",
                Boolean.class, order, owner)) {
            throw new ApiFailure(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Choose a booking from your account.");
        }
        var request = claim.getFirst();
        var result = decide(owner, order, request);
        db.update("""
                UPDATE idempotency_keys SET resource_id = ?, response_code = ?, safe_result = ?::jsonb,
                    updated_at = clock_timestamp() WHERE id = ?
                """, order, result.receipt() == null ? 409 : 200, json.writeValueAsString(result), request);
        return result;
    }

    private Result decide(UUID owner, UUID order, UUID request) {
        // Shared show lock, order, then the original allocations in inventory ID order.
        var group = settlement.lock(order);
        if ("CANCELLED".equals(group.status())) {
            return Result.refused("ALREADY_CANCELLED", "This booking was already cancelled. Check refund progress.");
        }
        if (!group.published() || !"CONFIRMED".equals(group.status())
                || !PaymentAttempts.matchesTotal(group.prices(), group.total())) return unavailable();

        var payments = db.queryForList("""
                SELECT id FROM payments WHERE order_id = ? AND status = 'SUCCEEDED' AND applied_at IS NOT NULL
                    AND amount_paise = ? AND currency = ? FOR UPDATE
                """, UUID.class, order, group.total(), group.currency());
        if (payments.size() != 1) return unavailable();
        var payment = payments.getFirst();
        if (!db.queryForList("SELECT id FROM refunds WHERE payment_id = ? FOR UPDATE", UUID.class, payment).isEmpty()) {
            return unavailable();
        }
        var tickets = db.queryForList("""
                SELECT t.status FROM tickets t JOIN order_seats a ON a.id = t.order_seat_id
                WHERE a.order_id = ? ORDER BY t.id FOR UPDATE OF t
                """, String.class, order);
        if (tickets.contains("USED")) {
            return Result.refused("TICKET_USED", "A ticket has been used. The booking cannot be cancelled.");
        }
        if (tickets.size() != group.prices().size() || !tickets.stream().allMatch("VALID"::equals)) return unavailable();

        var cutoff = db.queryForObject("""
                SELECT h.starts_at - interval '24 hours' FROM shows h JOIN orders o ON o.show_id = h.id
                WHERE o.id = ?
                """, Timestamp.class, order);
        var at = settlement.now();
        if (!withinCutoff(at.toInstant(), cutoff.toInstant())) {
            return Result.refused("CANCELLATION_CLOSED", "The cancellation deadline has passed.");
        }

        int voided = db.update("""
                UPDATE tickets SET status = 'VOID', voided_at = ?, updated_at = ?
                WHERE order_seat_id IN (SELECT id FROM order_seats WHERE order_id = ?) AND status = 'VALID'
                """, at, at, order);
        int released = db.update("""
                UPDATE order_seats SET released_at = ?, updated_at = ? WHERE order_id = ? AND released_at IS NULL
                """, at, at, order);
        int changed = db.update("""
                UPDATE orders SET status = 'CANCELLED', closed_at = ?, updated_at = ?, close_reason = 'CUSTOMER'
                WHERE id = ? AND customer_id = ? AND status = 'CONFIRMED'
                """, at, at, order, owner);
        if (changed != 1 || voided != tickets.size() || released != voided) {
            throw new ApiFailure(HttpStatus.CONFLICT, "NOT_CANCELLABLE", "Refresh the booking and check the seats.");
        }
        var refund = settlement.requestRefund(group, payment, "CANCELLED", at);
        settlement.seatsChanged(group);
        db.update("""
                INSERT INTO audit_log (actor_id, action, entity_type, entity_id, request_id, safe_details, created_at)
                VALUES (?, 'CANCEL_BOOKING', 'ORDER', ?, ?, jsonb_build_object('refundId', ?::uuid, 'seats', ?), ?)
                """, owner, order, request, refund, voided, at);
        return new Result(new Receipt(order, "CANCELLED", refund, group.total(), group.currency(), "QUEUED"), null, null);
    }

    private Result unavailable() {
        return Result.refused("NOT_CANCELLABLE", "Only a complete, confirmed booking for an active show can be cancelled.");
    }
}
