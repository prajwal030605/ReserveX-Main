package com.reservex.payment;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

import com.reservex.ticket.TicketIssuer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class BookingSettlement {
    record Group(UUID order, String status, boolean published, long total, String currency, List<Long> prices) {}
    record Decision(String disposition, Timestamp at) {}

    private final JdbcTemplate db;
    private final TicketIssuer tickets;

    BookingSettlement(JdbcTemplate db, TicketIssuer tickets) {
        this.db = db;
        this.tickets = tickets;
    }

    // The caller locks the payment only after these locks. Never follow a seat to a newer order.
    Group lock(UUID order) {
        String show = db.queryForObject("""
                SELECT h.status FROM shows h JOIN orders o ON o.show_id = h.id WHERE o.id = ? FOR SHARE OF h
                """, String.class, order);
        record Order(String status, long total, String currency) {}
        var row = db.queryForObject("SELECT status, total_paise, currency FROM orders WHERE id = ? FOR UPDATE",
                (rs, n) -> new Order(rs.getString(1), rs.getLong(2), rs.getString(3)), order);
        var prices = db.queryForList("""
                SELECT CASE WHEN a.released_at IS NULL AND NOT ss.blocked AND ss.price_paise = a.price_paise
                            THEN a.price_paise ELSE 0 END
                FROM order_seats a JOIN show_seats ss ON ss.id = a.show_seat_id AND ss.show_id = a.show_id
                WHERE a.order_id = ? ORDER BY ss.id FOR UPDATE OF ss, a
                """, Long.class, order);
        return new Group(order, row.status(), "PUBLISHED".equals(show), row.total(), row.currency(), prices);
    }

    Decision decide(Group group) {
        if (!"HELD".equals(group.status())) return new Decision("REFUND_DUE", now());
        boolean intact = group.published() && PaymentAttempts.matchesTotal(group.prices(), group.total());
        // Sample once inside the guarded write, after every lock wait. Equality belongs to expiry.
        var decision = db.queryForObject("""
                WITH decision AS MATERIALIZED (
                    SELECT clock_timestamp() AS at
                ), choice AS (
                    SELECT at, CASE WHEN at >= expires_at THEN 'EXPIRED'
                                    WHEN ? THEN 'CONFIRMED' ELSE 'RELEASED' END AS target
                    FROM decision, orders WHERE id = ?
                )
                UPDATE orders SET status = target, updated_at = at,
                    confirmed_at = CASE WHEN target = 'CONFIRMED' THEN at END,
                    booking_ref = CASE WHEN target = 'CONFIRMED' THEN ? END,
                    closed_at = CASE WHEN target <> 'CONFIRMED' THEN at END,
                    close_reason = CASE target WHEN 'EXPIRED' THEN 'DEADLINE' WHEN 'RELEASED' THEN 'UNAVAILABLE' END
                FROM choice WHERE id = ? AND status = 'HELD'
                RETURNING status, at
                """, (rs, n) -> new Decision(rs.getString(1), rs.getTimestamp(2)),
                intact, group.order(), "RX-" + UUID.randomUUID(), group.order());

        if ("CONFIRMED".equals(decision.disposition())) return new Decision("APPLIED", decision.at());
        db.update("""
                UPDATE order_seats SET released_at = ?, updated_at = ? WHERE order_id = ? AND released_at IS NULL
                """, decision.at(), decision.at(), group.order());
        enqueue("HOLD_" + decision.disposition(), group.order(), decision.at());
        return new Decision("REFUND_DUE", decision.at());
    }

    // The payment is now settled in this same transaction. The ticket trigger checks its application.
    void finish(Group group, UUID payment, Decision decision) {
        var at = decision.at();
        if ("APPLIED".equals(decision.disposition())) {
            tickets.issue(group.order(), group.prices().size(), at);
            enqueue("BOOKING_CONFIRMED", group.order(), at);
            return;
        }
        String reason = switch (group.status()) {
            case "CONFIRMED", "CANCELLED" -> "EXTRA_CAPTURE";
            default -> group.published() ? "LATE_CAPTURE" : "SHOW_CANCELLED";
        };
        requestRefund(group, payment, reason, at);
    }

    UUID requestRefund(Group group, UUID payment, String reason, Timestamp at) {
        var refund = db.queryForObject("""
                INSERT INTO refunds (payment_id, reason, amount_paise, currency, operation_key, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, payment, reason, group.total(), group.currency(), "refund/" + payment + "/1", at, at);
        enqueue("REFUND_REQUESTED", refund, at);
        return refund;
    }

    private void enqueue(String topic, UUID id, Timestamp at) {
        db.update("""
                INSERT INTO outbox_events (topic, aggregate_id, dedupe_key, payload, available_at, created_at, updated_at)
                VALUES (?, ?, ?, jsonb_build_object('schemaVersion', 1, 'aggregateId', ?::uuid), ?, ?, ?)
                """, topic, id, topic + "/" + id, id, at, at, at);
    }

    Timestamp now() {
        return db.queryForObject("SELECT clock_timestamp()", Timestamp.class);
    }
}
