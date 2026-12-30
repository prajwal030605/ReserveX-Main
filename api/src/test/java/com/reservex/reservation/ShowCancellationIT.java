package com.reservex.reservation;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = "reservex.expiry.enabled=false")
class ShowCancellationIT extends HoldHttpFixture {
    private final String path = "/admin/shows/" + show + "/cancel";
    private final String cancelKey = "cancel-" + show;
    private final String reason = "Venue is unavailable";
    private final Map<String, Object> body = Map.of("confirm", true, "reason", reason);

    private Session demo(String name) throws Exception {
        var email = name + "@demo.reservex.test";
        return login(db.queryForObject("SELECT id FROM users WHERE email=?", UUID.class, email), email);
    }

    private UUID purchase(Session owner) throws Exception {
        var order = timedHold(owner, 120000, seat("A5"), seat("A6"));
        send(owner, "POST", "/payments", Map.of("orderId", order), "pay").expect(202);
        long deadline = System.nanoTime() + 5_000_000_000L;
        while ("HELD".equals(status(order)) && System.nanoTime() < deadline) Thread.sleep(50);
        assertEquals("CONFIRMED", status(order));
        return order;
    }

    private String openDoors(Session owner, UUID order) throws Exception {
        db.update("""
                UPDATE shows SET starts_at=now()+interval '30 minutes', ends_at=now()+interval '2 hours',
                    sales_close_at=now()+interval '25 minutes' WHERE id=?
                """, show);
        return send(owner, "GET", "/bookings/" + order + "/tickets", null, null)
                .expect(200).get("tickets").get(0).get("credential").asString();
    }

    @AfterEach
    void releaseEntrySlot() {
        db.update("UPDATE shows SET status='ENDED' WHERE id=? AND status='PUBLISHED'", show);
    }

    private int count(String sql, Object... args) {
        return db.queryForObject(sql, Integer.class, args);
    }

    private Reply scan(Session organizer, String credential) throws Exception {
        return send(organizer, "POST", "/organizer/shows/" + show + "/check-ins",
                Map.of("credential", credential), "scan-" + show);
    }

    @Test
    void t15CloseFirstThenReleaseAnActiveHoldAndRefundOneSale() throws Exception {
        var admin = demo("admin");
        var organizer = demo("organizer.one");
        var buyer = buyer();
        var waiting = buyer();
        var order = purchase(buyer);
        var held = timedHold(waiting, 120000, seat("C3"));
        var code = openDoors(buyer, order);
        String otherStatus = db.queryForObject("SELECT status FROM shows WHERE id=?", String.class, otherShow);
        // An inventory lock stalls the order worker. The admin decision must still commit independently.
        try (var gate = block(seat("A6"))) {
            var accepted = send(admin, "POST", path, body, cancelKey).expect(202);
            assertEquals(show.toString(), accepted.get("id").asString());
            assertEquals("ACCEPTED", accepted.get("status").asString());
            assertEquals(1, count("SELECT count(*) FROM shows WHERE id=? AND status='CANCELLED' AND cancel_reason=?",
                    show, reason));
            assertEquals("CONFIRMED", status(order));
            assertEquals(accepted, send(admin, "POST", path, body, cancelKey).expect(202));
            send(admin, "POST", path, Map.of("confirm", true, "reason", "Changed"), cancelKey).expect(409);
            send(admin, "POST", path, body, "again").expect(409);
            hold(waiting, "closed", seat("A7")).expect(404);
            send(waiting, "POST", "/payments", Map.of("orderId", held), "late").expect(409);
            unlock(gate);
        }
        assertEquals("TICKET_INACTIVE", scan(organizer, code).expect(409).get("code").asString());

        long deadline = System.nanoTime() + 15_000_000_000L;
        while (System.nanoTime() < deadline) {
            if ("RELEASED".equals(status(held)) && count("""
                    SELECT count(*) FROM refunds r JOIN payments p ON p.id=r.payment_id
                    WHERE p.order_id=? AND r.status='SUCCEEDED' AND r.amount_paise=999800 AND r.reason='SHOW_CANCELLED'
                    """, order) == 1) break;
            Thread.sleep(100);
        }
        assertEquals("CANCELLED", status(order));
        assertEquals("RELEASED", status(held));
        assertEquals(0, count("SELECT count(*) FROM order_seats WHERE show_id=? AND released_at IS NULL", show));
        assertEquals(2, count("""
                SELECT count(*) FROM tickets t JOIN order_seats a ON t.order_seat_id=a.id
                WHERE a.order_id=? AND t.status='VOID'
                """, order));
        assertEquals(1, count("""
                SELECT count(*) FROM payments p JOIN refunds r ON r.payment_id=p.id
                JOIN simulator_operations s ON s.operation_key LIKE 'refund/'||p.id||'/%'
                WHERE p.order_id=? AND r.status='SUCCEEDED' AND r.amount_paise=999800 AND r.reason='SHOW_CANCELLED'
                  AND s.outcome='SUCCEEDED'
                """, order));
        assertEquals(0, count("SELECT count(*) FROM payments WHERE order_id=?", held));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CANCEL_SHOW' AND entity_id=? AND actor_id=?",
                show, admin.user()));
        for (var id : List.of(held, order)) {
            assertEquals(1, count("""
                    SELECT count(*) FROM notifications n JOIN orders o ON n.order_id=o.id
                    WHERE o.id=? AND n.kind='SHOW_CANCELLED' AND n.recipient_id=o.customer_id
                    """, id));
        }
        assertEquals(otherStatus, db.queryForObject("SELECT status FROM shows WHERE id=?", String.class, otherShow));
        System.out.println("T15 closed before cleanup, released hold, two void tickets, one payout and two notices");
    }

    @Test
    void aConcurrentEntryAndCancellationCannotBothWin() throws Exception {
        var admin = demo("admin");
        var organizer = demo("organizer.one");
        var owner = buyer();
        var order = purchase(owner);
        var credential = openDoors(owner, order);
        Callable<Reply> checkIn = () -> scan(organizer, credential);
        Callable<Reply> cancel = () -> send(admin, "POST", path, body, cancelKey);
        var pair = race(List.of(checkIn, cancel), () -> {});
        if (pair.getFirst().status() == 200) {
            pair.getLast().expect(409);
            assertEquals(1, count("SELECT count(*) FROM shows WHERE id=? AND status='PUBLISHED'", show));
        } else {
            pair.getFirst().expect(409);
            pair.getLast().expect(202);
            assertEquals(1, count("SELECT count(*) FROM shows WHERE id=? AND status='CANCELLED'", show));
        }
    }

    @Test
    void existingEntryPreventsShowCancellation() throws Exception {
        var owner = buyer();
        var order = purchase(owner);
        scan(demo("organizer.one"), openDoors(owner, order)).expect(200);
        send(demo("admin"), "POST", path, body, "late").expect(409);
        assertEquals("CONFIRMED", status(order));
        assertEquals(1, count("SELECT count(*) FROM shows WHERE id=? AND status='PUBLISHED'", show));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE action='CANCEL_SHOW' AND entity_id=?", show));
    }

    @Test
    void onlyActiveAdminsWithExplicitConfirmationCanCancelPublishedShows() throws Exception {
        var admin = demo("admin");
        var anonymous = send(null, "GET", "/auth/csrf", null, null);
        var guest = new Session(null, anonymous.cookie(), anonymous.expect(200).get("token").asString());
        send(guest, "POST", path, body, "guest").expect(401);
        send(buyer(), "POST", path, body, "buyer").expect(403);
        send(demo("organizer.one"), "POST", path, body, "staff").expect(403);
        send(new Session(admin.user(), admin.cookie(), null), "POST", path, body, "csrf").expect(403);
        send(admin, "POST", path, body, null).expect(400);
        send(admin, "POST", path, Map.of("confirm", false, "reason", reason), "false").expect(422);
        send(admin, "POST", path, Map.of("confirm", true, "reason", "   "), "blank").expect(400);
        send(admin, "POST", path, Map.of("reason", reason), "missing").expect(400);
        send(admin, "POST", "/admin/shows/" + UUID.randomUUID() + "/cancel", body, "absent").expect(404);
        db.update("UPDATE shows SET status='DRAFT' WHERE id=?", show);
        send(admin, "POST", path, body, "draft").expect(409);
        db.update("UPDATE shows SET status='ENDED' WHERE id=?", show);
        send(admin, "POST", path, body, "ended").expect(409);
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE action='CANCEL_SHOW' AND entity_id=?", show));
    }
}
