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
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class Bookings {
    record Booking(UUID orderId, UUID showId, String title, String venueName, String city, String timezone,
                   Instant startsAt, Instant endsAt, Instant cancelUntil, Instant expiresAt, Instant serverNow,
                   String status, String showStatus, String bookingRef, List<String> seatLabels,
                   long totalPaise, String currency, UUID paymentId, String paymentStatus, String refundStatus)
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
                   p.id AS payment_id, p.status AS payment_status, r.status AS refund_status
            FROM orders o JOIN shows h ON h.id = o.show_id JOIN events e ON e.id = h.event_id
            JOIN venues v ON v.id = h.venue_id
            LEFT JOIN LATERAL (
                SELECT id, status FROM payments WHERE order_id = o.id
                ORDER BY (applied_at IS NOT NULL) DESC, created_at DESC, id DESC LIMIT 1
            ) p ON true
            LEFT JOIN refunds r ON r.payment_id = p.id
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
        return new Booking(row.getObject("id", UUID.class), row.getObject("show_id", UUID.class),
                row.getString("title"), row.getString("name"), row.getString("city"), row.getString("timezone"),
                row.getTimestamp("starts_at").toInstant(), row.getTimestamp("ends_at").toInstant(),
                row.getTimestamp("cutoff").toInstant(), row.getTimestamp("expires_at").toInstant(),
                row.getTimestamp("as_of").toInstant(), row.getString("state"), row.getString("show_status"),
                row.getString("booking_ref"), Arrays.asList((String[]) row.getArray("labels").getArray()),
                row.getLong("total_paise"), row.getString("currency"), row.getObject("payment_id", UUID.class),
                row.getString("payment_status"), row.getString("refund_status"));
    }

    static ApiFailure missing() {
        return new ApiFailure(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Choose a booking from your account.");
    }
}
