package com.reservex.operations;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.db.ShortTransactions;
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
class UserAccess {
    record Account(UUID id, String displayName, String status, List<String> roles, boolean self) implements Page.Item {}
    record Change(String status, String reason) {}

    private final Accounts accounts;
    private final JdbcTemplate db;
    private final ShortTransactions transactions;

    UserAccess(Accounts accounts, JdbcTemplate db, ShortTransactions transactions) {
        this.accounts = accounts;
        this.db = db;
        this.transactions = transactions;
    }

    @GetMapping("/api/v1/admin/users")
    Page<Account> list(Principal principal, @RequestParam(defaultValue = "") String q,
                       @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        var actor = accounts.requireAdmin(principal.getName());
        var after = Page.after(cursor, limit);
        String search = q.strip();
        var rows = db.query("""
                SELECT u.id, u.display_name, u.status, array_agg(r.role ORDER BY r.role) AS roles
                FROM users u JOIN user_roles r ON r.user_id = u.id
                WHERE (?::uuid IS NULL OR u.id > ?)
                  AND (strpos(lower(u.display_name), lower(?)) > 0 OR u.id::text = lower(?))
                GROUP BY u.id ORDER BY u.id LIMIT ?
                """, (rs, n) -> {
            var id = rs.getObject("id", UUID.class);
            return new Account(id, rs.getString("display_name"), rs.getString("status"),
                    List.of((String[]) rs.getArray("roles").getArray()), actor.equals(id));
        }, after, after, search, search, limit + 1);
        return Page.of(rows, limit);
    }

    @PatchMapping("/api/v1/admin/users/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void change(Principal principal, @PathVariable UUID id, @RequestBody Change input) {
        var actor = accounts.requireAdmin(principal.getName());
        String reason = input.reason() == null ? "" : input.reason().strip();
        if (reason.isEmpty() || reason.length() > 300 || reason.indexOf('\0') >= 0
                || !("ACTIVE".equals(input.status()) || "SUSPENDED".equals(input.status()))) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Choose a status and give a reason of 1 to 300 characters.");
        }
        if (id.equals(actor)) {
            throw new ApiFailure(HttpStatus.CONFLICT, "SELF_CHANGE", "You cannot change your own access.");
        }
        transactions.run("ACCESS_BUSY", () -> {
            // Reciprocal suspensions lock both accounts in the same order. Rechecking the actor after
            // the wait guarantees at least one other active administrator survives every suspension.
            var locked = db.queryForList("SELECT id FROM users WHERE id IN (?, ?) ORDER BY id FOR UPDATE",
                    UUID.class, actor, id);
            accounts.requireAdmin(principal.getName());
            if (!locked.contains(id)) {
                throw new ApiFailure(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Choose a user from this list.");
            }
            int changed = db.update("""
                    UPDATE users SET status = ?, updated_at = clock_timestamp() WHERE id = ? AND status <> ?
                    """, input.status(), id, input.status());
            if (changed == 1) {
                db.update("""
                        INSERT INTO audit_log (actor_id, action, entity_type, entity_id, request_id, reason, safe_details)
                        VALUES (?, ?, 'USER', ?, ?, ?, '{}'::jsonb)
                        """, actor, "ACTIVE".equals(input.status()) ? "REACTIVATE_USER" : "SUSPEND_USER",
                        id, UUID.randomUUID(), reason);
            }
            return null;
        });
    }
}
