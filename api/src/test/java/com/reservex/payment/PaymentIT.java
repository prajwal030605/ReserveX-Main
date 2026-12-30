package com.reservex.payment;

import java.sql.DriverManager;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import com.reservex.payment.SimulatorLedger.Scenario;
import com.reservex.reservation.HoldHttpFixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = {
        "reservex.expiry.enabled=false",
        "reservex.delivery.enabled=false",
        "reservex.simulator.scenario=DUPLICATE_SUCCESS"
})
class PaymentIT extends HoldHttpFixture {
    @Autowired PaymentAttempts attempts;
    @Autowired SimulatorLedger ledger;
    @Autowired PaymentCallbacks callbacks;
    @Autowired DeliveryQueue queue;

    private Reply pay(Session customer, UUID order, String key) throws Exception {
        return send(customer, "POST", "/payments", Map.of("orderId", order), key);
    }

    private PaymentDispatch dispatch(Scenario scenario) {
        var env = new MockEnvironment().withProperty("reservex.simulator.scenario", scenario.name());
        env.setActiveProfiles("local");
        return new PaymentDispatch(db, ledger, callbacks, queue, env);
    }

    private int count(String query, UUID id) {
        return db.queryForObject(query, Integer.class, id);
    }

    private void assertSingleAttempt(UUID order) {
        assertEquals(1, count("SELECT count(*) FROM payments WHERE order_id = ?", order));
        assertEquals(1, count("""
                SELECT count(*) FROM simulator_operations s JOIN payments p ON s.external_ref = p.provider_ref
                WHERE p.order_id = ?
                """, order));
    }

    @Test
    void replayReturnsOriginalReceiptWhilePollingReturnsOneCapture() throws Exception {
        var owner = buyer();
        var held = hold(owner, "key", seat("A5"), seat("A6")).expect(201);
        var order = UUID.fromString(held.get("orderId").asString());
        var receipt = pay(owner, order, "key").expect(202);
        var payment = UUID.fromString(receipt.get("paymentId").asString());
        assertEquals("PENDING", receipt.get("status").asString());
        assertEquals(999800, receipt.get("amountPaise").asLong());
        assertEquals("INR", receipt.get("currency").asString());
        assertEquals(order.toString(), receipt.get("orderId").asString());
        assertEquals(receipt, pay(owner, order, "key").expect(202));
        assertEquals("KEY_REUSED", pay(owner, UUID.randomUUID(), "key").expect(409).get("code").asString());
        assertEquals("PAYMENT_SUCCEEDED", pay(owner, order, "again").expect(409).get("code").asString());
        var latest = send(owner, "GET", "/payments/" + payment, null, null).expect(200);
        assertEquals("SUCCEEDED", latest.get("status").asString());
        assertEquals("CONFIRMED", status(order));
        assertFalse(latest.get("bookingRef").asString().isBlank());
        assertSingleAttempt(order);
        assertEquals(1, count("SELECT count(*) FROM payment_events WHERE payment_id = ? AND disposition='APPLIED'", payment));
        assertEquals(1, count("""
                SELECT count(*) FROM payment_events WHERE payment_id = ? AND disposition='DUPLICATE_EFFECT'
                """, payment));
        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND attempts = 1", payment));
        assertEquals(1, count("SELECT count(*) FROM payments WHERE order_id = ? AND applied_at IS NOT NULL", order));
        assertEquals(2, count("""
                SELECT count(DISTINCT t.ticket_ref) FROM tickets t JOIN order_seats a ON a.id = t.order_seat_id
                JOIN orders o ON o.id = a.order_id JOIN payments p ON p.order_id = o.id
                WHERE o.id = ? AND a.released_at IS NULL AND t.status = 'VALID'
                  AND t.created_at = o.confirmed_at AND p.applied_at = o.confirmed_at AND p.settled_at = o.confirmed_at
                """, order));
        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND topic = 'BOOKING_CONFIRMED'", order));
        var original = send(owner, "GET", "/reservations/" + order, null, null).expect(200);
        assertEquals("CONFIRMED", original.get("status").asString());
        assertEquals(held.get("expiresAt"), original.get("expiresAt"));
        send(owner, "DELETE", "/reservations/" + order, null, null).expect(409);
        System.out.println("T06 same receipt, changed input refused, one applied capture and two distinct tickets");
    }

    @Test
    void browserMaySupplyOnlyTheOrderAndAValidKey() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        pay(owner, order, null).expect(400);
        pay(owner, order, "bad key").expect(400);
        pay(owner, order, "x".repeat(129)).expect(400);
        for (String field : List.of("amountPaise", "currency", "status", "scenario", "providerRef")) {
            send(owner, "POST", "/payments", Map.of("orderId", order, field, "SUCCEEDED"), "a").expect(400);
        }
        send(owner, "POST", "/payments", Map.of(), "a").expect(400);
        send(owner, "POST", "/payments", Map.of("orderId", "bad"), "a").expect(400);
        send(owner, "GET", "/payments/bad", null, null).expect(400);
        pay(new Session(owner.user(), owner.cookie(), null), order, "a").expect(403);
        assertEquals(0, count("SELECT count(*) FROM payments WHERE order_id = ?", order));
    }

    @Test
    void onlyTheSignedInCustomerWhoOwnsTheHoldCanPayOrRead() throws Exception {
        var owner = buyer();
        var other = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        pay(other, order, "a").expect(404);
        var payment = pay(owner, order, "a").expect(202).get("paymentId").asString();
        var path = "/payments/" + payment;
        send(other, "GET", path, null, null).expect(404);
        send(null, "GET", path, null, null).expect(401);
        try (var conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()); var revoke = conn.prepareStatement(
                        "UPDATE reservex.user_roles SET role = 'ORGANIZER' WHERE user_id = ?")) {
            assertEquals("reservex_race", conn.getCatalog());
            revoke.setObject(1, owner.user());
            assertEquals(1, revoke.executeUpdate());
        }
        send(owner, "GET", path, null, null).expect(403);
        pay(owner, order, "a").expect(403);
    }

    @Test
    void brokenSeatGroupAndCancelledShowCannotBeCharged() throws Exception {
        var owner = buyer();
        var seat = seat("A5");
        var order = timedHold(owner, 60000, seat, seat("A6"));
        db.update("UPDATE show_seats SET blocked = true WHERE id = ?", seat);
        assertEquals("HOLD_CHANGED", pay(owner, order, "a").expect(409).get("code").asString());
        db.update("UPDATE show_seats SET blocked = false, price_paise = price_paise + 1 WHERE id = ?", seat);
        assertEquals("HOLD_CHANGED", pay(owner, order, "b").expect(409).get("code").asString());
        db.update("UPDATE shows SET status = 'CANCELLED', cancelled_at = now() WHERE id = ?", show);
        assertEquals("SHOW_UNAVAILABLE", pay(owner, order, "c").expect(409).get("code").asString());
        assertEquals(0, count("SELECT count(*) FROM payments WHERE order_id = ?", order));
    }

    @Test
    void releasedAndExpiredOrdersCannotBeCharged() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        send(owner, "DELETE", "/reservations/" + order, null, null).expect(204);
        assertEquals("NOT_A_HOLD", pay(owner, order, "a").expect(409).get("code").asString());
        var expired = timedHold(owner, -1, seat("A6"));
        assertEquals("HOLD_EXPIRED", pay(owner, expired, "b").expect(410).get("code").asString());
        assertEquals(0, count("""
                SELECT count(*) FROM payments p JOIN orders o ON o.id = p.order_id WHERE o.show_id = ?
                """, show));
    }

    @Test
    void paymentSamplesDatabaseTimeAfterWaitingForInventory() throws Exception {
        var owner = buyer();
        var seat = seat("A5");
        var order = timedHold(owner, 450, seat);
        try (var gate = block(seat)) {
            var responses = race(List.of(() -> pay(owner, order, "a")), () -> {
                waitForLocks(gate, 1);
                await(() -> db.queryForObject("SELECT clock_timestamp() >= expires_at FROM orders WHERE id = ?",
                        Boolean.class, order));
                unlock(gate);
            });
            responses.getFirst().expect(410);
        }
        assertEquals(0, count("SELECT count(*) FROM payments WHERE order_id = ?", order));
    }

    @Test
    void twoKeysAndARetryContendForOneAttempt() throws Exception {
        var owner = buyer();
        var seat = seat("A5");
        var order = timedHold(owner, 60000, seat);
        Callable<Reply> first = () -> pay(owner, order, "a");
        try (var gate = block(seat)) {
            var results = race(List.of(first, first, () -> pay(owner, order, "b")), () -> {
                waitForLocks(gate, 3);
                unlock(gate);
            });
            assertEquals(results.getFirst().status(), results.get(1).status());
            if (results.getFirst().status() == 202) {
                assertEquals(results.getFirst().expect(202), results.get(1).expect(202));
                results.getLast().expect(409);
            } else {
                results.getFirst().expect(409);
                results.getLast().expect(202);
            }
        }
        assertSingleAttempt(order);
    }

    @Test
    void failedOutboxInsertAlsoRollsBackTheAttemptAndKey() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        try (var conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()); var sql = conn.createStatement()) {
            assertEquals("reservex_race", conn.getCatalog());
            sql.execute("REVOKE INSERT ON reservex.outbox_events FROM reservex_app");
            try {
                pay(owner, order, "a").expect(503);
            } finally {
                sql.execute("GRANT INSERT ON reservex.outbox_events TO reservex_app");
            }
        }
        assertEquals(0, count("SELECT count(*) FROM payments WHERE order_id = ?", order));
        assertEquals(0, count("SELECT count(*) FROM idempotency_keys WHERE user_id = ?", owner.user()));
        pay(owner, order, "a").expect(202);
        assertSingleAttempt(order);
    }

    @Test
    void unavailableProviderLeavesTheAcceptedAttemptReadyForDelivery() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        UUID id;
        try (var conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()); var sql = conn.createStatement()) {
            assertEquals("reservex_race", conn.getCatalog());
            sql.execute("REVOKE INSERT ON reservex.simulator_operations FROM reservex_app");
            try {
                id = UUID.fromString(pay(owner, order, "a").expect(202).get("paymentId").asString());
            } finally {
                sql.execute("GRANT INSERT ON reservex.simulator_operations TO reservex_app");
            }
        }
        assertEquals(id.toString(), pay(owner, order, "a").expect(202).get("paymentId").asString());
        pay(owner, order, "b").expect(409);
        assertEquals("PENDING", attempts.read(owner.user(), id).status());
        assertEquals(0, count("SELECT count(*) FROM simulator_operations WHERE operation_key = 'charge/' || ?", id));
        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND status = 'READY'", id));
        db.update("UPDATE outbox_events SET available_at = now() WHERE aggregate_id = ?", id);
        dispatch(Scenario.SUCCESS).send(id);
        assertEquals("SUCCEEDED", attempts.read(owner.user(), id).status());
        assertSingleAttempt(order);
    }

    @Test
    void timeoutLeavesAnIndependentCaptureAndAnUnknownPayment() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        var original = attempts.start(owner.user(), order, "a").receipt();
        UUID id = original.paymentId();
        assertEquals(original, attempts.read(owner.user(), id));
        assertEquals(1, count("""
                SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND topic = 'PAYMENT_REQUESTED'
                AND status = 'READY' AND attempts = 0
                """, id));
        assertEquals(0, count("SELECT count(*) FROM simulator_operations WHERE operation_key = 'charge/' || ?", id));
        dispatch(Scenario.TIMEOUT).send(id);
        dispatch(Scenario.SUCCESS).send(id);
        assertSingleAttempt(order);
        var entry = ledger.lookup("charge/" + id);
        assertEquals("SUCCEEDED", entry.outcome());
        assertEquals(Scenario.TIMEOUT, entry.scenario());
        assertEquals("PAYMENT_PENDING", pay(owner, order, "b").expect(409).get("code").asString());
        assertEquals(id.toString(), pay(owner, order, "a").expect(202).get("paymentId").asString());
        assertEquals(original, attempts.read(owner.user(), id));
        assertEquals(0, count("SELECT count(*) FROM payment_events WHERE payment_id = ?", id));
    }

    @Test
    void onlyAConfirmedFailureAllowsAFreshKeyBeforeExpiry() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        var first = attempts.start(owner.user(), order, "a").receipt();
        assertEquals("PAYMENT_PENDING", pay(owner, order, "b").expect(409).get("code").asString());
        dispatch(Scenario.FAILURE).send(first.paymentId());
        assertEquals("FAILED", attempts.read(owner.user(), first.paymentId()).status());
        assertEquals(first.paymentId().toString(), pay(owner, order, "a").expect(202).get("paymentId").asString());
        assertEquals("PAYMENT_PENDING", pay(owner, order, "b").expect(409).get("code").asString());
        var retry = UUID.fromString(pay(owner, order, "c").expect(202).get("paymentId").asString());
        assertNotEquals(first.paymentId(), retry);
        assertEquals("SUCCEEDED", attempts.read(owner.user(), retry).status());
        assertEquals(2, count("SELECT count(*) FROM payments WHERE order_id = ?", order));
    }

    @Test
    void providerKeySurvivesConcurrentCallsAndRejectsDifferentAmounts() throws Exception {
        var key = "charge/" + UUID.randomUUID();
        var ref = "sim-" + UUID.randomUUID();
        var time = new Timestamp(System.currentTimeMillis());
        var charge = new SimulatorLedger.Command(key, "CHARGE", ref, 500, "INR", time);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> ledger.submit(charge, Scenario.SUCCESS));
            var b = pool.submit(() -> ledger.submit(charge, Scenario.FAILURE));
            assertEquals(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS));
        }
        var changed = new SimulatorLedger.Command(key, "CHARGE", ref, 501, "INR", time);
        assertThrows(IllegalArgumentException.class, () -> ledger.submit(changed, Scenario.SUCCESS));
        var differentKey = new SimulatorLedger.Command("charge/" + UUID.randomUUID(), "CHARGE", ref, 500, "INR", time);
        assertThrows(IllegalArgumentException.class, () -> ledger.submit(differentKey, Scenario.SUCCESS));
        assertTrue(ledger.find(differentKey.key()).isEmpty());
        assertEquals(500, ledger.lookup(key).amount());
    }

    @Test
    void callbackFailureCannotUndoProviderSuccessOrCreateAnotherCapture() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        var id = attempts.start(owner.user(), order, "a").receipt().paymentId();
        var sender = dispatch(Scenario.SUCCESS);
        try (var conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()); var sql = conn.createStatement()) {
            assertEquals("reservex_race", conn.getCatalog());
            sql.execute("REVOKE INSERT ON reservex.payment_events FROM reservex_app");
            try {
                sender.send(id);
            } finally {
                sql.execute("GRANT INSERT ON reservex.payment_events TO reservex_app");
            }
        }
        var entry = ledger.lookup("charge/" + id);
        assertEquals("SUCCEEDED", entry.outcome());
        assertEquals("PENDING", attempts.read(owner.user(), id).status());
        assertEquals(0, count("SELECT count(*) FROM payment_events WHERE payment_id = ?", id));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> sender.deliver(entry));
            var b = pool.submit(() -> sender.deliver(entry));
            a.get(5, TimeUnit.SECONDS);
            b.get(5, TimeUnit.SECONDS);
        }
        assertEquals("SUCCEEDED", attempts.read(owner.user(), id).status());
        assertEquals(1, count("SELECT count(*) FROM payment_events WHERE payment_id = ?", id));
        assertSingleAttempt(order);
    }

    @Test
    void mismatchesAndContradictionsNeverOverwriteProviderTruth() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        var id = attempts.start(owner.user(), order, "a").receipt().paymentId();
        dispatch(Scenario.TIMEOUT).send(id);
        var entry = ledger.lookup("charge/" + id);
        var ref = entry.reference();
        callbacks.receive(new PaymentCallbacks.Message(ref + "/1", ref, 1, "INR", "SUCCEEDED"));
        callbacks.receive(new PaymentCallbacks.Message(ref + "/2", ref, entry.amount(), "USD", "SUCCEEDED"));
        callbacks.receive(new PaymentCallbacks.Message(ref + "/3", ref, entry.amount(), "INR", "FAILED"));
        assertEquals("PENDING", attempts.read(owner.user(), id).status());
        dispatch(Scenario.SUCCESS).deliver(entry);
        callbacks.receive(new PaymentCallbacks.Message(ref + "/4", ref, entry.amount(), "INR", "FAILED"));
        assertEquals("SUCCEEDED", attempts.read(owner.user(), id).status());
        assertEquals(4, count("SELECT count(*) FROM payment_events WHERE payment_id = ? AND disposition = 'REVIEW'", id));
        assertEquals(1, count("SELECT count(*) FROM payment_events WHERE payment_id = ? AND disposition = 'APPLIED'", id));
    }

    @Test
    void delayedNotificationAdvancesOnlyAfterTheProviderDeadline() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        var id = attempts.start(owner.user(), order, "a").receipt().paymentId();
        dispatch(Scenario.DELAYED_SUCCESS).send(id);
        assertEquals("PENDING", ledger.lookup("charge/" + id).outcome());
        assertEquals("PENDING", attempts.read(owner.user(), id).status());
        await(() -> "SUCCEEDED".equals(attempts.read(owner.user(), id).status()));
        assertEquals("SUCCEEDED", ledger.lookup("charge/" + id).outcome());
        assertSingleAttempt(order);
    }

    @Test
    void lateSuccessAfterReallocationDoesNotChangeTheNewOwner() throws Exception {
        var first = buyer();
        var next = buyer();
        var seat = seat("A5");
        var order = timedHold(first, 1300, seat);
        var id = attempts.start(first.user(), order, "a").receipt().paymentId();
        dispatch(Scenario.LATE_SUCCESS).send(id);
        await(() -> db.queryForObject("SELECT clock_timestamp() >= expires_at FROM orders WHERE id = ?",
                Boolean.class, order));
        var newOrder = UUID.fromString(hold(next, "a", seat).expect(201).get("orderId").asString());
        assertEquals("EXPIRED", status(order));
        assertEquals("PENDING", attempts.read(first.user(), id).status());
        await(() -> "SUCCEEDED".equals(attempts.read(first.user(), id).status()));
        assertEquals("HELD", status(newOrder));
        assertEquals(1, live(seat));
        assertEquals(1, count("SELECT count(*) FROM order_seats WHERE order_id = ? AND released_at IS NULL", newOrder));
        assertEquals(0, count("""
                SELECT count(*) FROM tickets t JOIN order_seats a ON a.id = t.order_seat_id WHERE a.order_id = ?
                """, order));
        assertEquals("SUCCEEDED", send(first, "GET", "/payments/" + id, null, null).expect(200).get("status").asString());
        assertEquals(1, count("SELECT count(*) FROM refunds WHERE payment_id = ? AND reason = 'LATE_CAPTURE'", id));
    }

    @Test
    void nonLocalProfilesIgnoreFailureSwitches() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        var id = attempts.start(owner.user(), order, "a").receipt().paymentId();
        var env = new MockEnvironment().withProperty("reservex.simulator.scenario", "FAILURE");
        new PaymentDispatch(db, ledger, callbacks, queue, env).send(id);
        assertEquals("SUCCEEDED", attempts.read(owner.user(), id).status());
    }

    private void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(9);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
        }
        fail("Expected the database state to change");
    }
}
