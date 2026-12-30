package com.reservex.payment;

import java.security.Principal;
import java.time.Instant;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin")
class AdminOverview {
    record Summary(int pendingEvents, int unresolvedPayments, int failedRefunds, int activeCancellations) {}
    record Health(Instant asOf, String database, int readyJobs, int runningJobs, int deadJobs, int staleJobs,
                  Instant oldestReadyAt) {}
    record Action(UUID id, String actor, String action, String entityType, UUID entityId, UUID requestId,
                  Instant createdAt, String reason) implements Page.Item {}
    record Show(UUID id, String title, Instant startsAt, String status, int remainingOrders,
                int pendingRefunds, boolean canCancel) implements Page.Item {}

    private final Accounts accounts;
    private final JdbcTemplate db;

    AdminOverview(Accounts accounts, JdbcTemplate db) {
        this.accounts = accounts;
        this.db = db;
    }

    @ModelAttribute(name = "operator", binding = false)
    UUID operator(Principal principal) {
        return accounts.requireAdmin(principal.getName());
    }

    private static final String SHOWS = """
            SELECT h.id,e.title,h.starts_at,h.status,
                (SELECT count(*) FROM orders o WHERE o.show_id=h.id AND o.status IN ('HELD','CONFIRMED')) AS remaining,
                (SELECT count(*) FROM orders o JOIN payments p ON p.order_id=o.id JOIN refunds r ON r.payment_id=p.id
                 WHERE o.show_id=h.id AND r.status<>'SUCCEEDED') AS pending,
                h.status='PUBLISHED' AND h.ends_at>statement_timestamp() AND NOT EXISTS (
                    SELECT FROM order_seats a JOIN tickets t ON t.order_seat_id=a.id
                    WHERE a.show_id=h.id AND t.status='USED') AS eligible
            FROM shows h JOIN events e ON h.event_id=e.id WHERE h.status IN ('PUBLISHED','CANCELLED')
            """;

    @GetMapping("/dashboard")
    Summary summary() {
        return db.queryForObject("WITH cases AS (" + RecoveryQueue.CASES + "), program AS (" + SHOWS + """
                ) SELECT (SELECT count(*) FROM events WHERE status='REVIEW'),
                    (SELECT count(*) FROM cases WHERE can_reconcile),
                    (SELECT count(*) FROM cases WHERE can_retry),
                    (SELECT count(*) FROM program WHERE status='CANCELLED' AND (remaining>0 OR pending>0))
                """, (rs,n) -> new Summary(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)));
    }

    @GetMapping("/health")
    Health health() {
        return db.queryForObject("""
                SELECT statement_timestamp(), count(*) FILTER (WHERE status='READY'),
                    count(*) FILTER (WHERE status='RUNNING'), count(*) FILTER (WHERE status='DEAD'),
                    count(*) FILTER (WHERE (status='RUNNING' AND lease_until<=statement_timestamp())
                        OR (status='READY' AND available_at < statement_timestamp()-interval '1 minute')),
                    min(available_at) FILTER (WHERE status='READY' AND available_at<=statement_timestamp())
                FROM outbox_events
                """, (rs,n) -> {
            var oldest = rs.getTimestamp(6);
            return new Health(rs.getTimestamp(1).toInstant(), "UP", rs.getInt(2), rs.getInt(3),
                    rs.getInt(4), rs.getInt(5), oldest == null ? null : oldest.toInstant());
        });
    }

    @GetMapping("/shows")
    Page<Show> shows(@RequestParam(defaultValue = "") String q, @RequestParam(required = false) String cursor,
                     @RequestParam(defaultValue = "20") int limit) {
        var after = Page.after(cursor, limit);
        var rows = db.query(SHOWS + """
                AND strpos(lower(e.title),lower(?)) > 0
                AND (?::uuid IS NULL OR (h.starts_at,h.id) > (SELECT starts_at,id FROM shows WHERE id=?))
                ORDER BY h.starts_at,h.id LIMIT ?
                """, (rs,n) -> new Show(rs.getObject(1, UUID.class), rs.getString(2), rs.getTimestamp(3).toInstant(),
                rs.getString(4), rs.getInt(5), rs.getInt(6), rs.getBoolean(7)), q.strip(), after, after, limit+1);
        return Page.of(rows, limit);
    }

    @GetMapping("/audit")
    Page<Action> audit(@RequestParam(defaultValue = "") String actor, @RequestParam(defaultValue = "") String action,
                       @RequestParam(defaultValue = "") String date, @RequestParam(required = false) String cursor,
                       @RequestParam(defaultValue = "20") int limit) {
        var after = Page.after(cursor, limit);
        var day = AdminRecords.date(date);
        var rows = db.query("""
                SELECT a.id,coalesce(u.display_name,'System'),a.action,a.entity_type,a.entity_id,
                    a.request_id,a.created_at,a.reason
                FROM audit_log a LEFT JOIN users u ON u.id=a.actor_id
                WHERE strpos(lower(coalesce(u.display_name,'System')),lower(?))>0
                    AND strpos(lower(a.action),lower(?))>0
                    AND (?::date IS NULL OR (a.created_at AT TIME ZONE 'Asia/Kolkata')::date=?)
                    AND (?::uuid IS NULL OR (a.created_at,a.id) < (SELECT created_at,id FROM audit_log WHERE id=?))
                ORDER BY a.created_at DESC,a.id DESC LIMIT ?
                """, (rs,n) -> new Action(rs.getObject(1, UUID.class), redact(rs.getString(2)), rs.getString(3),
                rs.getString(4), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class),
                rs.getTimestamp(7).toInstant(), redact(rs.getString(8))),
                actor.strip(), action.strip(), day, day, after, after, limit+1);
        return Page.of(rows, limit);
    }

    // Audit records are immutable. Never return raw details, payloads or credential-like free text.
    private String redact(String text) {
        if (text == null) return null;
        return text.matches("(?is).*(@|https?://|[0-9]{5}|[a-z0-9_-]{24}|password|token|cookie|secret|credential).*")
                ? "[redacted]" : text;
    }
}
