package com.reservex.payment;

import java.sql.Timestamp;
import java.util.UUID;

import com.reservex.db.ShortTransactions;
import com.reservex.payment.DeliveryQueue.Claim;
import com.reservex.payment.SimulatorLedger.Command;
import com.reservex.payment.SimulatorLedger.Entry;
import com.reservex.payment.SimulatorLedger.Scenario;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class RefundDispatch {
    enum Mode { SUCCESS, TIMEOUT, FAIL_ONCE, FAILURE }
    record Attempt(Command command, int number) {}

    private static final Logger log = LoggerFactory.getLogger(RefundDispatch.class);
    private final JdbcTemplate db;
    private final ShortTransactions transactions;
    private final DeliveryQueue queue;
    private final SimulatorLedger simulator;
    private final Mode mode;

    RefundDispatch(JdbcTemplate db, ShortTransactions transactions, DeliveryQueue queue,
                   SimulatorLedger simulator, Environment env) {
        this.db = db;
        this.transactions = transactions;
        this.queue = queue;
        this.simulator = simulator;
        this.mode = env.matchesProfiles("local")
                ? env.getProperty("reservex.simulator.refund-scenario", Mode.class, Mode.SUCCESS)
                : Mode.SUCCESS;
    }

    void drain() {
        for (int i = 0; i < 25; i++) {
            var claim = queue.claimRefund(null);
            if (claim.isEmpty()) return;
            process(claim.get());
        }
    }

    void process(Claim claim) {
        try {
            var attempt = prepare(claim);
            if (attempt == null) return;
            var command = attempt.command();
            // No application transaction spans the call to the independent simulator.
            var prior = simulator.find(command.key());
            var result = prior.orElseGet(() -> simulator.submit(command, scenario(attempt.number())));
            if (prior.isEmpty() && result.scenario() == Scenario.TIMEOUT) {
                queue.finish(claim, "SIMULATED_TIMEOUT");
                return;
            }
            settle(claim, attempt, result);
        } catch (RuntimeException failure) {
            // Delivery failure leaves the provider outcome unknown. Keep the same attempt identity.
            log.warn("Refund delivery deferred type={}", failure.getClass().getSimpleName());
            queue.finish(claim, "REFUND_DELIVERY_FAILED");
        }
    }

    private Scenario scenario(int number) {
        return switch (mode) {
            case SUCCESS -> Scenario.SUCCESS;
            case TIMEOUT -> Scenario.TIMEOUT;
            case FAILURE -> Scenario.FAILURE;
            case FAIL_ONCE -> number == 1 ? Scenario.FAILURE : Scenario.SUCCESS;
        };
    }

    // Serialize against lease reclamation. A worker returning late cannot settle a replacement's attempt.
    private Integer lockLease(Claim claim) {
        var rows = db.queryForList("""
                SELECT attempts FROM outbox_events WHERE id = ? AND topic = 'REFUND_REQUESTED'
                  AND aggregate_id = ? AND status = 'RUNNING' AND lease_owner = ? AND lease_until > clock_timestamp()
                FOR UPDATE
                """, Integer.class, claim.event(), claim.aggregate(), claim.owner());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    Attempt prepare(Claim claim) {
        return transactions.run("REFUND_BUSY", () -> {
            if (lockLease(claim) == null) return null;
            var id = claim.aggregate();
            var row = db.queryForObject("""
                    SELECT r.operation_key, r.amount_paise, r.currency, r.created_at, r.status, r.attempts, r.payment_id
                    FROM refunds r JOIN payments p ON p.id = r.payment_id
                    WHERE r.id = ? AND p.status = 'SUCCEEDED' AND p.amount_paise = r.amount_paise
                        AND p.currency = r.currency FOR UPDATE OF r
                    """, (rs, n) -> new Refund(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getTimestamp(4),
                    rs.getString(5), rs.getInt(6), rs.getObject(7, UUID.class)), id);
            if ("SUCCEEDED".equals(row.status())) {
                finish(claim, null);
                return null;
            }
            int number = row.attempts();
            if ("QUEUED".equals(row.status())) {
                number++;
                db.update("""
                        UPDATE refunds SET status = 'PROCESSING', attempts = ?, updated_at = clock_timestamp()
                        WHERE id = ?
                        """, number, id);
            } else if (!"PROCESSING".equals(row.status())) {
                throw new IllegalStateException("Refund is awaiting review.");
            }
            if (!row.key().equals("refund/" + row.payment() + "/" + number)) {
                throw new IllegalStateException("Unexpected refund operation.");
            }
            return new Attempt(new Command(row.key(), "REFUND", "sim-" + row.key(), row.amount(),
                    row.currency(), row.created()), number);
        });
    }

    private record Refund(String key, long amount, String currency, Timestamp created,
                          String status, int attempts, UUID payment) {}

    void settle(Claim claim, Attempt attempt, Entry result) {
        var command = attempt.command();
        if (!result.key().equals(command.key()) || !"REFUND".equals(result.type())
                || !result.reference().equals(command.reference()) || result.amount() != command.amount()
                || !result.currency().equals(command.currency())) {
            throw new IllegalStateException("Mismatched refund result.");
        }
        transactions.run("REFUND_BUSY", () -> {
            var failures = lockLease(claim);
            if (failures == null) return null;
            var id = claim.aggregate();
            var payment = db.queryForObject("""
                    SELECT payment_id FROM refunds WHERE id = ? AND operation_key = ?
                    AND status = 'PROCESSING' AND attempts = ? FOR UPDATE
                    """, UUID.class, id, result.key(), attempt.number());
            // A fresh key is safe only for a matching, final refusal in the durable ledger.
            if (!result.equals(simulator.lookup(result.key()))
                    || !("FAILED".equals(result.outcome()) || "SUCCEEDED".equals(result.outcome()))) {
                throw new IllegalStateException("Unverified refund result.");
            }
            boolean success = "SUCCEEDED".equals(result.outcome());
            var at = db.queryForObject("SELECT clock_timestamp()", Timestamp.class);
            String error = success ? null : "REFUND_DECLINED";
            db.update("""
                    UPDATE refunds SET status = ?, provider_ref = ?, last_error = ?, completed_at = ?, updated_at = ?
                    WHERE id = ?
                    """, result.outcome(), result.reference(), error, success ? at : null, at, id);
            db.update("""
                    INSERT INTO audit_log (action, entity_type, entity_id, request_id, safe_details, created_at)
                    VALUES (?, 'REFUND', ?, ?, jsonb_build_object('attempt', ?, 'operationKey', ?::text), ?)
                    """, "REFUND_" + result.outcome(), id, claim.event(), attempt.number(), result.key(), at);
            if (success || failures >= 4) {
                db.update("""
                        INSERT INTO notifications (recipient_id, source_event_id, kind, order_id, message)
                        SELECT o.customer_id, ?, ?, o.id, ?
                        FROM payments p JOIN orders o ON o.id=p.order_id WHERE p.id=?
                        ON CONFLICT (recipient_id, source_event_id, kind) DO NOTHING
                        """, claim.event(), "REFUND_" + result.outcome(), success
                        ? "Your full simulated refund was completed."
                        : "Your simulated refund could not be completed. Check your booking for updates.", payment);
            } else {
                db.update("""
                        UPDATE refunds SET status = 'QUEUED', operation_key = ?, provider_ref = NULL, updated_at = ?
                        WHERE id = ?
                        """, "refund/" + payment + "/" + (attempt.number() + 1), at, id);
            }
            finish(claim, error);
            return null;
        });
    }

    private void finish(Claim claim, String error) {
        if (!queue.finishLocked(claim, error)) throw new IllegalStateException("Refund lease expired.");
    }
}
