package com.reservex.reservation;

import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = {"reservex.expiry.enabled=false", "reservex.delivery.enabled=false"})
class CancellationIT extends HoldHttpFixture {
    private UUID purchase(Session owner) throws Exception {
        var order = timedHold(owner, 60000, seat("A5"), seat("A6"));
        send(owner, "POST", "/payments", Map.of("orderId", order), "pay").expect(202);
        assertEquals("CONFIRMED", status(order));
        return order;
    }

    private Reply cancel(Session owner, UUID order, String key) throws Exception {
        return send(owner, "POST", "/bookings/" + order + "/cancel", Map.of("confirm", true), key);
    }

    private JsonNode detail(Session owner, UUID order) throws Exception {
        return send(owner, "GET", "/bookings/" + order, null, null).expect(200);
    }

    private int count(String sql, Object... args) {
        return db.queryForObject(sql, Integer.class, args);
    }

    private void assertStillBooked(UUID order) {
        assertEquals("CONFIRMED", status(order));
        assertEquals(2, count("SELECT count(*) FROM order_seats WHERE order_id=? AND released_at IS NULL", order));
        assertEquals(0, count("""
                SELECT count(*) FROM refunds r JOIN payments p ON p.id=r.payment_id WHERE p.order_id=?
                """, order));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE entity_id=? AND action='CANCEL_BOOKING'", order));
    }

    @Test
    void t09ConcurrentRetriesVoidBothSeatsAndQueueOneFullRefund() throws Exception {
        var owner = buyer();
        var order = purchase(owner);
        var before = detail(owner, order);
        assertTrue(before.get("canCancel").asBoolean());
        assertEquals("VALID", before.get("ticketStatus").asString());
        Callable<Reply> command = () -> cancel(owner, order, "cancel");
        JsonNode result;
        try (var gate = block(seat("A6"))) {
            var pair = race(List.of(command, command), () -> {
                waitForLocks(gate, 2);
                unlock(gate);
            });
            result = pair.getFirst().expect(200);
            assertEquals(result, pair.getLast().expect(200));
        }
        assertEquals(order.toString(), result.get("orderId").asString());
        assertEquals("CANCELLED", result.get("status").asString());
        assertEquals(999800, result.get("amountPaise").asLong());
        assertEquals("INR", result.get("currency").asString());
        assertEquals("QUEUED", result.get("refundStatus").asString());
        var refund = UUID.fromString(result.get("refundId").asString());
        assertEquals(2, count("""
                SELECT count(*) FROM orders o JOIN order_seats a ON a.order_id=o.id
                JOIN tickets t ON t.order_seat_id=a.id
                WHERE o.id=? AND o.status='CANCELLED' AND t.status='VOID'
                  AND t.voided_at=o.closed_at AND a.released_at=o.closed_at
                """, order));
        assertEquals(1, count("""
                SELECT count(*) FROM payments p JOIN refunds r ON r.payment_id=p.id
                JOIN outbox_events e ON e.aggregate_id=r.id AND e.topic='REFUND_REQUESTED'
                WHERE p.order_id=? AND p.status='SUCCEEDED' AND p.applied_at IS NOT NULL
                  AND r.id=? AND r.reason='CANCELLED' AND r.amount_paise=999800 AND r.currency='INR'
                  AND r.status='QUEUED' AND e.status='READY'
                """, order, refund));
        assertEquals(1, count("""
                SELECT count(*) FROM audit_log WHERE actor_id=? AND entity_id=? AND action='CANCEL_BOOKING'
                """, owner.user(), order));
        var after = detail(owner, order);
        assertFalse(after.get("canCancel").asBoolean());
        assertEquals(before.get("bookingRef"), after.get("bookingRef"));
        assertEquals("SUCCEEDED", after.get("paymentStatus").asString());
        assertEquals(result.get("refundId"), after.get("refundId"));
        assertEquals("QUEUED", after.get("refundStatus").asString());
        assertEquals("VOID", after.get("ticketStatus").asString());
        var history = send(owner, "GET", "/bookings?filter=CANCELLED", null, null).expect(200);
        assertEquals(order.toString(), history.get("items").get(0).get("orderId").asString());
        var passes = send(owner, "GET", "/bookings/" + order + "/tickets", null, null).expect(200).get("tickets");
        assertEquals(2, passes.size());
        for (var pass : passes) {
            assertEquals("VOID", pass.get("status").asString());
            assertFalse(pass.hasNonNull("credential") || pass.hasNonNull("qrPng"));
            send(owner, "GET", "/tickets/" + pass.get("id").asString() + "/print", null, null).expect(409);
        }

        var replacement = purchase(buyer());
        assertEquals(result, cancel(owner, order, "cancel").expect(200));
        assertEquals("ALREADY_CANCELLED", cancel(owner, order, "again").expect(409).get("code").asString());
        var different = timedHold(owner, 60000, seat("C3"));
        assertEquals("KEY_REUSED", cancel(owner, different, "cancel").expect(409).get("code").asString());
        assertStillBooked(replacement);
    }

    @Test
    void requiresOwnerSessionExplicitConsentAndServerPricing() throws Exception {
        var owner = buyer();
        var order = purchase(owner);
        var path = "/bookings/" + order + "/cancel";
        var anonymous = send(null, "GET", "/auth/csrf", null, null);
        var guest = new Session(null, anonymous.cookie(), anonymous.expect(200).get("token").asString());
        cancel(guest, order, "guest").expect(401);
        cancel(buyer(), order, "different").expect(404);
        cancel(new Session(owner.user(), owner.cookie(), null), order, "csrf").expect(403);
        cancel(owner, order, null).expect(400);
        cancel(owner, order, "invalid key").expect(400);
        send(owner, "POST", path, Map.of(), "missing").expect(400);
        send(owner, "POST", path, Map.of("confirm", "true"), "string").expect(400);
        send(owner, "POST", path, Map.of("confirm", 1), "number").expect(400);
        send(owner, "POST", path, Map.of("confirm", true, "amountPaise", 1), "price").expect(400);
        send(owner, "POST", path, Map.of("confirm", true, "seats", List.of("A5")), "partial").expect(400);
        var refused = send(owner, "POST", path, Map.of("confirm", false), "no").expect(422);
        assertEquals("CONFIRM_REQUIRED", refused.get("code").asString());
        assertStillBooked(order);
    }

    @Test
    void oneUsedTicketProtectsTheWholeBooking() throws Exception {
        var owner = buyer();
        var order = purchase(owner);
        var staff = db.queryForObject("SELECT id FROM users WHERE email='organizer.one@demo.reservex.test'", UUID.class);
        // Isolate this guard from the cutoff. A normal check-in would already be too late to cancel.
        assertEquals(1, db.update("""
                UPDATE tickets t SET status='USED', used_at=now(), used_by=? FROM order_seats a
                WHERE a.id=t.order_seat_id AND a.order_id=? AND a.seat_label='A6'
                """, staff, order));
        assertFalse(detail(owner, order).get("canCancel").asBoolean());
        assertEquals("TICKET_USED", cancel(owner, order, "used").expect(409).get("code").asString());
        assertStillBooked(order);
        assertEquals("MIXED", detail(owner, order).get("ticketStatus").asString());
    }

    @Test
    void unpaidHoldAndCancelledShowCannotStartCustomerRefunds() throws Exception {
        var owner = buyer();
        var unpaid = timedHold(owner, 60000, seat("C3"));
        cancel(owner, unpaid, "held").expect(409);
        assertEquals("HELD", status(unpaid));
        send(owner, "DELETE", "/reservations/" + unpaid, null, null).expect(204);
        var order = purchase(owner);
        db.update("UPDATE shows SET status='CANCELLED', cancelled_at=now(), cancel_reason='Test' WHERE id=?", show);
        assertFalse(detail(owner, order).get("canCancel").asBoolean());
        cancel(owner, order, "closed").expect(409);
        assertStillBooked(order);
    }

    @Test
    void t09CutoffPassesWhileWaitingForInventory() throws Exception {
        var owner = buyer();
        var order = purchase(owner);
        try (var gate = block(seat("A5"))) {
            db.update("""
                    UPDATE shows SET starts_at=now()+interval '24 hours 400 milliseconds',
                        ends_at=now()+interval '26 hours', sales_close_at=now()+interval '23 hours'
                    WHERE id=?
                    """, show);
            var replies = race(List.of(() -> cancel(owner, order, "wait")), () -> {
                waitForLocks(gate, 1);
                assertTrue(db.queryForObject("""
                        SELECT clock_timestamp() <= starts_at - interval '24 hours' FROM shows WHERE id=?
                        """, Boolean.class, show));
                db.queryForObject("""
                        SELECT pg_sleep(extract(epoch FROM starts_at - interval '24 hours' - clock_timestamp()) + 0.02)
                        FROM shows WHERE id=?
                        """, Object.class, show);
                unlock(gate);
            });
            assertEquals("CANCELLATION_CLOSED", replies.getFirst().expect(409).get("code").asString());
        }
        assertFalse(detail(owner, order).get("canCancel").asBoolean());
        assertEquals("CANCELLATION_CLOSED", cancel(owner, order, "later").expect(409).get("code").asString());
        assertStillBooked(order);
    }

    @Test
    void failedAuditRollsBackAllMutationsAndAllowsSameKeyRetry() throws Exception {
        var owner = buyer();
        var order = purchase(owner);
        try (var conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()); var sql = conn.createStatement()) {
            assertEquals("reservex_race", conn.getCatalog());
            sql.execute("REVOKE INSERT ON reservex.audit_log FROM reservex_app");
            try {
                cancel(owner, order, "retry").expect(503);
            } finally {
                sql.execute("GRANT INSERT ON reservex.audit_log TO reservex_app");
            }
        }
        assertStillBooked(order);
        assertEquals("VALID", detail(owner, order).get("ticketStatus").asString());
        cancel(owner, order, "retry").expect(200);
    }
}
