package com.reservex.ticket;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.reservex.http.ApiFailure;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

@Service
class CustomerTickets {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Pass(UUID id, String ticketRef, String label, String section, String status, Instant usedAt,
                String credential, String qrPng) {
        @Override public String toString() { return "Pass[redacted]"; }
    }
    record Collection(Bookings.Booking booking, List<Pass> tickets) {}

    private final JdbcTemplate db;
    private final Bookings bookings;
    private final TicketIssuer issuer;

    CustomerTickets(JdbcTemplate db, Bookings bookings, TicketIssuer issuer) {
        this.db = db;
        this.bookings = bookings;
        this.issuer = issuer;
    }

    Collection read(UUID owner, UUID order) {
        var booking = bookings.one(owner, order);
        if (booking.bookingRef() == null) throw Bookings.missing();
        var passes = db.query("""
                SELECT t.id, t.ticket_ref, a.seat_label, a.section_name, t.used_at, t.token_version, t.token_digest,
                    CASE WHEN t.status <> 'VALID' THEN t.status
                         WHEN o.status <> 'CONFIRMED' OR a.released_at IS NOT NULL OR h.status = 'CANCELLED' THEN 'VOID'
                         WHEN h.status <> 'PUBLISHED' OR statement_timestamp() >= h.ends_at THEN 'EXPIRED'
                         ELSE 'VALID' END AS state
                FROM tickets t JOIN order_seats a ON t.order_seat_id = a.id
                JOIN orders o ON o.id = a.order_id JOIN shows h ON h.id = o.show_id
                WHERE o.id = ? AND o.customer_id = ? ORDER BY a.seat_label
                """, (rs, n) -> {
            var id = rs.getObject("id", UUID.class);
            var used = rs.getTimestamp("used_at");
            var status = rs.getString("state");
            String code = null;
            if ("VALID".equals(status)) {
                code = issuer.credential(id, rs.getInt("token_version"));
                if (!MessageDigest.isEqual(TicketIssuer.digest(code).getBytes(StandardCharsets.US_ASCII),
                        rs.getString("token_digest").getBytes(StandardCharsets.US_ASCII))) {
                    throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "TICKETS_UNAVAILABLE",
                            "Unable to verify tickets. Try again shortly.");
                }
            }
            return new Pass(id, rs.getString("ticket_ref"), rs.getString("seat_label"), rs.getString("section_name"),
                    status, used == null ? null : used.toInstant(), code, null);
        }, order, owner);
        if (passes.isEmpty() || passes.size() != booking.seatLabels().size()) {
            throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "TICKETS_UNAVAILABLE", "Unable to load the full group.");
        }
        // Render only after releasing the database connection.
        return new Collection(booking, passes.stream().map(this::render).toList());
    }

    private Pass render(Pass pass) {
        if (pass.credential() == null) return pass;
        return new Pass(pass.id(), pass.ticketRef(), pass.label(), pass.section(), pass.status(), pass.usedAt(),
                pass.credential(), TicketCode.png(pass.credential()));
    }

    String print(UUID owner, UUID ticket) {
        var orders = db.queryForList("""
                SELECT o.id FROM tickets t JOIN order_seats a ON a.id = t.order_seat_id
                JOIN orders o ON o.id = a.order_id WHERE t.id = ? AND o.customer_id = ?
                """, UUID.class, ticket, owner);
        if (orders.isEmpty()) throw Bookings.missing();
        var result = read(owner, orders.getFirst());
        var pass = result.tickets().stream().filter(t -> t.id().equals(ticket)).findFirst().orElseThrow(Bookings::missing);
        if (pass.credential() == null) {
            throw new ApiFailure(HttpStatus.CONFLICT, "TICKET_INACTIVE", "This ticket is no longer valid for entry.");
        }
        var booking = result.booking();
        var time = DateTimeFormatter.ofPattern("EEE d MMM yyyy, h:mm a z", Locale.ENGLISH)
                .withZone(ZoneId.of(booking.timezone())).format(booking.startsAt());
        return """
                <!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width">
                <title>Demo ticket · ReserveX</title>
                <style>body{font:16px system-ui;color:#171923;margin:5vw auto;padding:20px;max-width:34rem}
                article{padding:24px;border:1px solid #aaa;border-radius:12px;overflow-wrap:anywhere}
                b{color:#3b36bd}h1{letter-spacing:-.03em}img{display:block;max-width:100%%;margin:auto}
                footer{border-top:1px dashed #888;padding-top:1rem}code{word-break:break-all}</style>
                <article><b>ReserveX · Demo ticket</b><h1>%s</h1><p>%s</p><p>%s</p><h2>%s · Seat %s</h2>
                <img alt="Admission QR" src="data:image/png;base64,%s">
                <footer>Ticket %s<p>Manual entry code</p><code>%s</code></footer></article></html>
                """.formatted(HtmlUtils.htmlEscape(booking.title()), HtmlUtils.htmlEscape(time),
                HtmlUtils.htmlEscape(booking.venueName() + ", " + booking.city()), HtmlUtils.htmlEscape(pass.section()),
                HtmlUtils.htmlEscape(pass.label()), pass.qrPng(), HtmlUtils.htmlEscape(pass.ticketRef()), pass.credential());
    }
}
