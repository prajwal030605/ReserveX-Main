package com.reservex.payment;

import java.util.Map;
import java.util.UUID;

import com.reservex.db.ShortTransactions;
import com.reservex.payment.DeliveryQueue.Claim;
import com.reservex.payment.SimulatorLedger.Scenario;
import com.reservex.reservation.HoldHttpFixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = {"reservex.delivery.enabled=false", "reservex.expiry.enabled=false"})
class RefundRecoveryIT extends HoldHttpFixture {
    @Autowired SimulatorLedger ledger;
    @Autowired ShortTransactions transactions;
    @Autowired DeliveryQueue queue;
    @Autowired RefundDispatch refunds;

    private Session owner;
    private UUID order;
    private UUID refund;

    private void cancelPair() throws Exception {
        owner = buyer();
        order = timedHold(owner, 60000, seat("A5"), seat("A6"));
        send(owner, "POST", "/payments", Map.of("orderId", order), "pay").expect(202);
        var body = send(owner, "POST", "/bookings/" + order + "/cancel", Map.of("confirm", true),
                "cancel").expect(200);
        refund = UUID.fromString(body.get("refundId").asString());
    }

    private JsonNode receipt() throws Exception {
        return send(owner, "GET", "/bookings/" + order, null, null).expect(200);
    }

    private RefundDispatch worker(String scenario) {
        var env = new MockEnvironment().withProperty("reservex.simulator.refund-scenario", scenario);
        env.setActiveProfiles("local");
        return new RefundDispatch(db, transactions, queue, ledger, env);
    }

    private Claim claim() {
        return queue.claimRefund(refund).orElseThrow();
    }

    private void makeDue() {
        db.update("UPDATE outbox_events SET available_at = now() WHERE aggregate_id = ? AND status='READY'", refund);
    }

    private int effects() {
        return db.queryForObject("""
                SELECT count(*) FROM simulator_operations s JOIN refunds r
                  ON starts_with(s.operation_key, 'refund/' || r.payment_id || '/')
                WHERE r.id = ? AND s.operation_type='REFUND' AND s.outcome='SUCCEEDED'
                """, Integer.class, refund);
    }

    @Test
    void t08ReclaimAfterAcceptanceBeforeAcknowledgement() throws Exception {
        cancelPair();
        var lost = claim();
        var attempt = refunds.prepare(lost);
        var result = ledger.submit(attempt.command(), Scenario.SUCCESS);
        assertEquals(1, effects());
        assertEquals("PROCESSING", receipt().get("refundStatus").asString());
        // Stop before settlement. Simulate passage of the lease deadline on the isolated database.
        assertTrue(queue.claimRefund(refund).isEmpty());
        db.update("UPDATE outbox_events SET lease_until=clock_timestamp() WHERE id=?", lost.event());
        var recovered = claim();
        assertNull(refunds.prepare(lost));
        refunds.settle(lost, attempt, result);
        assertEquals("PROCESSING", receipt().get("refundStatus").asString());
        worker("FAILURE").process(recovered);
        refunds.process(lost);
        assertEquals("SUCCEEDED", receipt().get("refundStatus").asString());
        assertEquals(1, receipt().get("refundAttempts").asInt());
        assertEquals(1, effects());
        assertEquals(1, db.queryForObject("""
                SELECT count(*) FROM audit_log WHERE entity_id=? AND action='REFUND_SUCCEEDED'
                """, Integer.class, refund));
        assertTrue(queue.claimRefund(refund).isEmpty());
        System.out.println("T08 lost lease after capture, 1 refund effect, 1 acknowledgement, 1 audit");
    }

    @Test
    void timeoutReconcilesEvenIfConfigurationChanges() throws Exception {
        cancelPair();
        worker("TIMEOUT").process(claim());
        assertEquals(1, effects());
        assertEquals("PROCESSING", receipt().get("refundStatus").asString());
        assertTrue(queue.claimRefund(refund).isEmpty());
        makeDue();
        worker("FAILURE").process(claim());
        assertEquals("SUCCEEDED", receipt().get("refundStatus").asString());
        assertEquals(1, effects());
        assertEquals(1, receipt().get("refundAttempts").asInt());
    }

    @Test
    void repeatedRefusalStopsAfterFiveRecordedAttempts() throws Exception {
        cancelPair();
        var worker = worker("FAILURE");
        for (int i = 1; i <= 5; i++) {
            makeDue();
            worker.process(claim());
            assertEquals(i, receipt().get("refundAttempts").asInt());
            assertTrue(queue.claimRefund(refund).isEmpty());
        }
        assertEquals("FAILED", receipt().get("refundStatus").asString());
        assertEquals("CANCELLED", status(order));
        assertEquals("VOID", receipt().get("ticketStatus").asString());
        assertEquals(0, live(seat("A5")));
        assertEquals(0, effects());
        assertEquals(5, db.queryForObject("""
                SELECT count(*) FROM audit_log WHERE entity_id=? AND action='REFUND_FAILED'
                """, Integer.class, refund));
        assertEquals("DEAD", db.queryForObject("SELECT status FROM outbox_events WHERE aggregate_id=?",
                String.class, refund));
    }

    @Test
    void unknownResultNeverAuthorizesAnotherAttempt() throws Exception {
        cancelPair();
        var lease = claim();
        var attempt = refunds.prepare(lease);
        ledger.submit(attempt.command(), Scenario.SUCCESS);
        for (int i = 0; i < 5; i++) {
            assertTrue(queue.finish(lease, "REFUND_DELIVERY_FAILED"));
            if (i < 4) {
                makeDue();
                lease = claim();
                assertEquals(attempt, refunds.prepare(lease));
            }
        }
        refunds.drain();
        assertEquals("PROCESSING", receipt().get("refundStatus").asString());
        assertTrue(receipt().path("refundNeedsReview").asBoolean(false));
        assertEquals(1, effects());
    }
}
