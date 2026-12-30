package com.reservex.payment;

import java.util.Optional;
import java.util.UUID;

import com.reservex.db.ShortTransactions;
import com.reservex.monitoring.BookingMetrics;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

// A claim is a short transaction. No lease holds a JDBC connection while work runs.
@Component
class DeliveryQueue {
    record Claim(UUID event, UUID aggregate, String topic, String owner) {}

    private final JdbcTemplate db;
    private final ShortTransactions transactions;
    private final BookingMetrics metrics;

    DeliveryQueue(JdbcTemplate db, ShortTransactions transactions, BookingMetrics metrics) {
        this.metrics = metrics;
        this.db = db;
        this.transactions = transactions;
    }

    Optional<Claim> claim(UUID payment) {
        return claim(payment, false);
    }

    Optional<Claim> claimRefund(UUID refund) {
        return claim(refund, true);
    }

    private Optional<Claim> claim(UUID aggregate, boolean refund) {
        String owner = UUID.randomUUID().toString();
        return transactions.run("DELIVERY_BUSY", () -> db.query("""
                WITH candidate AS (
                    SELECT id FROM outbox_events
                    WHERE (topic = ? OR (topic = 'BOOKING_CONFIRMED' AND ?))
                      AND (?::uuid IS NULL OR aggregate_id = ?)
                      AND ((status = 'READY' AND available_at <= statement_timestamp())
                        OR (status = 'RUNNING' AND lease_until <= statement_timestamp()))
                    ORDER BY available_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE outbox_events e SET status = 'RUNNING', lease_owner = ?,
                    lease_until = clock_timestamp() + interval '10 seconds', updated_at = clock_timestamp()
                FROM candidate WHERE e.id = candidate.id
                RETURNING e.id, e.aggregate_id, e.topic
                """, (rs, n) -> new Claim(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), owner), refund ? "REFUND_REQUESTED" : "PAYMENT_REQUESTED",
                !refund && aggregate == null, aggregate, aggregate, owner).stream().findFirst());
    }

    // A stale process cannot acknowledge or reschedule another worker's lease.
    boolean finish(Claim claim, String error) {
        return transactions.run("DELIVERY_BUSY", () -> finishLocked(claim, error));
    }

    // The refund result and lease acknowledgement share one transaction.
    boolean finishLocked(Claim claim, String error) {
        return db.update("""
                UPDATE outbox_events SET
                    status = CASE WHEN ?::text IS NULL THEN 'DONE' WHEN attempts >= 4 THEN 'DEAD' ELSE 'READY' END,
                    available_at = CASE WHEN ?::text IS NULL THEN available_at ELSE clock_timestamp()
                        + least(300, 5 * power(2, least(attempts, 6))) * interval '1 second' END,
                    processed_at = CASE WHEN ?::text IS NULL THEN clock_timestamp() END,
                    lease_owner = NULL, lease_until = NULL, attempts = attempts + 1,
                    last_error = ?, updated_at = clock_timestamp()
                WHERE id = ? AND status = 'RUNNING' AND lease_owner = ? AND lease_until > clock_timestamp()
                """, error, error, error, error, claim.event(), claim.owner()) == 1;
    }

    // Older dispatches could be marked DONE before the notification arrived. Reopen only unresolved
    // operations. Leave live leases, failed-work backoff and manual-review rows alone.
    void reconcile(boolean startup) {
        transactions.run("DELIVERY_BUSY", () -> {
            int reopened = db.update("""
                WITH missed AS (
                    SELECT e.id FROM payments p
                    JOIN outbox_events e ON e.dedupe_key = 'PAYMENT_REQUESTED/' || p.id
                    LEFT JOIN simulator_operations s ON s.operation_key = 'charge/' || p.id
                    WHERE e.topic = 'PAYMENT_REQUESTED' AND e.aggregate_id = p.id
                      AND (e.status = 'DONE' OR (? AND e.status = 'READY' AND e.last_error = 'SIMULATED_TIMEOUT'))
                      AND ((p.status = 'PENDING' AND (? OR p.next_check_at <= statement_timestamp())
                            AND s.outcome IS DISTINCT FROM 'PENDING')
                        OR (p.status = 'SUCCEEDED' AND p.applied_at IS NULL AND s.outcome = 'SUCCEEDED'
                            AND NOT EXISTS (SELECT FROM refunds r WHERE r.payment_id = p.id)))
                    ORDER BY e.available_at, e.id LIMIT 25 FOR UPDATE OF e SKIP LOCKED
                )
                UPDATE outbox_events e SET status = 'READY', available_at = clock_timestamp(),
                    processed_at = NULL, updated_at = clock_timestamp()
                FROM missed WHERE e.id = missed.id
                """, startup, startup);
            metrics.reconciled(reopened);
            return reopened;
        });
    }

    void notifyOwner(Claim claim) {
        transactions.run("DELIVERY_BUSY", () -> {
            int rows = db.update("""
                    INSERT INTO notifications (recipient_id, source_event_id, kind, order_id, message)
                    SELECT o.customer_id, ?, 'BOOKING_CONFIRMED', o.id,
                        CASE WHEN o.status = 'CANCELLED' OR h.status = 'CANCELLED'
                            THEN 'Your earlier booking is now cancelled. Check its refund status.'
                            ELSE 'Your demo booking is confirmed.' END
                    FROM orders o JOIN shows h ON h.id=o.show_id WHERE o.id = ? AND o.confirmed_at IS NOT NULL
                    ON CONFLICT (recipient_id, source_event_id, kind) DO NOTHING
                    """, claim.event(), claim.aggregate());
            if (rows == 0 && !db.queryForObject("SELECT EXISTS (SELECT FROM notifications WHERE source_event_id = ?)",
                    Boolean.class, claim.event())) {
                throw new IllegalStateException("Confirmation has no booking.");
            }
            return null;
        });
    }
}
