package com.reservex.reservation;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(120)
class ReservationIT extends HoldHttpFixture {
    @Test
    void holdTwoSeatsFromTheServerPrice() throws Exception {
        var buyer = buyer();
        var result = hold(buyer, "first", seat("A5"), seat("A6")).expect(201);
        assertEquals(999800, result.get("totalPaise").asLong());
        assertEquals("HELD", result.get("status").asString());
        assertEquals(Duration.ofMinutes(5), Duration.between(Instant.parse(result.get("serverNow").asString()),
                Instant.parse(result.get("expiresAt").asString())));
    }

    private static final String DUPLICATES = """
            SELECT show_seat_id FROM order_seats WHERE released_at IS NULL
            GROUP BY show_seat_id HAVING count(*) > 1
            """;

    private int orders() {
        return db.queryForObject("SELECT count(*) FROM orders WHERE show_id = ?", Integer.class, show);
    }

    private void oneWinner(Session winner, UUID... requested) {
        assertEquals(1, orders());
        var allocated = db.queryForList("""
                SELECT a.show_seat_id FROM orders o JOIN order_seats a ON a.order_id = o.id
                WHERE o.show_id = ? AND o.customer_id = ? AND o.status = 'HELD' AND a.released_at IS NULL
                """, UUID.class, show, winner.user());
        assertEquals(Set.of(requested), new HashSet<>(allocated));
        assertEquals(requested.length, allocated.size());
        assertTrue(db.queryForList(DUPLICATES).isEmpty());
        assertEquals(1, db.queryForObject("""
                SELECT count(*) FROM orders o JOIN outbox_events e ON e.aggregate_id = o.id
                WHERE o.show_id = ? AND e.topic = 'HOLD_CREATED' AND e.status = 'READY'
                  AND o.total_paise = (SELECT sum(price_paise) FROM order_seats WHERE order_id = o.id)
                """, Integer.class, show));
    }

    private static List<Reply> race(List<Callable<Reply>> actions, Runnable afterStart) throws Exception {
        var start = new CyclicBarrier(actions.size() + 1);
        try (var clients = Executors.newVirtualThreadPerTaskExecutor()) {
            var responses = new ArrayList<Future<Reply>>();
            for (var action : actions) {
                responses.add(clients.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return action.call();
                }));
            }
            start.await(10, TimeUnit.SECONDS);
            afterStart.run();
            var results = new ArrayList<Reply>();
            for (var response : responses) results.add(response.get(20, TimeUnit.SECONDS));
            return results;
        }
    }

    private Connection block(UUID offer) throws Exception {
        var gate = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        gate.setAutoCommit(false);
        try (var lock = gate.prepareStatement("SELECT id FROM reservex.show_seats WHERE id = ? FOR UPDATE")) {
            lock.setObject(1, offer);
            assertTrue(lock.executeQuery().next());
        }
        return gate;
    }

    private void unlock(Connection gate) {
        try {
            gate.commit();
        } catch (SQLException ex) {
            throw new AssertionError(ex);
        }
    }

    private void waitForLocks(Connection gate, int expected) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        try (var query = gate.createStatement()) {
            do {
                // Isolated server. Count different waiting sessions, independent of the HTTP start barrier.
                try (var result = query.executeQuery("SELECT count(DISTINCT pid) FROM pg_locks WHERE NOT granted")) {
                    result.next();
                    if (result.getInt(1) >= expected) return;
                }
                Thread.sleep(5);
            } while (System.nanoTime() < deadline);
            fail("Did not observe " + expected + " independent PostgreSQL lock waits");
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    @Test
    void t01OverlappingReversedGroupsHaveOneCompleteWinner() throws Exception {
        var first = buyer();
        var second = buyer();
        var a5 = seat("A5");
        var a6 = seat("A6");
        var a7 = seat("A7");
        try (var gate = block(a6)) {
            var results = race(List.of(() -> hold(first, "left", a5, a6),
                    () -> hold(second, "right", a7, a6)), () -> {
                waitForLocks(gate, 2);
                unlock(gate);
            });
            int winner = results.getFirst().status() == 201 ? 0 : 1;
            results.get(winner).expect(201);
            var conflict = results.get(1 - winner).expect(409);
            assertEquals("SEAT_CONFLICT", conflict.get("code").asString());
            assertEquals(json.valueToTree(List.of(a6)), conflict.get("conflictingSeatIds"));
            oneWinner(winner == 0 ? first : second, winner == 0 ? a5 : a7, a6);
            System.out.println("T01 two blocked writers, 1 complete pair, 1 conflict on A6, 0 duplicate owners");
        }
    }

    @Test
    @Timeout(240)
    void t02DistinctAuthenticatedCustomersContendForOneSeat() throws Exception {
        int count = Integer.getInteger("reservex.test.buyers", 100);
        assertTrue(Set.of(100, 500, 1000).contains(count));
        var buyers = new ArrayList<Session>();
        var actions = new ArrayList<Callable<Reply>>();
        UUID a5 = seat("A5");
        // Complete real logins and issue a fresh CSRF token per session before starting the race.
        for (int i = 0; i < count; i++) {
            var session = buyer();
            buyers.add(session);
            actions.add(() -> hold(session, "per-account", a5));
        }
        assertEquals(count, buyers.stream().map(Session::user).distinct().count());
        assertEquals(count, buyers.stream().map(Session::cookie).distinct().count());
        var results = race(actions, () -> {});
        int won = 0, conflict = 0, busy = 0, unexpected = 0;
        Session winner = null;
        for (int i = 0; i < results.size(); i++) {
            var result = results.get(i);
            if (result.status() == 201) {
                won++;
                winner = buyers.get(i);
            } else if (result.status() == 409 && result.body().path("code").asString("").equals("SEAT_CONFLICT")) {
                conflict++;
            } else if (result.status() == 503 && result.body().path("code").asString("").equals("RESERVATION_BUSY")) {
                busy++;
            } else {
                unexpected++;
            }
        }
        System.out.printf("T02 users=%d won=%d conflicts=%d busy=%d unexpected=%d duplicateOwners=%d%n",
                count, won, conflict, busy, unexpected, db.queryForList(DUPLICATES).size());
        assertEquals(1, won);
        assertEquals(0, unexpected);
        assertEquals(count - 1, conflict + busy);
        oneWinner(winner, a5);
    }

    @Test
    void t03InvalidGroupsCannotMutateInventoryAndAnotherNightIsIndependent() throws Exception {
        var user = buyer();
        var a5 = seat("A5");
        var next = offer(otherShow, "A5");
        String inventory = "SELECT * FROM show_seats WHERE show_id IN (?, ?) ORDER BY id";
        var before = db.queryForList(inventory, show, otherShow);
        hold(user, "zero").expect(422);
        hold(user, "duplicate", a5, a5).expect(422);
        hold(user, "seven", a5, seat("A1"), seat("A2"), seat("A3"), seat("A4"), seat("A6"), seat("A7")).expect(422);
        hold(user, "mixed", a5, next).expect(422);
        hold(user, "blocked", a5, seat("F10")).expect(422);
        send(user, "POST", "/reservations", Map.of("showId", show, "showSeatIds", List.of(a5), "pricePaise", 1),
                "price").expect(400);
        assertEquals(0, orders());
        assertEquals(0, db.queryForObject("SELECT count(*) FROM order_seats WHERE show_id = ?", Integer.class, show));
        assertEquals(before, db.queryForList(inventory, show, otherShow));
        hold(user, "one", a5).expect(201);
        send(user, "POST", "/reservations", Map.of("showId", otherShow, "showSeatIds", List.of(next)),
                "two").expect(201);
        assertTrue(db.queryForList(DUPLICATES).isEmpty());
        System.out.println("T03 rejected 6 invalid groups, 0 inventory changes, A5 held independently on 2 nights");
    }

    @Test
    void repeatedRequestNeverChangesThePriceDeadlineOrOwnership() throws Exception {
        var user = buyer();
        var a5 = seat("A5");
        var a6 = seat("A6");
        var results = race(List.of(() -> hold(user, "same", a5, a6), () -> hold(user, "same", a6, a5)), () -> {});
        var original = results.getFirst().expect(201);
        assertEquals(original, results.getLast().expect(201));
        oneWinner(user, a5, a6);
        assertEquals("KEY_REUSED", hold(user, "same", a5).expect(409).get("code").asString());
        assertEquals("HOLD_EXISTS", hold(user, "other", seat("A7")).expect(409).get("code").asString());
        var link = "/reservations/" + original.get("orderId").asString();
        assertEquals(original.get("expiresAt"), send(user, "GET", link, null, null).expect(200).get("expiresAt"));
        var active = send(user, "GET", "/me/holds", null, null).expect(200);
        assertEquals(1, active.get("items").size());
        assertEquals(original.get("orderId"), active.at("/items/0/orderId"));

        send(user, "DELETE", link, null, null).expect(204);
        assertEquals(original, hold(user, "same", a6, a5).expect(201));
        assertEquals("RELEASED", send(user, "GET", link, null, null).expect(200).get("status").asString());
        assertEquals(0, send(user, "GET", "/me/holds", null, null).expect(200).get("items").size());
        assertEquals(1, orders());
    }

    @Test
    void sixSeatHoldIsPrivateAndConcurrentReleaseOnlyFreesItsOwnRowsOnce() throws Exception {
        var owner = buyer();
        var stranger = buyer();
        var group = List.of("A1", "A2", "A3", "A4", "C1", "E1").stream().map(this::seat).toArray(UUID[]::new);
        var held = hold(owner, "six", group).expect(201);
        var id = UUID.fromString(held.get("orderId").asString());
        var link = "/reservations/" + id;
        assertEquals(4 * 499900 + 249900 + 99900, held.get("totalPaise").asLong());
        oneWinner(owner, group);
        send(stranger, "GET", link, null, null).expect(404);
        send(stranger, "DELETE", link, null, null).expect(404);
        send(stranger, "GET", "/reservations/" + UUID.randomUUID(), null, null).expect(404);
        var failed = hold(stranger, "loser", group[0], seat("E2")).expect(409);
        assertEquals(json.valueToTree(List.of(group[0])), failed.get("conflictingSeatIds"));

        Callable<Reply> release = () -> send(owner, "DELETE", link, null, null);
        for (var reply : race(List.of(release, release), () -> {})) reply.expect(204);
        assertEquals(6, db.queryForObject("""
                SELECT count(*) FROM order_seats a JOIN orders o ON a.order_id = o.id
                WHERE o.id = ? AND o.status = 'RELEASED' AND o.closed_at = a.released_at
                """, Integer.class, id));
        assertEquals(1, db.queryForObject("""
                SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND topic = 'HOLD_RELEASED'
                """, Integer.class, id));
        hold(stranger, "loser", group[0], seat("E2")).expect(409);
        var newHold = hold(stranger, "retry", group).expect(201);
        send(owner, "DELETE", link, null, null).expect(204);
        assertEquals(6, db.queryForObject("""
                SELECT count(*) FROM order_seats WHERE order_id = ? AND released_at IS NULL
                """, Integer.class, UUID.fromString(newHold.get("orderId").asString())));
        assertTrue(db.queryForList(DUPLICATES).isEmpty());
    }

    @Test
    void oneBuyerRacingForDisjointGroupsStillGetsJustOneOrder() throws Exception {
        var user = buyer();
        var results = race(List.of(() -> hold(user, "a", seat("A1")), () -> hold(user, "b", seat("A2"))), () -> {});
        assertEquals(1, results.stream().filter(r -> r.status() == 201).count());
        var rejected = results.stream().filter(r -> r.status() == 409).findFirst().orElseThrow();
        assertEquals("HOLD_EXISTS", rejected.body().get("code").asString());
        assertEquals(1, orders());
    }

    @Test
    void holdRequiresACustomerSessionCsrfAndAKey() throws Exception {
        var user = buyer();
        var a5 = seat("A5");
        send(null, "GET", "/me/holds", null, null).expect(401);
        hold(new Session(user.user(), user.cookie(), null), "missing-token", a5).expect(403);
        hold(user, null, a5).expect(400);
        hold(user, "x".repeat(129), a5).expect(400);
        var admin = "admin@demo.reservex.test";
        var adminId = db.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, admin);
        hold(login(adminId, admin), "admin", a5).expect(403);
        db.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", user.user());
        hold(user, "inactive", a5).expect(403);
        assertEquals(0, orders());
    }

    @Test
    void reservationsHaveTheirOwnPerCustomerLimit() throws Exception {
        var user = buyer();
        var a5 = seat("A5");
        for (int i = 0; i < 30; i++) hold(user, "test", a5).expect(201);
        hold(user, "test", a5).expect(429);
        hold(buyer(), "other", a5).expect(409);
        assertEquals(1, orders());
    }

    private JsonNode seatView(UUID id) throws Exception {
        var result = send(null, "GET", "/shows/" + show + "/seats", null, null).expect(200);
        assertEquals(60, result.get("seats").size());
        for (var seat : result.get("seats")) {
            assertFalse(seat.has("customerId") || seat.has("orderId") || seat.has("expiresAt"));
            if (id.toString().equals(seat.get("id").asString())) return seat;
        }
        throw new AssertionError("Missing seat");
    }

    private int publicRemaining() throws Exception {
        var event = db.queryForObject("SELECT event_id FROM shows WHERE id = ?", UUID.class, show);
        var result = send(null, "GET", "/events/" + event, null, null).expect(200);
        for (var performance : result.get("shows")) {
            if (show.toString().equals(performance.get("id").asString())) return performance.get("remaining").asInt();
        }
        throw new AssertionError("Missing show");
    }

    @Test
    void publicAvailabilityReflectsHoldsReleaseAndConfirmedOwnership() throws Exception {
        var user = buyer();
        var a5 = seat("A5");
        assertEquals("BLOCKED", seatView(seat("F10")).get("state").asString());
        assertEquals("AVAILABLE", seatView(a5).get("state").asString());
        assertEquals(59, publicRemaining());
        var held = hold(user, "a", a5, seat("A6")).expect(201);
        assertEquals("HELD", seatView(a5).get("state").asString());
        assertEquals(57, publicRemaining());
        send(user, "DELETE", "/reservations/" + held.get("orderId").asString(), null, null).expect(204);
        assertEquals(59, publicRemaining());
        var order = UUID.fromString(hold(user, "b", a5).expect(201).get("orderId").asString());
        // Model a later confirmed order with SQL. No payment code is involved.
        db.update("""
                UPDATE orders SET status = 'CONFIRMED', confirmed_at = clock_timestamp(), booking_ref = ?
                WHERE id = ?
                """, UUID.randomUUID().toString(), order);
        send(user, "DELETE", "/reservations/" + order, null, null).expect(409);
        hold(buyer(), "different", a5).expect(409);
        assertEquals("BOOKED", seatView(a5).get("state").asString());
        assertEquals(58, publicRemaining());
    }

    @Test
    void privateAndClosedShowsCannotAcceptHolds() throws Exception {
        var user = buyer();
        db.update("UPDATE shows SET status = 'DRAFT' WHERE id = ?", show);
        send(null, "GET", "/shows/" + show + "/seats", null, null).expect(404);
        hold(user, "draft", seat("A5")).expect(404);
        db.update("""
                UPDATE shows SET status = 'PUBLISHED', sales_open_at = now() + interval '1 day' WHERE id = ?
                """, show);
        hold(user, "upcoming", seat("A5")).expect(409);
        db.update("""
                UPDATE shows SET sales_open_at = now() - interval '1 day', sales_close_at = now() WHERE id = ?
                """, show);
        hold(user, "closed", seat("A5")).expect(409);
        assertEquals(0, orders());
    }

    @Test
    void deadlineBeginsAfterWaitingOnTheLastLock() throws Exception {
        var user = buyer();
        var a5 = seat("A5");
        try (var gate = block(a5)) {
            var beforeUnlock = new AtomicReference<Instant>();
            var result = race(List.of(() -> hold(user, "clock", a5)), () -> {
                waitForLocks(gate, 1);
                beforeUnlock.set(db.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant());
                unlock(gate);
            }).getFirst().expect(201);
            assertFalse(Instant.parse(result.get("serverNow").asString()).isBefore(beforeUnlock.get()));
        }
    }

    @Test
    void exhaustedLockBudgetLeavesNoOrderAndSameKeyCanRetry() throws Exception {
        var user = buyer();
        var a5 = seat("A5");
        try (var gate = block(a5)) {
            var problem = race(List.of(() -> hold(user, "busy", a5)),
                    () -> observeRetries(gate)).getFirst().expect(503);
            assertEquals("RESERVATION_BUSY", problem.get("code").asString());
            assertEquals(0, orders());
            gate.rollback();
        }
        hold(user, "busy", a5).expect(201);
        oneWinner(user, a5);
    }

    private void observeRetries(Connection gate) {
        var waiting = new HashSet<String>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        try (var query = gate.createStatement()) {
            while (System.nanoTime() < deadline && waiting.size() < 3) {
                try (var rows = query.executeQuery("SELECT virtualtransaction FROM pg_locks WHERE NOT granted")) {
                    while (rows.next()) waiting.add(rows.getString(1));
                }
                Thread.sleep(10);
            }
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
        assertEquals(3, waiting.size(), "Expected an initial transaction and two retries");
    }

    @Test
    void failedOutboxInsertRollsBackEverySeatAndTheKey() throws Exception {
        var user = buyer();
        var a5 = seat("A5");
        var a6 = seat("A6");
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()); var command = connection.createStatement()) {
            assertEquals("reservex_race", connection.getCatalog());
            command.execute("REVOKE INSERT ON reservex.outbox_events FROM reservex_app");
            try {
                hold(user, "recover", a5, a6).expect(503);
            } finally {
                command.execute("GRANT INSERT ON reservex.outbox_events TO reservex_app");
            }
        }
        assertEquals(0, orders());
        assertEquals(0, db.queryForObject("SELECT count(*) FROM idempotency_keys WHERE user_id = ?",
                Integer.class, user.user()));
        hold(user, "recover", a5, a6).expect(201);
        oneWinner(user, a5, a6);
    }

    @Test
    void elapsedHoldIsGoneForTheOwnerWithoutMovingItsStoredDeadline() throws Exception {
        var user = buyer();
        var a5 = seat("A5");
        var id = db.queryForObject("""
                INSERT INTO orders (customer_id, show_id, total_paise, created_at, expires_at)
                VALUES (?, ?, 499900, now() - interval '6 minutes', now() - interval '1 minute') RETURNING id
                """, UUID.class, user.user(), show);
        db.update("""
                INSERT INTO order_seats (order_id, show_id, show_seat_id, price_paise, seat_label, section_name)
                VALUES (?, ?, ?, 499900, 'A5', 'Platinum')
                """, id, show, a5);
        var link = "/reservations/" + id;
        send(user, "GET", link, null, null).expect(410);
        send(user, "DELETE", link, null, null).expect(410);
        assertEquals(0, send(user, "GET", "/me/holds", null, null).expect(200).get("items").size());
        assertEquals("AVAILABLE", seatView(a5).get("state").asString());
        assertEquals(1, db.queryForObject("""
                SELECT count(*) FROM orders WHERE id = ? AND expires_at < clock_timestamp()
                    AND expires_at - created_at = interval '5 minutes'
                """, Integer.class, id));
    }
}
