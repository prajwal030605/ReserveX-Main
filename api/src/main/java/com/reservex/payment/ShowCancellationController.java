package com.reservex.payment;

import java.security.Principal;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.ApiFailure;
import com.reservex.live.SeatChanges;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ShowCancellationController {
    private final Accounts accounts;
    private final AdminCommands commands;
    private final JdbcTemplate db;
    private final SeatChanges changes;

    ShowCancellationController(Accounts accounts, AdminCommands commands, JdbcTemplate db, SeatChanges changes) {
        this.accounts = accounts;
        this.commands = commands;
        this.db = db;
        this.changes = changes;
    }

    @PostMapping("/api/v1/admin/shows/{id}/cancel")
    @ResponseStatus(HttpStatus.ACCEPTED)
    AdminCommands.Accepted cancel(Principal principal, @PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody AdminCommands.Input input) {
        return commands.run(accounts.requireAdmin(principal.getName()), "CANCEL_SHOW", id, key, input,
                () -> closeShow(id, input.reason().strip()));
    }

    private void closeShow(UUID id, String reason) {
        // Holds, payment application and entry take shared locks on the same show.
        var rows = db.queryForList("SELECT status FROM shows WHERE id=? FOR UPDATE", String.class, id);
        if (rows.isEmpty()) {
            throw new ApiFailure(HttpStatus.NOT_FOUND, "SHOW_NOT_FOUND", "Check the performance reference.");
        }
        // A scan may have committed while we waited. Use a new statement snapshot under this lock.
        int changed = db.update("""
                UPDATE shows SET status='CANCELLED', cancel_reason=?, cancelled_at=clock_timestamp(),
                    updated_at=clock_timestamp()
                WHERE id=? AND status='PUBLISHED' AND ends_at > clock_timestamp()
                  AND NOT EXISTS (SELECT FROM tickets t JOIN order_seats a ON a.id=t.order_seat_id
                                  WHERE a.show_id=? AND t.status='USED')
                """, reason, id, id);
        if (changed != 1) {
            throw new ApiFailure(HttpStatus.CONFLICT, "SHOW_NOT_CANCELLABLE",
                    "Choose a published performance that has not ended and has no admissions.");
        }

        // Capture affected IDs without locking every order. A concurrent expiry or late payment
        // after this commit can finish an order first. Its customer must still get the notice.
        db.update("""
                INSERT INTO outbox_events (topic, aggregate_id, dedupe_key, payload)
                SELECT 'SHOW_CANCELLED', id, 'SHOW_CANCELLED/' || id,
                       jsonb_build_object('schemaVersion', 1, 'aggregateId', id)
                FROM orders WHERE show_id=? AND status IN ('HELD', 'CONFIRMED')
                """, id);
        changes.cancelled(id);
    }
}
