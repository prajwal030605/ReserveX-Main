package com.reservex.ticket;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

import com.reservex.db.ShortTransactions;
import com.reservex.http.ApiFailure;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
class Admissions {
    record Entry(UUID showId, String title, String venueName, String timezone, String status,
                 Instant opensAt, Instant startsAt, Instant endsAt, Instant serverNow) {}
    record Receipt(String status, String ticketRef, String seatLabel, Instant usedAt, boolean replayed) {}
    private record Candidate(UUID ticket, UUID show, UUID order, UUID seat, String reference, String label) {}
    private record Result(UUID ticket, Receipt receipt, String error, String detail) {
        static Result denied(String error, String detail) {
            return new Result(null, null, error, detail);
        }

        HttpStatus status() {
            if (receipt != null) return HttpStatus.OK;
            return "INVALID_TICKET".equals(error) ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT;
        }
    }

    private final JdbcTemplate db;
    private final ShortTransactions transactions;
    private final ObjectMapper json;

    Admissions(JdbcTemplate db, ShortTransactions transactions, ObjectMapper json) {
        this.db = db;
        this.transactions = transactions;
        this.json = json;
    }

    Entry entry(UUID owner, UUID show, boolean lock) {
        var rows = db.query("""
                SELECT h.id, e.title, v.name, v.timezone, h.status, h.starts_at - interval '1 hour',
                       h.starts_at, h.ends_at, statement_timestamp()
                FROM shows h JOIN events e ON e.id = h.event_id JOIN venues v ON v.id = h.venue_id
                WHERE e.organizer_id = ? AND h.id = ?
                """ + (lock ? " FOR SHARE OF h" : ""), (rs, n) -> new Entry(rs.getObject(1, UUID.class),
                rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant(),
                rs.getTimestamp(7).toInstant(), rs.getTimestamp(8).toInstant(), rs.getTimestamp(9).toInstant()),
                owner, show);
        if (rows.isEmpty()) {
            throw new ApiFailure(HttpStatus.NOT_FOUND, "SHOW_NOT_FOUND", "Choose a show from your events.");
        }
        return rows.getFirst();
    }

    Receipt scan(UUID owner, UUID show, String key, String credential, String reference) {
        var digest = TicketIssuer.digest(credential);
        var result = transactions.run("ENTRY_BUSY", () -> once(owner, show, key, digest, reference));
        // A retry of an earlier refusal must never become a new admission.
        if (result.receipt() == null) throw new ApiFailure(result.status(), result.error(), result.detail());
        return result.receipt();
    }

    private Result once(UUID owner, UUID show, String key, String digest, String reference) {
        var fingerprint = TicketIssuer.digest(show + "/" + digest + "/" + reference);
        var claim = db.queryForList("""
                INSERT INTO idempotency_keys (user_id, operation, client_key, request_fingerprint)
                VALUES (?, 'CHECK_IN', ?, ?) ON CONFLICT (user_id, operation, client_key) DO NOTHING RETURNING id
                """, UUID.class, owner, key, fingerprint);
        var entry = entry(owner, show, true);
        if (claim.isEmpty()) {
            return db.queryForObject("""
                    SELECT request_fingerprint, safe_result FROM idempotency_keys
                    WHERE user_id = ? AND operation = 'CHECK_IN' AND client_key = ?
                    """, (rs, n) -> {
                if (!fingerprint.equals(rs.getString(1))) {
                    throw new ApiFailure(HttpStatus.CONFLICT, "KEY_REUSED", "Start a new scan for another ticket.");
                }
                var previous = json.readValue(rs.getString(2), Result.class);
                var saved = previous.receipt();
                if (saved == null) return previous;
                var replay = new Receipt(saved.status(), saved.ticketRef(), saved.seatLabel(), saved.usedAt(), true);
                return new Result(previous.ticket(), replay, null, null);
            }, owner, key);
        }

        var request = claim.getFirst();
        var result = admit(owner, entry, request, digest, reference);
        db.update("""
                UPDATE idempotency_keys SET resource_id = ?, response_code = ?, safe_result = ?::jsonb,
                    updated_at = clock_timestamp() WHERE id = ?
                """, result.ticket(), result.status().value(), json.writeValueAsString(result), request);
        return result;
    }

    private Result admit(UUID owner, Entry entry, UUID request, String digest, String reference) {
        // Look up immutable identifiers only. Check all mutable facts again under the locks.
        var rows = db.query("""
                SELECT t.id, o.show_id, o.id, a.show_seat_id, t.ticket_ref, a.seat_label
                FROM tickets t JOIN order_seats a ON a.id = t.order_seat_id
                JOIN orders o ON o.id = a.order_id JOIN shows h ON h.id = o.show_id
                JOIN events e ON e.id = h.event_id WHERE t.token_digest = ? AND e.organizer_id = ?
                """, (rs, n) -> new Candidate(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6)), digest, owner);
        if (rows.isEmpty() || (reference != null && !reference.equals(rows.getFirst().reference()))) {
            return Result.denied("INVALID_TICKET", "Check the ticket code and reference.");
        }
        var pass = rows.getFirst();
        if (!pass.show().equals(entry.showId())) {
            return Result.denied("WRONG_SHOW", "This ticket belongs to another show. Check its date and time.");
        }
        var order = db.queryForObject("SELECT status FROM orders WHERE id = ? FOR UPDATE", String.class, pass.order());
        db.queryForObject("SELECT id FROM show_seats WHERE id = ? FOR UPDATE", UUID.class, pass.seat());
        var previous = db.queryForObject("""
                SELECT t.used_at FROM tickets t WHERE t.id = ? FOR UPDATE
                """, Timestamp.class, pass.ticket());
        if (previous != null) {
            var time = DateTimeFormatter.ofPattern("d MMM, h:mm:ss a z", Locale.ENGLISH)
                    .withZone(ZoneId.of(entry.timezone())).format(previous.toInstant());
            return Result.denied("ALREADY_USED", "Entry recorded on " + time + ". Do not admit again.");
        }
        if (!"PUBLISHED".equals(entry.status()) || !"CONFIRMED".equals(order)) return inactive();

        var at = db.queryForObject("SELECT clock_timestamp()", Timestamp.class);
        if (at.toInstant().isBefore(entry.opensAt()) || !at.toInstant().isBefore(entry.endsAt())) {
            return Result.denied("ENTRY_CLOSED", "Check-in runs from one hour before the show until it ends.");
        }
        int changed = db.update("""
                UPDATE tickets t SET status = 'USED', used_at = ?, used_by = ?, updated_at = ?
                FROM order_seats a WHERE t.id = ? AND t.status = 'VALID' AND t.token_digest = ?
                  AND a.id = t.order_seat_id AND a.released_at IS NULL
                """, at, owner, at, pass.ticket(), digest);
        if (changed != 1) return inactive();
        db.update("""
                INSERT INTO audit_log (actor_id, action, entity_type, entity_id, request_id, safe_details, created_at)
                VALUES (?, 'CHECK_IN', 'TICKET', ?, ?, '{}', ?)
                """, owner, pass.ticket(), request, at);
        var receipt = new Receipt("ADMITTED", pass.reference(), pass.label(), at.toInstant(), false);
        return new Result(pass.ticket(), receipt, null, null);
    }

    private Result inactive() {
        return Result.denied("TICKET_INACTIVE", "This ticket is no longer valid. Check the booking.");
    }
}
