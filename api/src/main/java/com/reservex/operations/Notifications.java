package com.reservex.operations;

import java.security.Principal;
import java.time.Instant;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.ApiFailure;
import com.reservex.http.Page;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class Notifications {
    record Notice(UUID id, String kind, UUID orderId, String message, Instant createdAt, Instant readAt)
            implements Page.Item {}
    record MarkRead() {}

    private final Accounts accounts;
    private final JdbcTemplate db;

    Notifications(Accounts accounts, JdbcTemplate db) {
        this.accounts = accounts;
        this.db = db;
    }

    @GetMapping("/api/v1/notifications")
    Page<Notice> list(Principal principal, @RequestParam(required = false) String cursor,
                      @RequestParam(defaultValue = "20") int limit) {
        var owner = accounts.requireActive(principal.getName());
        var after = Page.after(cursor, limit);
        var rows = db.query("""
                SELECT n.id, n.kind, n.order_id, n.message, n.created_at, n.read_at
                FROM notifications n LEFT JOIN notifications marker
                    ON marker.id = ? AND marker.recipient_id = n.recipient_id
                WHERE n.recipient_id = ? AND (?::uuid IS NULL OR n.created_at < marker.created_at
                    OR (n.created_at = marker.created_at AND n.id > marker.id))
                ORDER BY n.created_at DESC, n.id LIMIT ?
                """, (rs, n) -> {
            var read = rs.getTimestamp("read_at");
            return new Notice(rs.getObject("id", UUID.class), rs.getString("kind"),
                    rs.getObject("order_id", UUID.class), rs.getString("message"),
                    rs.getTimestamp("created_at").toInstant(), read == null ? null : read.toInstant());
        }, after, owner, after, limit + 1);
        return Page.of(rows, limit);
    }

    @PatchMapping("/api/v1/notifications/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void markRead(Principal principal, @PathVariable UUID id, @RequestBody MarkRead input) {
        var owner = accounts.requireActive(principal.getName());
        int found = db.update("""
                UPDATE notifications SET read_at = coalesce(read_at, statement_timestamp()),
                    updated_at = CASE WHEN read_at IS NULL THEN statement_timestamp() ELSE updated_at END
                WHERE id = ? AND recipient_id = ?
                """, id, owner);
        if (found == 0) {
            throw new ApiFailure(HttpStatus.NOT_FOUND, "NOTICE_NOT_FOUND", "Choose a notice from your account.");
        }
    }
}
