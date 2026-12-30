package com.reservex.ticket;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import com.reservex.http.Page;
import com.reservex.payment.Cancellations;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class Bookings {
    record Booking(UUID orderId, UUID showId, String title, String venueName, String city, String timezone,
                   Instant startsAt, Instant endsAt, Instant cancelUntil, Instant expiresAt, Instant serverNow,
                   String status, String showStatus, String bookingRef, List<String> seatLabels,
                   long totalPaise, String currency, UUID paymentId, String paymentStatus, String refundStatus,
                   boolean canCancel, String ticketStatus, UUID refundId, int refundAttempts, Instant refundCompletedAt,
                   boolean refundNeedsReview)
            implements Page.Item {
        @Override public UUID id() { return orderId; }
    }

    private final JdbcTemplate db;

    Bookings(JdbcTemplate db) {
        this.db = db;
    }

    // Keep the seat aggregate separate from payment history. Prefer the applied attempt when one exists.
    private static final String QUERY = """
            SELECT o.id, o.show_id, e.title, v.name, v.city, v.timezone, h.starts_at, h.ends_at,
                   h.starts_at - interval '24 hours' AS cutoff, o.expires_at, statement_timestamp() AS as_of,
                   CASE WHEN o.status = 'HELD' AND o.expires_at <= statement_timestamp() THEN 'EXPIRED'
                        ELSE o.status END AS state, h.status AS show_status, o.booking_ref, o.total_paise, o.currency,
                   ARRAY(SELECT a.seat_label FROM order_seats a WHERE a.order_id = o.id ORDER BY a.seat_label) AS labels,
                   p.id AS payment_id, p.status AS payment_status, r.status AS refund_status,
                   r.id AS refund_id, r.attempts, r.completed_at, passes.ticket_status,
                   EXISTS (SELECT FROM outbox_events work WHERE r.status IN ('QUEUED', 'PROCESSING')
                           AND work.dedupe_key = 'REFUND_REQUESTED/' || r.id AND work.status = 'DEAD') AS review,
                   (o.status = 'CONFIRMED' AND h.status = 'PUBLISHED' AND p.applied_at IS NOT NULL
                    AND r.id IS NULL AND passes.intact AND passes.price = o.total_paise) AS cancellable
            FROM orders o JOIN shows h ON h.id = o.show_id JOIN events e ON e.id = h.event_id
            JOIN venues v ON v.id = h.venue_id
            LEFT JOIN LATERAL (
                SELECT id, status, applied_at FROM payments WHERE order_id = o.id
                ORDER BY (applied_at IS NOT NULL) DESC, created_at DESC, id DESC LIMIT 1
            ) p ON true
            LEFT JOIN refunds r ON r.payment_id = p.id
            CROSS JOIN LATERAL (
                SELECT CASE WHEN count(t.id) = 0 THEN NULL
                            WHEN min(t.status) = max(t.status) THEN min(t.status) ELSE 'MIXED' END AS ticket_status,
                       count(*) BETWEEN 1 AND 6 AND count(t.id) = count(*)
                         AND bool_and(t.status = 'VALID' AND a.released_at IS NULL
                                      AND NOT ss.blocked AND ss.price_paise = a.price_paise) AS intact,
                       sum(a.price_paise) AS price
                FROM order_seats a JOIN show_seats ss ON ss.id = a.show_seat_id
                LEFT JOIN tickets t ON t.order_seat_id = a.id WHERE a.order_id = o.id
            ) passes
            WHERE o.customer_id = ?
            """;

    Booking one(UUID owner, UUID order) {
        var rows = db.query(QUERY + " AND o.id = ?", this::booking, owner, order);
        if (rows.isEmpty()) throw missing();
        return rows.getFirst();
    }

    Page<Booking> history(UUID owner, String filter, String cursor, int limit) {
        var after = Page.after(cursor, limit);
        if (!Set.of("ALL", "UPCOMING", "PAST", "CANCELLED", "PAYMENTS").contains(filter)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_FILTER", "Choose a booking filter.");
        }
        var rows = db.query(QUERY + """
                AND (o.booking_ref IS NOT NULL OR p.id IS NOT NULL)
                AND (? = 'ALL' OR ? = CASE
                    WHEN o.status = 'CANCELLED' OR h.status = 'CANCELLED' THEN 'CANCELLED'
                    WHEN o.booking_ref IS NULL THEN 'PAYMENTS'
                    WHEN h.ends_at <= statement_timestamp() THEN 'PAST' ELSE 'UPCOMING' END)
                AND (?::uuid IS NULL OR (o.created_at, o.id) < (
                    SELECT created_at, id FROM orders WHERE customer_id = ? AND id = ?))
                ORDER BY o.created_at DESC, o.id DESC LIMIT ?
                """, this::booking, owner, filter, filter, after, owner, after, limit + 1);
        return Page.of(rows, limit);
    }

    private Booking booking(ResultSet row, int n) throws SQLException {
        var now = row.getTimestamp("as_of").toInstant();
        var cutoff = row.getTimestamp("cutoff").toInstant();
        var completed = row.getTimestamp("completed_at");
        return new Booking(row.getObject("id", UUID.class), row.getObject("show_id", UUID.class),
                row.getString("title"), row.getString("name"), row.getString("city"), row.getString("timezone"),
                row.getTimestamp("starts_at").toInstant(), row.getTimestamp("ends_at").toInstant(),
                cutoff, row.getTimestamp("expires_at").toInstant(), now, row.getString("state"), row.getString("show_status"),
                row.getString("booking_ref"), Arrays.asList((String[]) row.getArray("labels").getArray()),
                row.getLong("total_paise"), row.getString("currency"), row.getObject("payment_id", UUID.class),
                row.getString("payment_status"), row.getString("refund_status"),
                row.getBoolean("cancellable") && Cancellations.withinCutoff(now, cutoff), row.getString("ticket_status"),
                row.getObject("refund_id", UUID.class), row.getInt("attempts"),
                completed == null ? null : completed.toInstant(), row.getBoolean("review"));
    }

    static ApiFailure missing() {
        return new ApiFailure(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Choose a booking from your account.");
    }
}
