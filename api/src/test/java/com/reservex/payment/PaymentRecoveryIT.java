package com.reservex.payment;

import java.sql.DriverManager;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.reservex.payment.SimulatorLedger.Scenario;
import com.reservex.reservation.HoldHttpFixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.*;

// Run the real worker on demand so tests can interrupt specific commits.
@TestPropertySource(properties = {"reservex.expiry.enabled=false", "reservex.delivery.enabled=false"})
class PaymentRecoveryIT extends HoldHttpFixture {
    @Autowired PaymentAttempts attempts;
    @Autowired SimulatorLedger ledger;
    @Autowired PaymentCallbacks callbacks;
    @Autowired PaymentDispatch dispatch;
    @Autowired DeliveryQueue queue;

    private int count(String query, UUID id) {
        return db.queryForObject(query, Integer.class, id);
    }

    private SimulatorLedger.Entry capture(UUID payment) {
        var command = db.queryForObject("""
                SELECT p.provider_ref, p.amount_paise, p.currency, o.expires_at
                FROM payments p JOIN orders o ON p.order_id = o.id WHERE p.id = ?
                """, (rs, n) -> new SimulatorLedger.Command("charge/" + payment, "CHARGE",
                rs.getString(1), rs.getLong(2), rs.getString(3), rs.getTimestamp(4)), payment);
        return ledger.submit(command, Scenario.SUCCESS);
    }

    @Test
    void forgottenDispatchFindsTheExistingChargeAndNotifiesOnce() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"), seat("A6"));
        var id = attempts.start(owner.user(), order, "a").receipt().paymentId();
        capture(id);
        assertEquals("PENDING", attempts.read(owner.user(), id).status());
        // Simulate an older worker that acknowledged dispatch and then lost the callback.
        db.update("UPDATE outbox_events SET status = 'DONE', processed_at = now() WHERE aggregate_id = ?", id);
        dispatch.drain(true);
        dispatch.drain(true);
        assertEquals("CONFIRMED", status(order));
        assertEquals(1, count("SELECT count(*) FROM notifications WHERE order_id = ?", order));
    }

    @Test
    void blockedCallbackSamplesTimeAfterInventoryWaitAndRefundsOnceAfterResale() throws Exception {
        var old = buyer();
        var next = buyer();
        var a5 = seat("A5");
        var a6 = seat("A6");
        var order = timedHold(old, 550, a5, a6);
        var id = attempts.start(old.user(), order, "blocked").receipt().paymentId();
        var entry = capture(id);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var gate = block(a5)) {
            var delivery = pool.submit(() -> dispatch.deliver(entry));
            waitForLocks(gate, 1);
            assertTrue(db.queryForObject("SELECT clock_timestamp() < expires_at FROM orders WHERE id = ?",
                    Boolean.class, order));
            db.queryForList("""
                    SELECT pg_sleep(greatest(0, extract(epoch FROM expires_at - clock_timestamp())))
                    FROM orders WHERE id = ?
                    """, order);
            unlock(gate);
            delivery.get(5, TimeUnit.SECONDS);
        }
        assertEquals("EXPIRED", status(order));
        assertEquals(2, count("""
                SELECT count(*) FROM order_seats a JOIN orders o ON o.id = a.order_id
                JOIN payments p ON p.order_id = o.id JOIN refunds r ON r.payment_id = p.id
                WHERE o.id = ? AND o.closed_at >= o.expires_at AND a.released_at = o.closed_at
                  AND p.applied_at IS NULL AND p.settled_at = o.closed_at AND r.created_at = o.closed_at
                """, order));
        var newOrder = UUID.fromString(hold(next, "new", a5, a6).expect(201).get("orderId").asString());
        dispatch.deliver(entry);
        callbacks.receive(new PaymentCallbacks.Message(entry.reference() + "/another", entry.reference(),
                entry.amount(), entry.currency(), "SUCCEEDED"));
        dispatch.drain(true);
        assertEquals("HELD", status(newOrder));
        assertEquals(2, count("SELECT count(*) FROM order_seats WHERE order_id = ? AND released_at IS NULL", newOrder));
        assertEquals(0, tickets(order));
        assertEquals(1, count("""
                SELECT count(*) FROM refunds r JOIN outbox_events e ON e.aggregate_id = r.id
                WHERE r.payment_id = ? AND r.status = 'QUEUED' AND r.amount_paise = 999800
                  AND e.topic = 'REFUND_REQUESTED' AND e.status = 'READY'
                """, id));
        var read = send(old, "GET", "/payments/" + id, null, null).expect(200);
        assertFalse(read.has("bookingRef"));
        assertEquals("QUEUED", read.get("refundStatus").asString());
        assertEquals(1, count("SELECT count(*) FROM payment_events WHERE payment_id = ? AND disposition = 'REFUND_DUE'", id));
        System.out.println("T05 waited through deadline, replay after resale, zero old tickets, one refund, new pair intact");
    }

    private int tickets(UUID order) {
        return count("SELECT count(*) FROM tickets t JOIN order_seats a ON a.id = t.order_seat_id WHERE a.order_id = ?", order);
    }

    @Test
    void simultaneousDistinctSuccessEventsCannotApplyTwice() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"), seat("A6"));
        var id = attempts.start(owner.user(), order, "once").receipt().paymentId();
        var entry = capture(id);
        var second = new PaymentCallbacks.Message(entry.reference() + "/two", entry.reference(),
                entry.amount(), entry.currency(), entry.outcome());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var gate = block(seat("A6"))) {
            var a = pool.submit(() -> dispatch.deliver(entry));
            var b = pool.submit(() -> callbacks.receive(second));
            waitForLocks(gate, 2);
            unlock(gate);
            a.get(5, TimeUnit.SECONDS);
            b.get(5, TimeUnit.SECONDS);
        }
        dispatch.drain(true);
        assertEquals(2, tickets(order));
        assertEquals(1, count("SELECT count(*) FROM payment_events WHERE payment_id = ? AND disposition='APPLIED'", id));
        assertEquals(1, count("SELECT count(*) FROM payment_events WHERE payment_id = ? AND disposition='DUPLICATE_EFFECT'", id));
        assertEquals(0, count("SELECT count(*) FROM refunds WHERE payment_id = ?", id));
        assertEquals(1, count("SELECT count(*) FROM notifications WHERE order_id = ?", order));
    }

    @Test
    void independentExtraCaptureGetsItsOwnRefundOnly() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        var id = attempts.start(owner.user(), order, "once").receipt().paymentId();
        dispatch.send(id);
        var booking = attempts.read(owner.user(), id).bookingRef();
        assertNotNull(booking);
        var extra = UUID.randomUUID();
        db.update("""
                INSERT INTO payments (id, order_id, provider_ref, amount_paise)
                VALUES (?, ?, ?, 499900)
                """, extra, order, "sim-" + extra);
        var second = capture(extra);
        dispatch.deliver(second);
        dispatch.deliver(second);
        assertEquals(1, tickets(order));
        assertEquals(booking, attempts.read(owner.user(), id).bookingRef());
        assertNull(attempts.read(owner.user(), extra).bookingRef());
        assertEquals(1, count("SELECT count(*) FROM refunds WHERE payment_id = ? AND reason = 'EXTRA_CAPTURE'", extra));
        assertEquals(0, count("SELECT count(*) FROM refunds WHERE payment_id = ?", id));
    }

    @Test
    void preUpgradeCaptureGetsOneDecisionWithoutRewritingTheOriginalEvent() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        var id = attempts.start(owner.user(), order, "existing").receipt().paymentId();
        var entry = capture(id);
        db.update("""
                UPDATE payments SET status = 'SUCCEEDED', settled_at = now(), next_check_at = NULL WHERE id = ?
                """, id);
        db.update("""
                INSERT INTO payment_events (payment_id, external_event_id, event_type,
                    observed_amount_paise, observed_currency, disposition)
                VALUES (?, ?, 'CHARGE_SUCCEEDED', 499900, 'INR', 'RECEIVED')
                """, id, entry.reference() + "/result");
        db.update("UPDATE outbox_events SET status = 'DONE', processed_at = now() WHERE aggregate_id = ?", id);
        dispatch.drain(true);
        dispatch.drain(true);
        assertEquals("CONFIRMED", status(order));
        assertEquals(1, tickets(order));
        assertEquals(2, count("SELECT count(*) FROM payment_events WHERE payment_id = ?", id));
        assertEquals(1, count("SELECT count(*) FROM simulator_operations WHERE operation_key = 'charge/' || ?", id));
    }

    @Test
    void onlyOneWorkerCanClaimAndAnExpiredOwnerCannotAcknowledge() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        var id = attempts.start(owner.user(), order, "crash").receipt().paymentId();
        var lost = queue.claim(id).orElseThrow();
        assertTrue(queue.claim(id).isEmpty());
        capture(id);
        db.update("UPDATE outbox_events SET lease_until = now() WHERE id = ?", lost.event());
        var second = queue.claim(id).orElseThrow();
        assertNotEquals(lost.owner(), second.owner());
        assertFalse(queue.finish(lost, null));
        db.update("UPDATE outbox_events SET lease_until = now() WHERE id = ?", second.event());
        dispatch.drain(false);
        assertEquals(1, tickets(order));
        assertEquals(1, count("SELECT count(*) FROM notifications WHERE order_id = ?", order));
        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE id = ? AND status = 'DONE'", lost.event()));
    }

    @Test
    void fifthFailureParksTheEventForReviewAndPreservesThePendingAttempt() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        var id = attempts.start(owner.user(), order, "backoff").receipt().paymentId();
        for (int i = 0; i < 5; i++) {
            var lease = queue.claim(id).orElseThrow();
            assertTrue(queue.finish(lease, "DELIVERY_FAILED"));
            assertTrue(queue.claim(id).isEmpty());
            assertEquals(5 << i, db.queryForObject("""
                    SELECT round(extract(epoch FROM available_at - updated_at))::int FROM outbox_events WHERE id = ?
                    """, Integer.class, lease.event()));
            db.update("UPDATE outbox_events SET available_at = now() WHERE id = ?", lease.event());
        }
        dispatch.drain(true);
        assertEquals(1, count("""
                SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND status = 'DEAD'
                AND attempts = 5 AND lease_owner IS NULL AND last_error = 'DELIVERY_FAILED'
                """, id));
        assertEquals("PENDING", attempts.read(owner.user(), id).status());
        assertEquals(0, tickets(order));
    }

    @Test
    void ticketInsertFailureRollsBackTheWholeBookingThenRecovers() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"), seat("A6"));
        var id = attempts.start(owner.user(), order, "ticket").receipt().paymentId();
        try (var conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()); var sql = conn.createStatement()) {
            assertEquals("reservex_race", conn.getCatalog());
            sql.execute("REVOKE INSERT (ticket_ref) ON reservex.tickets FROM reservex_app");
            try {
                dispatch.send(id);
            } finally {
                sql.execute("GRANT INSERT (ticket_ref) ON reservex.tickets TO reservex_app");
            }
        }
        assertEquals("SUCCEEDED", ledger.lookup("charge/" + id).outcome());
        assertEquals("PENDING", attempts.read(owner.user(), id).status());
        assertEquals("HELD", status(order));
        assertEquals(0, tickets(order));
        assertEquals(0, count("SELECT count(*) FROM payment_events WHERE payment_id = ?", id));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND topic = 'BOOKING_CONFIRMED'", order));
        db.update("UPDATE outbox_events SET available_at = now() WHERE aggregate_id = ?", id);
        dispatch.drain(false);
        assertEquals(2, tickets(order));
        assertEquals(1, count("SELECT count(*) FROM notifications WHERE order_id = ?", order));
    }

    @Test
    void interruptedNoticeDeliveryCannotNotifyTwice() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        var id = attempts.start(owner.user(), order, "notice").receipt().paymentId();
        dispatch.send(id);
        dispatch.drain(false);
        db.update("""
                UPDATE outbox_events SET status = 'RUNNING', lease_owner = 'old', lease_until = now(), processed_at = NULL
                WHERE topic = 'BOOKING_CONFIRMED' AND aggregate_id = ?
                """, order);
        dispatch.drain(false);
        assertEquals(1, count("SELECT count(*) FROM notifications WHERE order_id = ?", order));
        assertEquals(1, count("""
                SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND topic = 'BOOKING_CONFIRMED'
                AND attempts = 2 AND status = 'DONE'
                """, order));
    }

    @Test
    void releasedHoldWithoutDispatchCannotCreateAFreshCapture() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        var id = attempts.start(owner.user(), order, "unsent").receipt().paymentId();
        send(owner, "DELETE", "/reservations/" + order, null, null).expect(204);
        dispatch.drain(true);
        assertEquals("FAILED", attempts.read(owner.user(), id).status());
        assertEquals("FAILED", ledger.lookup("charge/" + id).outcome());
        assertEquals(0, count("SELECT count(*) FROM refunds WHERE payment_id = ?", id));
    }

    @Test
    void changedGroupAndCancelledShowStopConfirmationAcrossTheWholeOrder() throws Exception {
        var owner = buyer();
        var first = timedHold(owner, 60000, seat("A5"), seat("A6"));
        var firstId = attempts.start(owner.user(), first, "blocked").receipt().paymentId();
        var capture = capture(firstId);
        db.update("UPDATE show_seats SET blocked = true WHERE id = ?", seat("A6"));
        dispatch.deliver(capture);
        assertEquals(0, tickets(first));
        assertEquals(0, live(seat("A5")));
        assertEquals("RELEASED", status(first));
        assertEquals("QUEUED", attempts.read(owner.user(), firstId).refundStatus());
        var second = timedHold(owner, 60000, seat("A5"));
        var secondId = attempts.start(owner.user(), second, "cancelled").receipt().paymentId();
        var another = capture(secondId);
        db.update("UPDATE shows SET status = 'CANCELLED', cancelled_at = now() WHERE id = ?", show);
        dispatch.deliver(another);
        assertEquals(0, live(seat("A5")));
        assertEquals(0, tickets(second));
        assertEquals(1, count("SELECT count(*) FROM refunds WHERE payment_id = ? AND reason='SHOW_CANCELLED'", secondId));
    }
}
