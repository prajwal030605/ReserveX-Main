package com.reservex.reservation;

import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = "reservex.expiry.enabled=false")
@Timeout(30)
class HoldExpiryIT extends HoldHttpFixture {
    @Autowired ApplicationContext context;
    @Autowired Reservations reservations;

    private boolean elapsed(UUID order) {
        return db.queryForObject("SELECT clock_timestamp() >= expires_at FROM orders WHERE id = ?",
                Boolean.class, order);
    }

    private void waitForDeadline(UUID order) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        try {
            while (!elapsed(order) && System.nanoTime() < deadline) Thread.sleep(10);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
        assertTrue(elapsed(order));
    }

    @Test
    void t04BuyerReclaimsTheWholeElapsedGroupWithTheWorkerOff() throws Exception {
        assertTrue(context.getBeansOfType(HoldExpiryWorker.class).isEmpty());
        var former = buyer();
        var next = buyer();
        var a5 = seat("A5");
        var a6 = seat("A6");
        var id = timedHold(former, 3000, a5, a6);
        String link = "/reservations/" + id;
        var original = send(former, "GET", link, null, null).expect(200).get("expiresAt");
        assertEquals(original, send(former, "GET", link, null, null).expect(200).get("expiresAt"));
        var reconnect = login(former.user(), former.user() + "@example.test");
        assertEquals(original, send(reconnect, "GET", "/me/holds", null, null).expect(200).at("/items/0/expiresAt"));
        assertFalse(reservations.expire(id));
        waitForDeadline(id);
        assertEquals("HELD", status(id));
        assertEquals(1, live(a6));
        send(reconnect, "GET", link, null, null).expect(410);
        var receipt = hold(next, "claim", a6, seat("A7")).expect(201);
        assertEquals("EXPIRED", status(id));
        assertEquals(2, db.queryForObject("""
                SELECT count(*) FROM order_seats a JOIN orders o ON o.id = a.order_id
                WHERE a.order_id = ? AND a.released_at = o.closed_at AND o.closed_at >= o.expires_at
                """, Integer.class, id));
        assertEquals(0, live(a5));
        assertEquals(1, live(a6));
        send(former, "GET", "/reservations/" + id, null, null).expect(410);
        send(former, "DELETE", "/reservations/" + id, null, null).expect(410);
        assertEquals(receipt, hold(next, "claim", a6, seat("A7")).expect(201));
        assertEquals(1, live(a6));
        assertFalse(reservations.expire(id));
        assertEquals(1, expiredEvents(id));
        // Even a backdated confirmation with otherwise valid fields must fail on the terminal order.
        assertThrows(DataIntegrityViolationException.class, () -> db.update("""
                UPDATE orders SET status = 'CONFIRMED', confirmed_at = created_at, booking_ref = ?,
                    closed_at = NULL, close_reason = NULL WHERE id = ?
                """, UUID.randomUUID().toString(), id));
        assertEquals("EXPIRED", status(id));
        System.out.println("T04 worker off, deadline preserved, A5 freed, A6/A7 held, old confirmation rejected");
    }

    @Test
    void ownStaleHoldAndMultipleForeignGroupsCanBeClearedForOneRequest() throws Exception {
        var buyer = buyer();
        var own = timedHold(buyer, -10, seat("A1"));
        var left = timedHold(buyer(), -10, seat("A2"), seat("A3"));
        var right = timedHold(buyer(), -10, seat("A4"), seat("A5"));
        var receipt = hold(buyer, "new-group", seat("A3"), seat("A4"), seat("A5")).expect(201);
        assertEquals(3, receipt.get("showSeatIds").size());
        for (var old : List.of(own, left, right)) {
            assertEquals("EXPIRED", status(old));
            assertEquals(1, expiredEvents(old));
        }
        assertEquals(0, live(seat("A1")));
        assertEquals(0, live(seat("A2")));
        assertEquals(1, db.queryForObject("SELECT count(*) FROM idempotency_keys WHERE user_id = ?",
                Integer.class, buyer.user()));
    }

    @Test
    void aLiveConflictSurvivesCleanupButNoPartialOrderIsCreated() throws Exception {
        var a5 = seat("A5");
        var a6 = seat("A6");
        var old = timedHold(buyer(), -10, a5);
        var active = timedHold(buyer(), 120000, a6);
        var next = buyer();
        var rejected = hold(next, "mixed", a5, a6).expect(409);
        assertEquals(json.valueToTree(List.of(a6)), rejected.get("conflictingSeatIds"));
        assertEquals("EXPIRED", status(old));
        assertEquals(0, live(a5));
        assertEquals("HELD", status(active));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM orders WHERE customer_id = ?", Integer.class,
                next.user()));
    }

    @Test
    void concurrentBuyersCanExpireTheSameOrderOnlyOnce() throws Exception {
        var a5 = seat("A5");
        var a6 = seat("A6");
        var old = timedHold(buyer(), -1, a5, a6);
        var left = buyer();
        var right = buyer();
        var a7 = seat("A7");
        try (var gate = block(a6)) {
            var replies = race(List.of(() -> hold(left, "left", a5, a6),
                    () -> hold(right, "right", a7, a6)), () -> {
                waitForLocks(gate, 2);
                unlock(gate);
            });
            assertEquals(1, replies.stream().filter(r -> r.status() == 201).count());
            assertEquals(1, replies.stream().filter(r -> r.status() == 409).count());
        }
        assertEquals(1, expiredEvents(old));
        assertEquals(1, live(a6));
        assertEquals(1, db.queryForObject("SELECT count(*) FROM orders WHERE show_id = ? AND status = 'HELD'",
                Integer.class, show));
        assertEquals(2, db.queryForObject("SELECT count(*) FROM order_seats WHERE show_id = ? AND released_at IS NULL",
                Integer.class, show));
    }

    @Test
    void manualReleaseCrossingTheDeadlineCommitsExpiryBeforeReturningGone() throws Exception {
        var buyer = buyer();
        var a5 = seat("A5");
        var old = timedHold(buyer, 450, a5);
        try (var gate = block(a5)) {
            race(List.of(() -> send(buyer, "DELETE", "/reservations/" + old, null, null)), () -> {
                waitForLocks(gate, 1);
                assertFalse(elapsed(old));
                waitForDeadline(old);
                unlock(gate);
            }).getFirst().expect(410);
        }
        assertEquals("EXPIRED", status(old));
        assertEquals(1, expiredEvents(old));
        assertEquals(0, live(a5));
    }

    @Test
    void failedExpiryEventKeepsThePreviousGroupAndDoesNotConsumeTheNewKey() throws Exception {
        var next = buyer();
        var a5 = seat("A5");
        var a6 = seat("A6");
        var old = timedHold(buyer(), -1, a5, a6);
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()); var command = connection.createStatement()) {
            assertEquals("reservex_race", connection.getCatalog());
            command.execute("REVOKE INSERT ON reservex.outbox_events FROM reservex_app");
            try {
                hold(next, "recover", a5).expect(503);
            } finally {
                command.execute("GRANT INSERT ON reservex.outbox_events TO reservex_app");
            }
        }
        assertEquals("HELD", status(old));
        assertEquals(1, live(a5));
        assertEquals(1, live(a6));
        assertEquals(0, expiredEvents(old));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM idempotency_keys WHERE user_id = ?",
                Integer.class, next.user()));
        hold(next, "recover", a5).expect(201);
        assertEquals("EXPIRED", status(old));
        assertEquals(1, expiredEvents(old));
        assertEquals(0, live(a6));
    }
}
