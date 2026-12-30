package com.reservex.payment;

import java.util.UUID;

import com.reservex.http.ApiFailure;
import com.reservex.monitoring.BookingMetrics;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class RecoveryQueue {
    // Use exactly the same eligibility rules for the admin list and the locked commands.
    // A charge may be reconciled only against its matching final simulator result.
    static final String CASES = """
            SELECT p.id, p.order_id, o.booking_ref, e.title, p.status, p.created_at, p.amount_paise,
                   r.id AS refund_id, r.status AS refund_status,
                   coalesce((pc.status IN ('DEAD', 'DONE') OR (pc.status = 'READY' AND pc.last_error IS NOT NULL))
                     AND p.applied_at IS NULL AND r.id IS NULL
                     AND (p.status='PENDING' OR (p.status='SUCCEEDED' AND charge.outcome='SUCCEEDED'))
                     AND charge.operation_type='CHARGE' AND charge.outcome IN ('SUCCEEDED','FAILED')
                     AND charge.external_ref=p.provider_ref AND charge.currency=p.currency
                     AND charge.amount_paise=p.amount_paise, false) AS can_reconcile,
                   coalesce(rc.status='DEAD' AND p.status='SUCCEEDED'
                     AND r.amount_paise=p.amount_paise AND r.currency=p.currency
                     AND r.operation_key='refund/' || p.id || '/' || (r.attempts + CASE WHEN r.status='QUEUED' THEN 1 ELSE 0 END)
                     AND ((r.status='FAILED' AND payout.outcome='FAILED')
                       OR r.status IN ('PROCESSING','QUEUED'))
                     AND (payout.id IS NULL OR (payout.operation_type='REFUND'
                         AND payout.external_ref='sim-' || r.operation_key AND payout.amount_paise=r.amount_paise
                         AND payout.currency=r.currency AND payout.outcome IN ('FAILED','SUCCEEDED')))
                     AND NOT EXISTS (SELECT FROM simulator_operations previous
                         WHERE starts_with(previous.operation_key, 'refund/' || p.id || '/')
                           AND previous.operation_key <> r.operation_key AND previous.outcome <> 'FAILED'), false) AS can_retry
            FROM payments p JOIN orders o ON o.id=p.order_id
            JOIN shows h ON h.id=o.show_id JOIN events e ON e.id=h.event_id
            LEFT JOIN refunds r ON r.payment_id=p.id
            LEFT JOIN simulator_operations charge ON charge.operation_key='charge/' || p.id
            LEFT JOIN simulator_operations payout ON payout.operation_key=r.operation_key
            LEFT JOIN outbox_events pc ON pc.dedupe_key='PAYMENT_REQUESTED/' || p.id
            LEFT JOIN outbox_events rc ON rc.dedupe_key='REFUND_REQUESTED/' || r.id
            """;

    private final JdbcTemplate db;
    private final BookingMetrics metrics;

    RecoveryQueue(JdbcTemplate db, BookingMetrics metrics) {
        this.metrics = metrics;
        this.db = db;
    }

    void reconcile(UUID payment) {
        lockJob(payment, "PAYMENT_REQUESTED");
        db.queryForList("SELECT id FROM payments WHERE id=? FOR UPDATE", UUID.class, payment);
        requireEligible(payment, false);
        reopen("PAYMENT_REQUESTED", payment);
        metrics.reconciled(1);
    }

    void retry(UUID refund) {
        lockJob(refund, "REFUND_REQUESTED");
        db.queryForList("SELECT id FROM refunds WHERE id=? FOR UPDATE", UUID.class, refund);
        requireEligible(refund, true);
        // Only a definitive refusal advances the provider attempt. Unknown replies reuse the old key.
        db.update("""
                UPDATE refunds SET status='QUEUED', provider_ref=NULL, last_error=NULL,
                    operation_key='refund/' || payment_id || '/' || (attempts+1), updated_at=clock_timestamp()
                WHERE id=? AND status='FAILED'
                """, refund);
        reopen("REFUND_REQUESTED", refund);
    }

    private void lockJob(UUID id, String topic) {
        var rows = db.queryForList("""
                SELECT id FROM outbox_events WHERE dedupe_key=? AND topic=? AND aggregate_id=? FOR UPDATE
                """, UUID.class, topic + "/" + id, topic, id);
        if (rows.isEmpty()) throw new ApiFailure(HttpStatus.NOT_FOUND, "JOB_NOT_FOUND", "Choose an existing request.");
    }

    private void requireEligible(UUID id, boolean refund) {
        String select = refund ? "SELECT can_retry FROM (" : "SELECT can_reconcile FROM (";
        String target = refund ? " WHERE r.id=?) matches" : " WHERE p.id=?) matches";
        var eligible = db.queryForObject(select + CASES + target, Boolean.class, id);
        if (!Boolean.TRUE.equals(eligible)) {
            throw new ApiFailure(HttpStatus.CONFLICT, "NOT_RECOVERABLE",
                    "The job is active, complete or lacks a verified outcome. Reload the payment.");
        }
    }

    private void reopen(String topic, UUID id) {
        db.update("""
                UPDATE outbox_events SET status='READY', attempts=0, available_at=clock_timestamp(),
                    processed_at=NULL, last_error=NULL, updated_at=clock_timestamp() WHERE dedupe_key=?
                """, topic + "/" + id);
    }
}
