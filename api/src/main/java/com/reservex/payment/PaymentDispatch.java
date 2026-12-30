package com.reservex.payment;

import java.util.UUID;

import com.reservex.http.ApiFailure;
import com.reservex.payment.SimulatorLedger.Entry;
import com.reservex.payment.SimulatorLedger.Scenario;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Service
class PaymentDispatch {
    private static final Logger log = LoggerFactory.getLogger(PaymentDispatch.class);
    private final JdbcTemplate db;
    private final SimulatorLedger provider;
    private final PaymentCallbacks callbacks;
    private final Scenario scenario;

    PaymentDispatch(JdbcTemplate db, SimulatorLedger provider, PaymentCallbacks callbacks, Environment env) {
        this.db = db;
        this.provider = provider;
        this.callbacks = callbacks;
        this.scenario = env.matchesProfiles("local")
                ? env.getProperty("reservex.simulator.scenario", Scenario.class, Scenario.SUCCESS)
                : Scenario.SUCCESS;
    }

    void send(UUID payment) {
        try {
            var commands = db.query("""
                    SELECT p.provider_ref, p.amount_paise, p.currency, o.expires_at
                    FROM payments p JOIN orders o ON o.id = p.order_id
                    JOIN outbox_events e ON e.aggregate_id = p.id AND e.topic = 'PAYMENT_REQUESTED'
                    WHERE p.id = ? AND p.status = 'PENDING' AND e.status = 'READY'
                    """, (rs, n) -> new SimulatorLedger.Command("charge/" + payment, "CHARGE", rs.getString(1),
                    rs.getLong(2), rs.getString(3), rs.getTimestamp(4)), payment);
            if (commands.isEmpty()) return;

            var entry = provider.submit(commands.getFirst(), scenario);
            if (entry.scenario() == Scenario.TIMEOUT) {
                // The outcome is unknown to the application. Preserve the pending attempt and original key.
                db.update("""
                        UPDATE outbox_events SET attempts = attempts + 1, last_error = 'SIMULATED_TIMEOUT',
                            updated_at = clock_timestamp()
                        WHERE aggregate_id = ? AND topic = 'PAYMENT_REQUESTED' AND status = 'READY'
                        """, payment);
                return;
            }
            db.update("""
                    UPDATE outbox_events SET status = 'DONE', attempts = attempts + 1,
                        processed_at = clock_timestamp(), updated_at = clock_timestamp()
                    WHERE aggregate_id = ? AND topic = 'PAYMENT_REQUESTED' AND status = 'READY'
                    """, payment);
            if (!"PENDING".equals(entry.outcome())) deliver(entry);
        } catch (DataAccessException | TransactionException | ApiFailure unavailable) {
            // The original 202 remains valid even when the handoff or the callback failed.
            log.warn("Payment handoff incomplete. Check the persisted attempt before any retry.");
        }
    }

    void deliver(Entry entry) {
        var event = new PaymentCallbacks.Message(entry.reference() + "/result", entry.reference(),
                entry.amount(), entry.currency(), entry.outcome());
        callbacks.receive(event);
        if (entry.scenario() == Scenario.DUPLICATE_SUCCESS) {
            callbacks.receive(event);
            callbacks.receive(new PaymentCallbacks.Message(entry.reference() + "/repeat", entry.reference(),
                    entry.amount(), entry.currency(), entry.outcome()));
        }
    }
}
