package com.reservex.payment;

import java.security.Principal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.ApiFailure;
import com.reservex.http.Page;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin")
class AdminRecords {
    record Order(UUID id, String bookingRef, String title, String status, Instant createdAt, long totalPaise)
            implements Page.Item {}
    record Payment(UUID id, UUID orderId, String bookingRef, String title, String status, Instant createdAt,
                   long amountPaise, UUID refundId, String refundStatus, boolean canReconcile, boolean canRetry)
            implements Page.Item {}
    record Moment(Instant at, String action) {}
    record Detail(UUID id, String bookingRef, String title, String status, Instant createdAt, long totalPaise,
                  List<Moment> timeline) {}

    private final Accounts accounts;
    private final JdbcTemplate db;

    AdminRecords(Accounts accounts, JdbcTemplate db) {
        this.accounts = accounts;
        this.db = db;
    }

    @ModelAttribute(name = "operator", binding = false)
    UUID operator(Principal principal) {
        return accounts.requireAdmin(principal.getName());
    }

    static LocalDate date(String text) {
        if (text.isBlank()) return null;
        try {
            var day = LocalDate.parse(text);
            if (day.getYear() >= 1 && day.getYear() <= 9999) return day;
        } catch (DateTimeParseException invalid) {
            // Use the same public error for out-of-range and malformed dates.
        }
        throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_DATE", "Choose a valid date in YYYY-MM-DD format.");
    }

    private static final String ORDERS = """
            SELECT o.id, o.booking_ref, e.title, o.status, o.created_at, o.total_paise
            FROM orders o JOIN shows h ON h.id=o.show_id JOIN events e ON e.id=h.event_id
            """;

    private Order order(ResultSet rs, int index) throws SQLException {
        return new Order(rs.getObject("id", UUID.class), rs.getString("booking_ref"), rs.getString("title"),
                rs.getString("status"), rs.getTimestamp("created_at").toInstant(), rs.getLong("total_paise"));
    }

    @GetMapping("/bookings")
    Page<Order> orders(@RequestParam(defaultValue = "") String reference,
                       @RequestParam(defaultValue = "") String status, @RequestParam(defaultValue = "") String date,
                       @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        var after = Page.after(cursor, limit);
        var day = date(date);
        var ref = reference.strip();
        return Page.of(db.query(ORDERS + """
                WHERE (?='' OR strpos(lower(o.booking_ref),lower(?))>0 OR o.id::text=lower(?)
                    OR EXISTS (SELECT FROM payments p WHERE p.order_id=o.id AND p.id::text=lower(?)))
                  AND (?='' OR o.status=?)
                  AND (?::date IS NULL OR (o.created_at AT TIME ZONE 'Asia/Kolkata')::date=?)
                  AND (?::uuid IS NULL OR (o.created_at,o.id) < (SELECT created_at,id FROM orders WHERE id=?))
                ORDER BY o.created_at DESC,o.id DESC LIMIT ?
                """, this::order, ref, ref, ref, ref, status, status, day, day, after, after, limit+1), limit);
    }

    @GetMapping("/payments")
    Page<Payment> payments(@RequestParam(defaultValue = "") String reference,
                           @RequestParam(defaultValue = "") String status, @RequestParam(defaultValue = "") String date,
                           @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        var after = Page.after(cursor, limit);
        var day = date(date);
        var ref = reference.strip();
        return Page.of(db.query("WITH attempts AS (" + RecoveryQueue.CASES + """
                ) SELECT * FROM attempts
                WHERE (?='' OR strpos(lower(booking_ref), lower(?))>0 OR id::text=lower(?) OR order_id::text=lower(?))
                  AND (?='' OR status=? OR (?='REVIEW' AND (can_reconcile OR can_retry)))
                  AND (?::date IS NULL OR (created_at AT TIME ZONE 'Asia/Kolkata')::date=?)
                  AND (?::uuid IS NULL OR (created_at,id) < (SELECT created_at,id FROM payments WHERE id=?))
                ORDER BY created_at DESC,id DESC LIMIT ?
                """, (rs,n) -> new Payment(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class),
                rs.getString("booking_ref"), rs.getString("title"), rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(), rs.getLong("amount_paise"),
                rs.getObject("refund_id", UUID.class), rs.getString("refund_status"),
                rs.getBoolean("can_reconcile"), rs.getBoolean("can_retry")),
                ref, ref, ref, ref, status, status, status, day, day, after, after, limit+1), limit);
    }

    @GetMapping("/bookings/{id}")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail detail(@PathVariable UUID id) {
        var rows = db.query(ORDERS + " WHERE o.id=?", this::order, id);
        if (rows.isEmpty()) throw new ApiFailure(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Choose an order.");
        var o = rows.getFirst();
        // Keep the timeline chronological without serializing provider payloads or admission credentials.
        var events = db.query("""
                WITH sale AS (SELECT * FROM orders WHERE id=?),
                     charges AS (SELECT * FROM payments WHERE order_id=?),
                     reversals AS (SELECT * FROM refunds WHERE payment_id IN (SELECT id FROM charges)),
                     passes AS (SELECT t.* FROM tickets t JOIN order_seats a ON t.order_seat_id=a.id WHERE a.order_id=?)
                SELECT created_at AS at, 'HOLD_CREATED' AS action FROM sale
                UNION ALL SELECT confirmed_at,'BOOKING_CONFIRMED' FROM sale WHERE confirmed_at IS NOT NULL
                UNION ALL SELECT closed_at,'ORDER_' || status FROM sale WHERE closed_at IS NOT NULL
                UNION ALL SELECT created_at,'PAYMENT_REQUESTED' FROM charges
                UNION ALL SELECT settled_at,'PAYMENT_' || status FROM charges WHERE settled_at IS NOT NULL
                UNION ALL SELECT received_at,'CALLBACK_' || disposition FROM payment_events
                          WHERE payment_id IN (SELECT id FROM charges)
                UNION ALL SELECT created_at,'REFUND_REQUESTED' FROM reversals
                UNION ALL SELECT created_at,'TICKET_ISSUED' FROM passes
                UNION ALL SELECT voided_at,'TICKET_VOID' FROM passes WHERE voided_at IS NOT NULL
                UNION ALL SELECT created_at,action FROM audit_log
                          WHERE (entity_type='ORDER' AND entity_id=?)
                             OR (entity_type='PAYMENT' AND entity_id IN (SELECT id FROM charges))
                             OR (entity_type='REFUND' AND entity_id IN (SELECT id FROM reversals))
                             OR (entity_type='TICKET' AND entity_id IN (SELECT id FROM passes))
                ORDER BY at,action
                """, (rs,n) -> new Moment(rs.getTimestamp(1).toInstant(), rs.getString(2)), id,id,id,id);
        return new Detail(o.id(), o.bookingRef(), o.title(), o.status(), o.createdAt(), o.totalPaise(), events);
    }
}
