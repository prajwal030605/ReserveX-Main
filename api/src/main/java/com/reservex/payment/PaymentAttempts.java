package com.reservex.payment;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.reservex.db.ShortTransactions;
import com.reservex.http.ApiFailure;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
class PaymentAttempts {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Receipt(UUID paymentId, UUID orderId, long amountPaise, String currency, String status,
                   String bookingRef, String refundStatus) {}
    record Accepted(Receipt receipt, boolean fresh) {}
    private record Order(String status, Timestamp expires, long total, String currency) {}
    private record Result(Receipt receipt, String conflict) {}
    private record Decision(Result result, boolean fresh) {}

    private final JdbcTemplate db;
    private final ShortTransactions transactions;
    private final ObjectMapper json;

    PaymentAttempts(JdbcTemplate db, ShortTransactions transactions, ObjectMapper json) {
        this.db = db;
        this.transactions = transactions;
        this.json = json;
    }

    Receipt read(UUID customer, UUID payment) {
        var receipts = db.query("""
                SELECT p.id, p.order_id, p.amount_paise, p.currency, p.status,
                       CASE WHEN p.applied_at IS NOT NULL THEN o.booking_ref END, r.status
                FROM payments p JOIN orders o ON o.id = p.order_id
                LEFT JOIN refunds r ON r.payment_id = p.id
                WHERE p.id = ? AND o.customer_id = ?
                """, (rs, row) -> new Receipt(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7)), payment, customer);
        if (receipts.isEmpty()) {
            throw new ApiFailure(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND", "Check the payment reference.");
        }
        return receipts.getFirst();
    }

    Accepted start(UUID customer, UUID order, String key) {
        var decision = transactions.run("PAYMENT_BUSY", () -> once(customer, order, key));
        var result = decision.result();
        // Commit a rejected second key too. Retrying it after a failure must not initiate a new charge.
        if (result.conflict() != null) {
            throw new ApiFailure(HttpStatus.CONFLICT, result.conflict(), "Check the existing payment before retrying.");
        }
        return new Accepted(result.receipt(), decision.fresh());
    }

    private Decision once(UUID customer, UUID order, String key) {
        var claim = db.queryForList("""
                INSERT INTO idempotency_keys (user_id, operation, client_key, request_fingerprint)
                VALUES (?, 'PAYMENT', ?, ?) ON CONFLICT (user_id, operation, client_key) DO NOTHING RETURNING id
                """, UUID.class, customer, key, order.toString());
        if (claim.isEmpty()) {
            return db.queryForObject("""
                    SELECT request_fingerprint, safe_result FROM idempotency_keys
                    WHERE user_id = ? AND operation = 'PAYMENT' AND client_key = ?
                    """, (rs, row) -> {
                if (!order.toString().equals(rs.getString(1))) {
                    throw new ApiFailure(HttpStatus.CONFLICT, "KEY_REUSED", "Use a new key for another order.");
                }
                String saved = rs.getString(2);
                if (saved == null) {
                    throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "REQUEST_PENDING",
                            "Retry this payment with the same key.");
                }
                return new Decision(json.readValue(saved, Result.class), false);
            }, customer, key);
        }

        var result = prepare(customer, order);
        var payment = result.receipt();
        db.update("""
                UPDATE idempotency_keys SET resource_id = ?, response_code = ?, safe_result = ?::jsonb,
                    updated_at = clock_timestamp() WHERE id = ?
                """, payment == null ? null : payment.paymentId(), payment == null ? 409 : 202,
                json.writeValueAsString(result), claim.getFirst());
        return new Decision(result, true);
    }

    private Result prepare(UUID customer, UUID id) {
        var shows = db.queryForList("""
                SELECT h.status FROM shows h JOIN orders o ON o.show_id = h.id
                WHERE o.id = ? AND o.customer_id = ? FOR SHARE OF h
                """, String.class, id, customer);
        if (shows.isEmpty()) {
            throw new ApiFailure(HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", "Choose a hold from your account.");
        }
        if (!"PUBLISHED".equals(shows.getFirst())) {
            throw new ApiFailure(HttpStatus.CONFLICT, "SHOW_UNAVAILABLE", "This performance is no longer available.");
        }
        var order = db.queryForObject("""
                SELECT status, expires_at, total_paise, currency FROM orders WHERE id = ? FOR UPDATE
                """, (rs, row) -> new Order(rs.getString(1), rs.getTimestamp(2), rs.getLong(3), rs.getString(4)), id);
        if ("EXPIRED".equals(order.status())) throw expired();
        if ("CONFIRMED".equals(order.status())) return new Result(null, "PAYMENT_SUCCEEDED");
        if (!"HELD".equals(order.status())) {
            throw new ApiFailure(HttpStatus.CONFLICT, "NOT_A_HOLD", "Choose an active hold.");
        }

        // A sales cutoff stops new holds. A valid existing hold keeps its original deadline.
        var prices = db.queryForList("""
                SELECT CASE WHEN NOT ss.blocked AND a.released_at IS NULL AND ss.price_paise = a.price_paise
                            THEN a.price_paise ELSE 0 END
                FROM order_seats a JOIN show_seats ss ON ss.id = a.show_seat_id
                WHERE a.order_id = ? ORDER BY ss.id FOR UPDATE OF ss
                """, Long.class, id);
        var prior = db.queryForList("""
                SELECT status FROM payments WHERE order_id = ? AND status <> 'FAILED'
                ORDER BY id FOR UPDATE
                """, String.class, id);
        if (!db.queryForObject("SELECT clock_timestamp()", Timestamp.class).before(order.expires())) throw expired();
        if (!matchesTotal(prices, order.total())) {
            throw new ApiFailure(HttpStatus.CONFLICT, "HOLD_CHANGED", "Check the held seats and amount.");
        }
        if (!prior.isEmpty()) {
            return new Result(null, prior.contains("SUCCEEDED") ? "PAYMENT_SUCCEEDED" : "PAYMENT_PENDING");
        }

        UUID payment = UUID.randomUUID();
        db.update("""
                INSERT INTO payments (id, order_id, provider_ref, amount_paise, currency) VALUES (?, ?, ?, ?, ?)
                """, payment, id, "sim-" + payment, order.total(), order.currency());
        db.update("""
                INSERT INTO outbox_events (topic, aggregate_id, dedupe_key, payload)
                VALUES ('PAYMENT_REQUESTED', ?, ?, jsonb_build_object('schemaVersion', 1, 'aggregateId', ?::uuid))
                """, payment, "PAYMENT_REQUESTED/" + payment, payment);
        return new Result(new Receipt(payment, id, order.total(), order.currency(), "PENDING", null, null), null);
    }

    static boolean matchesTotal(List<Long> prices, long remaining) {
        if (prices.isEmpty() || prices.size() > 6) return false;
        for (long price : prices) {
            if (price <= 0 || price > remaining) return false;
            remaining -= price;
        }
        return remaining == 0;
    }

    private static ApiFailure expired() {
        return new ApiFailure(HttpStatus.GONE, "HOLD_EXPIRED", "This hold has expired. Choose seats again.");
    }
}
