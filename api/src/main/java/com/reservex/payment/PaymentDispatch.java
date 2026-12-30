package com.reservex.payment;

import java.util.UUID;

import com.reservex.payment.SimulatorLedger.Entry;
import com.reservex.payment.SimulatorLedger.Scenario;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class PaymentDispatch {
    private static final Logger log = LoggerFactory.getLogger(PaymentDispatch.class);
    private final JdbcTemplate db;
    private final SimulatorLedger provider;
    private final PaymentCallbacks callbacks;
    private final DeliveryQueue queue;
    private final Scenario scenario;

    PaymentDispatch(JdbcTemplate db, SimulatorLedger provider, PaymentCallbacks callbacks,
                    DeliveryQueue queue, Environment env) {
        this.db = db;
        this.provider = provider;
        this.callbacks = callbacks;
        this.queue = queue;
        this.scenario = env.matchesProfiles("local")
                ? env.getProperty("reservex.simulator.scenario", Scenario.class, Scenario.SUCCESS)
                : Scenario.SUCCESS;
    }

    // An immediate attempt after commit uses the same lease as the background worker.
    void send(UUID payment) {
        try {
            queue.claim(payment).ifPresent(this::process);
        } catch (RuntimeException unavailable) {
            log.warn("Payment queued for background delivery.");
        }
    }

    void drain(boolean startup) {
        queue.reconcile(startup);
        for (int i = 0; i < 25; i++) {
            var next = queue.claim(null);
            if (next.isEmpty()) return;
            process(next.get());
        }
    }

    private void process(DeliveryQueue.Claim claim) {
        String error = null;
        try {
            if ("PAYMENT_REQUESTED".equals(claim.topic())) {
                error = charge(claim.aggregate());
            } else {
                queue.notifyOwner(claim);
            }
        } catch (RuntimeException failure) {
            // Keep SQL, provider payloads and credentials out of the persisted failure description.
            error = "DELIVERY_FAILED";
            log.warn("Delivery failed topic={} type={}", claim.topic(), failure.getClass().getSimpleName());
        }
        if (!queue.finish(claim, error)) log.warn("Delivery lease expired topic={}", claim.topic());
    }

    private String charge(UUID payment) {
        var commands = db.query("""
                SELECT p.provider_ref, p.amount_paise, p.currency, o.expires_at, p.status,
                       o.status = 'HELD' AND o.expires_at > clock_timestamp() AND h.status = 'PUBLISHED'
                FROM payments p JOIN orders o ON o.id = p.order_id JOIN shows h ON h.id = o.show_id
                WHERE p.id = ? AND (p.status = 'PENDING' OR (p.status = 'SUCCEEDED' AND p.applied_at IS NULL
                    AND NOT EXISTS (SELECT FROM refunds r WHERE r.payment_id = p.id)))
                """, (rs, n) -> new Request(new SimulatorLedger.Command("charge/" + payment, "CHARGE", rs.getString(1),
                rs.getLong(2), rs.getString(3), rs.getTimestamp(4)), rs.getString(5), rs.getBoolean(6)), payment);
        if (commands.isEmpty()) return null;

        var request = commands.getFirst();
        var command = request.command();
        var previous = provider.find(command.key());
        if (previous.isEmpty() && !"PENDING".equals(request.status())) return "MISSING_CAPTURE";
        // Always recover an existing charge, even after expiry. An unsent, invalid hold can only decline.
        var entry = previous.orElseGet(() -> provider.submit(command, request.active() ? scenario : Scenario.FAILURE));
        if (!command.reference().equals(entry.reference()) || !command.type().equals(entry.type())) {
            return "PROVIDER_MISMATCH";
        }
        if (previous.isEmpty() && entry.scenario() == Scenario.TIMEOUT) return "SIMULATED_TIMEOUT";
        // A delayed operation has been accepted. The simulator clock notifies us when it settles.
        if ("PENDING".equals(entry.outcome())) return null;
        if (previous.isPresent()) {
            callbacks.receive(message(entry, "/reconcile"));
        } else {
            deliver(entry);
        }
        return db.queryForObject("SELECT status = 'PENDING' FROM payments WHERE id = ?", Boolean.class, payment)
                ? "PAYMENT_REVIEW" : null;
    }

    private record Request(SimulatorLedger.Command command, String status, boolean active) {}

    void deliver(Entry entry) {
        var event = message(entry, "/result");
        callbacks.receive(event);
        if (entry.scenario() == Scenario.DUPLICATE_SUCCESS) {
            callbacks.receive(event);
            callbacks.receive(message(entry, "/repeat"));
        }
    }

    private PaymentCallbacks.Message message(Entry entry, String suffix) {
        return new PaymentCallbacks.Message(entry.reference() + suffix, entry.reference(),
                entry.amount(), entry.currency(), entry.outcome());
    }
}
