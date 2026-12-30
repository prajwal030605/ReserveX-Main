package com.reservex.reporting;

import java.time.LocalDate;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import com.reservex.reporting.ReportingController.Report;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class ShowReports {
    private final JdbcTemplate db;

    ShowReports(JdbcTemplate db) {
        this.db = db;
    }

    // One statement gives every panel the same snapshot. The seat join never sees a payment.
    private static final String REPORT = """
            WITH owned AS (
                SELECT h.id, h.status, h.starts_at, e.title, v.name, v.timezone,
                       coalesce(?::date::timestamp AT TIME ZONE v.timezone, '-infinity') AS since,
                       coalesce((?::date + 1)::timestamp AT TIME ZONE v.timezone, 'infinity') AS until
                FROM shows h JOIN events e ON e.id = h.event_id JOIN venues v ON v.id = h.venue_id
                WHERE h.id = ? AND e.organizer_id = ?
            ), inventory AS (
                SELECT count(*) AS capacity
                FROM owned h JOIN show_seats s ON s.show_id = h.id WHERE NOT s.blocked
            ), seats AS (
                SELECT count(*) FILTER (WHERE o.status = 'CONFIRMED') AS booked,
                       count(*) FILTER (WHERE o.status = 'HELD' AND o.expires_at > statement_timestamp()) AS held,
                       count(*) FILTER (WHERE t.status = 'USED') AS admissions,
                       coalesce(sum(a.price_paise) FILTER (WHERE o.status = 'CONFIRMED'), 0) AS booked_value
                FROM owned h JOIN orders o ON o.show_id = h.id
                JOIN order_seats a ON a.order_id = o.id AND a.released_at IS NULL
                LEFT JOIN tickets t ON t.order_seat_id = a.id
                WHERE o.status IN ('HELD', 'CONFIRMED')
            ), money AS (
                SELECT coalesce(sum(p.amount_paise) FILTER (
                           WHERE p.settled_at >= h.since AND p.settled_at < h.until), 0) AS gross,
                       coalesce(sum(r.amount_paise) FILTER (
                           WHERE r.status = 'SUCCEEDED' AND r.completed_at >= h.since AND r.completed_at < h.until
                       ), 0) AS refunded,
                       coalesce(sum(r.amount_paise) FILTER (WHERE r.status <> 'SUCCEEDED'), 0) AS outstanding,
                       count(r.id) FILTER (WHERE r.status <> 'SUCCEEDED') AS pending_count
                FROM owned h JOIN orders o ON o.show_id = h.id
                JOIN payments p ON p.order_id = o.id AND p.status = 'SUCCEEDED'
                LEFT JOIN refunds r ON r.payment_id = p.id
            )
            SELECT h.*, statement_timestamp() AS as_of, capacity, booked, held, admissions, booked_value,
                   gross, refunded, outstanding, pending_count
            FROM owned h CROSS JOIN inventory CROSS JOIN seats CROSS JOIN money
            """;

    Report read(UUID owner, UUID id, LocalDate from, LocalDate to) {
        var rows = db.query(REPORT, (rs, n) -> {
            long gross = rs.getLong("gross");
            long refunded = rs.getLong("refunded");
            return new Report(id, rs.getString("title"), rs.getString("name"), rs.getString("timezone"),
                    rs.getTimestamp("starts_at").toInstant(), rs.getString("status"),
                    rs.getTimestamp("as_of").toInstant(), from, to, rs.getInt("capacity"),
                    rs.getInt("booked"), rs.getInt("held"), rs.getInt("admissions"), rs.getLong("booked_value"),
                    gross, refunded, gross - refunded, rs.getLong("outstanding"), rs.getInt("pending_count"), "INR");
        }, from, to, id, owner);
        if (rows.isEmpty()) {
            throw new ApiFailure(HttpStatus.NOT_FOUND, "SHOW_NOT_FOUND", "Choose a show from your events.");
        }
        return rows.getFirst();
    }
}
