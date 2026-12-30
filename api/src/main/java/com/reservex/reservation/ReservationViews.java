package com.reservex.reservation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import com.reservex.http.Page;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class ReservationViews {
    record Seat(UUID id, String label, String sectionName, String rowLabel, int seatNo, int x, int y,
                int segment, boolean accessible, long pricePaise, String state) {}
    record Inventory(UUID showId, UUID eventId, String title, String venueName, String city, String timezone,
                     Instant serverNow, Instant salesOpenAt, Instant salesCloseAt, Instant startsAt,
                     Instant cancelUntil, List<Seat> seats) {}

    private final JdbcTemplate db;

    ReservationViews(JdbcTemplate db) {
        this.db = db;
    }

    Inventory inventory(UUID show) {
        return db.query("""
                SELECT ss.id, s.label, sec.name, s.row_label, s.seat_no, s.x, s.y, s.segment, s.accessible,
                       e.id AS event_id, e.title, v.name AS venue_name, v.city, v.timezone,
                       ss.price_paise, statement_timestamp() AS as_of, h.sales_open_at, h.sales_close_at, h.starts_at,
                       CASE WHEN ss.blocked THEN 'BLOCKED'
                            WHEN o.status = 'CONFIRMED' THEN 'BOOKED'
                            WHEN o.status = 'HELD' AND o.expires_at > statement_timestamp() THEN 'HELD'
                            ELSE 'AVAILABLE' END AS state
                FROM shows h JOIN events e ON e.id = h.event_id JOIN venues v ON v.id = h.venue_id
                JOIN show_seats ss ON ss.show_id = h.id JOIN seats s ON s.id = ss.seat_id
                JOIN sections sec ON sec.id = s.section_id
                LEFT JOIN order_seats a ON a.show_seat_id = ss.id AND a.released_at IS NULL
                LEFT JOIN orders o ON o.id = a.order_id
                WHERE h.id = ? AND h.status = 'PUBLISHED' AND e.status = 'APPROVED'
                  AND h.starts_at > statement_timestamp() AND v.archived_at IS NULL
                ORDER BY sec.display_order, s.row_label, s.seat_no, ss.id
                """, rs -> {
            if (!rs.next()) throw unavailable();
            // A direct seat link needs the same public performance details as discovery.
            var start = rs.getTimestamp("starts_at").toInstant();
            var seats = new ArrayList<Seat>();
            var plan = new Inventory(show, rs.getObject("event_id", UUID.class), rs.getString("title"),
                    rs.getString("venue_name"), rs.getString("city"), rs.getString("timezone"),
                    rs.getTimestamp("as_of").toInstant(), rs.getTimestamp("sales_open_at").toInstant(),
                    rs.getTimestamp("sales_close_at").toInstant(), start, start.minusSeconds(86400), seats);
            do {
                seats.add(new Seat(rs.getObject("id", UUID.class), rs.getString("label"), rs.getString("name"),
                        rs.getString("row_label"), rs.getInt("seat_no"), rs.getInt("x"), rs.getInt("y"),
                        rs.getInt("segment"), rs.getBoolean("accessible"), rs.getLong("price_paise"),
                        rs.getString("state")));
            } while (rs.next());
            return plan;
        }, show);
    }

    private static final String RECEIPTS = """
            SELECT o.id, o.show_id, o.status, o.total_paise, o.currency, o.expires_at, statement_timestamp() AS as_of,
                   EXISTS (SELECT 1 FROM payments p WHERE p.order_id = o.id AND p.status = 'PENDING') AS pending,
                   array_agg(a.show_seat_id ORDER BY a.show_seat_id) AS offers,
                   array_agg(a.seat_label ORDER BY a.show_seat_id) AS labels
            FROM orders o JOIN order_seats a ON a.order_id = o.id
            WHERE o.customer_id = ?
            """;

    Page<Hold> active(UUID customer, String cursor, int limit) {
        var after = Page.after(cursor, limit);
        var rows = db.query(RECEIPTS + """
                AND o.status = 'HELD' AND o.expires_at > statement_timestamp()
                AND (?::uuid IS NULL OR o.id > ?) GROUP BY o.id ORDER BY o.id LIMIT ?
                """, this::receipt, customer, after, after, limit + 1);
        return Page.of(rows, limit);
    }

    Hold one(UUID customer, UUID id) {
        var rows = db.query(RECEIPTS + " AND o.id = ? GROUP BY o.id", this::receipt, customer, id);
        if (rows.isEmpty()) throw Hold.missing();
        var hold = rows.getFirst();
        if (hold.status().equals("EXPIRED")
                || (hold.status().equals("HELD") && !hold.serverNow().isBefore(hold.expiresAt()))) throw Hold.expired();
        return hold;
    }

    private Hold receipt(ResultSet rs, int row) throws SQLException {
        return new Hold(rs.getObject("id", UUID.class), rs.getObject("show_id", UUID.class), rs.getString("status"),
                Arrays.asList((UUID[]) rs.getArray("offers").getArray()),
                Arrays.asList((String[]) rs.getArray("labels").getArray()),
                rs.getLong("total_paise"), rs.getString("currency"), rs.getTimestamp("as_of").toInstant(),
                rs.getTimestamp("expires_at").toInstant(), rs.getBoolean("pending"));
    }

    static ApiFailure unavailable() {
        return new ApiFailure(HttpStatus.NOT_FOUND, "SHOW_NOT_FOUND", "This show is unavailable. Choose another show.");
    }
}
