package com.reservex.payment;

import java.sql.Timestamp;
import java.util.UUID;

import com.reservex.db.ShortTransactions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "reservex.delivery.enabled", havingValue = "true", matchIfMissing = true)
class ShowCancellationWorker {
    private static final Logger log = LoggerFactory.getLogger(ShowCancellationWorker.class);
    private final JdbcTemplate db;
    private final ShortTransactions transactions;
    private final BookingSettlement settlement;

    ShowCancellationWorker(JdbcTemplate db, ShortTransactions transactions, BookingSettlement settlement) {
        this.db = db;
        this.transactions = transactions;
        this.settlement = settlement;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(initialDelay = 1000, fixedDelay = 1000)
    void drain() {
        try {
            var jobs = db.queryForList("""
                    SELECT id FROM outbox_events WHERE topic='SHOW_CANCELLED'
                      AND status='READY' AND available_at <= statement_timestamp()
                    ORDER BY available_at, id LIMIT 25
                    """, UUID.class);
            for (var job : jobs) process(job);
        } catch (RuntimeException failure) {
            log.warn("Show cancellation work deferred type={}", failure.getClass().getSimpleName());
        }
    }

    private void process(UUID job) {
        try {
            // All work here is local SQL. Losing the connection rolls back the entire order,
            // including the acknowledgement. The refund provider runs later on its own lease.
            transactions.run("CANCELLATION_BUSY", () -> {
                var orders = db.queryForList("""
                        SELECT aggregate_id FROM outbox_events WHERE id=? AND topic='SHOW_CANCELLED'
                          AND status='READY' AND available_at <= statement_timestamp() FOR UPDATE SKIP LOCKED
                        """, UUID.class, job);
                if (!orders.isEmpty()) closeOrder(job, orders.getFirst());
                return null;
            });
        } catch (RuntimeException failure) {
            log.warn("Show order deferred type={}", failure.getClass().getSimpleName());
            db.update("""
                    UPDATE outbox_events SET status=CASE WHEN attempts>=4 THEN 'DEAD' ELSE 'READY' END,
                        available_at=clock_timestamp() + 5 * power(2, least(attempts, 4)) * interval '1 second',
                        attempts=attempts+1, last_error='SHOW_ORDER_FAILED', updated_at=clock_timestamp()
                    WHERE id=? AND topic='SHOW_CANCELLED' AND status='READY' AND available_at<=statement_timestamp()
                    """, job);
        }
    }

    private void closeOrder(UUID job, UUID order) {
        var group = settlement.lock(order);
        if (group.published() || !db.queryForObject("""
                SELECT h.status='CANCELLED' FROM shows h JOIN orders o ON o.show_id=h.id WHERE o.id=?
                """, Boolean.class, order)) {
            throw new IllegalStateException("Cancellation requires a closed performance.");
        }
        boolean paid = "CONFIRMED".equals(group.status());
        if (paid || "HELD".equals(group.status())) {
            var payment = paid ? appliedPayment(order) : null;
            var at = settlement.now();
            if (paid) {
                int voided = db.update("""
                        UPDATE tickets SET status='VOID', voided_at=?, updated_at=?
                        WHERE status='VALID' AND order_seat_id IN (SELECT id FROM order_seats WHERE order_id=?)
                        """, at, at, order);
                if (voided != group.prices().size()) throw new IllegalStateException("Incomplete ticket group.");
            }
            release(group, paid ? "CANCELLED" : "RELEASED", at);
            if (paid) settlement.requestRefund(group, payment, "SHOW_CANCELLED", at);
        }

        db.update("""
                INSERT INTO notifications (recipient_id, source_event_id, kind, order_id, message)
                SELECT customer_id, ?, 'SHOW_CANCELLED', id,
                    'The show was cancelled. Your seats were released. Check My bookings for payment and refund details.'
                FROM orders WHERE id=?
                """, job, order);
        db.update("""
                INSERT INTO audit_log (action, entity_type, entity_id, request_id, safe_details)
                VALUES ('SHOW_CANCELLED', 'ORDER', ?, ?, '{}')
                """, order, job);
        db.update("""
                UPDATE outbox_events SET status='DONE', attempts=attempts+1, processed_at=clock_timestamp(),
                    last_error=NULL, updated_at=clock_timestamp() WHERE id=?
                """, job);
    }

    private UUID appliedPayment(UUID order) {
        return db.queryForObject("""
                SELECT p.id FROM payments p JOIN orders o ON o.id=p.order_id
                WHERE p.order_id=? AND p.status='SUCCEEDED' AND p.applied_at IS NOT NULL
                  AND p.amount_paise=o.total_paise AND p.currency=o.currency FOR UPDATE OF p
                """, UUID.class, order);
    }

    private void release(BookingSettlement.Group group, String target, Timestamp at) {
        int released = db.update("""
                UPDATE order_seats SET released_at=?, updated_at=? WHERE order_id=? AND released_at IS NULL
                """, at, at, group.order());
        if (released == 0 || released != group.prices().size()) {
            throw new IllegalStateException("Incomplete allocation group.");
        }
        db.update("""
                UPDATE orders SET status=?, close_reason='SHOW_CANCELLED', closed_at=?, updated_at=? WHERE id=?
                """, target, at, at, group.order());
    }
}
