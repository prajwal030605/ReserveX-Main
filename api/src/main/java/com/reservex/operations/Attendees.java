package com.reservex.operations;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.ApiFailure;
import com.reservex.http.Page;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class Attendees {
    record Attendee(UUID id, String ticketRef, String seatLabel, String status) implements Page.Item {}

    private final Accounts accounts;
    private final JdbcTemplate db;

    Attendees(Accounts accounts, JdbcTemplate db) {
        this.accounts = accounts;
        this.db = db;
    }

    @GetMapping("/api/v1/organizer/shows/{id}/attendees")
    ResponseEntity<?> list(Principal principal, @PathVariable UUID id,
                           @RequestParam(defaultValue = "") String reference,
                           @RequestParam(defaultValue = "") String status,
                           @RequestParam(defaultValue = "") String format,
                           @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        var owner = accounts.requireOrganizer(principal.getName());
        boolean csv = "csv".equals(format);
        if ((!format.isEmpty() && !csv) || !List.of("", "VALID", "USED").contains(status)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_FILTER", "Choose a valid ticket status or export format.");
        }
        if (!db.queryForObject("""
                SELECT EXISTS (SELECT FROM shows h JOIN events e ON e.id = h.event_id
                               WHERE h.id = ? AND e.organizer_id = ?)
                """, Boolean.class, id, owner)) {
            throw new ApiFailure(HttpStatus.NOT_FOUND, "SHOW_NOT_FOUND", "Choose a show from your events.");
        }
        // The CSV covers the whole filtered performance, including rows outside the visible page.
        var after = csv ? null : Page.after(cursor, limit);
        var rows = db.query("""
                SELECT t.id, t.ticket_ref, a.seat_label, t.status
                FROM shows h JOIN events e ON e.id = h.event_id
                JOIN orders o ON o.show_id = h.id JOIN order_seats a ON a.order_id = o.id
                JOIN tickets t ON t.order_seat_id = a.id
                WHERE h.id = ? AND e.organizer_id = ? AND h.status <> 'CANCELLED'
                  AND o.status = 'CONFIRMED' AND a.released_at IS NULL AND t.status IN ('VALID', 'USED')
                  AND strpos(lower(t.ticket_ref), lower(?)) > 0 AND (? = '' OR t.status = ?)
                  AND (?::uuid IS NULL OR t.id > ?)
                ORDER BY t.id LIMIT ?
                """, (rs, n) -> new Attendee(rs.getObject("id", UUID.class), rs.getString("ticket_ref"),
                rs.getString("seat_label"), rs.getString("status")),
                id, owner, reference.strip(), status, status, after, after, csv ? null : limit + 1);
        if (!csv) return ResponseEntity.ok(Page.of(rows, limit));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"attendees.csv\"")
                .body(export(rows));
    }

    private String export(List<Attendee> rows) {
        var result = new StringBuilder("ticketRef,seatLabel,status\r\n");
        for (var row : rows) {
            result.append(cell(row.ticketRef())).append(',').append(cell(row.seatLabel()))
                    .append(',').append(cell(row.status())).append("\r\n");
        }
        return result.toString();
    }

    private String cell(String value) {
        // CSV quotes protect separators. An apostrophe also prevents spreadsheet formula evaluation.
        String text = value.replaceAll("\\p{Cntrl}", " ").strip();
        if (!text.isEmpty() && "=+-@".indexOf(text.charAt(0)) >= 0) text = "'" + text;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }
}
