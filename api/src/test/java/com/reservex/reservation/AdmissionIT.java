package com.reservex.reservation;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = {"reservex.expiry.enabled=false", "reservex.delivery.enabled=false"})
class AdmissionIT extends HoldHttpFixture {
    private UUID purchase(Session owner) throws Exception {
        var order = timedHold(owner, 60000, seat("A5"), seat("A6"));
        var payment = send(owner, "POST", "/payments", Map.of("orderId", order), "pay").expect(202);
        assertEquals("CONFIRMED", status(order));
        assertEquals("PENDING", payment.get("status").asString());
        return order;
    }

    private JsonNode tickets(Session owner, UUID order) throws Exception {
        return send(owner, "GET", "/bookings/" + order + "/tickets", null, null).expect(200).get("tickets");
    }

    private Session organizer(String number) throws Exception {
        var email = "organizer." + number + "@demo.reservex.test";
        return login(db.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email), email);
    }

    @AfterEach
    void freeDemoSlot() {
        db.update("UPDATE shows SET status='ENDED' WHERE id=?", show);
    }

    private void entryWindow() {
        db.update("""
                UPDATE shows SET starts_at = now() + interval '30 minutes', ends_at = now() + interval '2 hours',
                    sales_close_at = now() + interval '25 minutes' WHERE id = ?
                """, show);
    }

    private Reply scan(Session staff, UUID performance, String credential, String key) throws Exception {
        return send(staff, "POST", "/organizer/shows/" + performance + "/check-ins",
                Map.of("credential", credential), key);
    }

    @Test
    void paidSeatsHaveSeparateOwnerOnlyTickets() throws Exception {
        var owner = buyer();
        var order = purchase(owner);
        var detail = send(owner, "GET", "/bookings/" + order, null, null).expect(200);
        assertEquals("CONFIRMED", detail.get("status").asString());
        assertEquals(999800, detail.get("totalPaise").asLong());
        var tickets = tickets(owner, order);
        assertEquals(2, tickets.size());
        assertFalse(tickets.get(0).get("credential").equals(tickets.get(1).get("credential")));
        var other = buyer();
        send(other, "GET", "/bookings/" + order, null, null).expect(404);
        send(other, "GET", "/bookings/" + order + "/tickets", null, null).expect(404);
        var path = "/tickets/" + tickets.get(0).get("id").asString() + "/print";
        send(other, "GET", path, null, null).expect(404);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                .header("Cookie", owner.cookie()).GET().build();
        try (var client = HttpClient.newHttpClient()) {
            var page = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, page.statusCode());
            assertTrue(page.headers().firstValue("Cache-Control").orElseThrow().contains("no-store"));
            assertTrue(page.body().contains(tickets.get(0).get("credential").asString()));
            assertTrue(page.body().contains(tickets.get(0).get("qrPng").asString()));
            assertFalse(page.body().contains(tickets.get(1).get("credential").asString()));
        }
    }

    @Test
    void historyIsScopedAndCanPageThroughPurchases() throws Exception {
        var owner = buyer();
        var order = purchase(owner);
        var next = timedHold(owner, 60000, seat("C4"));
        send(owner, "POST", "/payments", Map.of("orderId", next), "more").expect(202);
        var page = send(owner, "GET", "/bookings?limit=1&filter=UPCOMING", null, null).expect(200);
        assertEquals(next.toString(), page.get("items").get(0).get("orderId").asString());
        var last = send(owner, "GET", "/bookings?cursor=" + page.get("nextCursor").asString(), null, null).expect(200);
        assertEquals(1, last.get("items").size());
        assertEquals(order.toString(), last.get("items").get(0).get("orderId").asString());
        assertFalse(last.toString().contains("credential"));
        assertEquals(0, send(buyer(), "GET", "/bookings", null, null).expect(200).get("items").size());
        for (var bad : List.of("filter=ALL_USERS", "limit=0", "cursor=abc")) {
            send(owner, "GET", "/bookings?" + bad, null, null).expect(400);
        }
        send(null, "GET", "/bookings", null, null).expect(401);
        assertEquals(0, send(organizer("one"), "GET", "/bookings", null, null).expect(200).get("items").size());
        var email = "admin@demo.reservex.test";
        var admin = login(db.queryForObject("SELECT id FROM users WHERE email=?", UUID.class, email), email);
        send(admin, "GET", "/bookings", null, null).expect(403);
    }

    @Test
    void pendingAttemptSurvivesCheckoutRefresh() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"));
        db.update("""
                INSERT INTO payments (order_id, amount_paise, currency, provider_ref)
                SELECT id, total_paise, currency, ? FROM orders WHERE id=?
                """, UUID.randomUUID().toString(), order);
        var hold = "/reservations/" + order;
        assertTrue(send(owner, "GET", hold, null, null).expect(200).path("paymentPending").asBoolean(false));
        assertTrue(send(owner, "GET", "/me/holds", null, null).expect(200)
                .get("items").get(0).get("paymentPending").asBoolean());
        var page = send(owner, "GET", "/bookings?filter=PAYMENTS", null, null).expect(200);
        assertEquals("PENDING", page.get("items").get(0).get("paymentStatus").asString());
        send(owner, "GET", "/bookings/" + order + "/tickets", null, null).expect(404);
    }

    @Test
    void privateScansRequireTheRightShowAndStaffAndAnActivePass() throws Exception {
        var owner = buyer();
        var order = purchase(owner);
        var ticket = tickets(owner, order).get(0);
        var raw = ticket.get("credential").asString();
        var id = UUID.fromString(ticket.get("id").asString());
        var staff = organizer("one");
        var foreign = organizer("two");
        var path = "/organizer/shows/" + show;
        send(staff, "GET", path + "/entry", null, null).expect(200);
        send(foreign, "GET", path + "/entry", null, null).expect(404);
        scan(foreign, show, raw, "foreign").expect(404);
        scan(owner, show, raw, "buyer").expect(403);
        scan(new Session(staff.user(), staff.cookie(), null), show, raw, "csrf").expect(403);
        scan(staff, show, raw, null).expect(400);
        send(staff, "POST", path + "/check-ins", Map.of("ticketRef", ticket.get("ticketRef").asString()),
                "reference").expect(400);
        send(staff, "POST", path + "/check-ins", Map.of("credential", raw, "ticketRef", "T-" + UUID.randomUUID()),
                "mismatch").expect(404);
        scan(staff, show, "a".repeat(43), "unknown").expect(404);
        assertEquals("WRONG_SHOW", scan(staff, otherShow, raw, "wrong").expect(409).get("code").asString());
        assertEquals("ENTRY_CLOSED", scan(staff, show, raw, "early").expect(409).get("code").asString());
        entryWindow();
        assertEquals("ENTRY_CLOSED", scan(staff, show, raw, "early").expect(409).get("code").asString());
        assertEquals("KEY_REUSED", scan(staff, show, raw, "wrong").expect(409).get("code").asString());
        db.update("UPDATE tickets SET status='VOID', voided_at=now() WHERE id=?", id);
        assertEquals("TICKET_INACTIVE", scan(staff, show, raw, "void").expect(409).get("code").asString());
        var hidden = tickets(owner, order).get(0);
        assertFalse(hidden.hasNonNull("qrPng") || hidden.hasNonNull("credential"));
        send(owner, "GET", "/tickets/" + id + "/print", null, null).expect(409);
        db.update("UPDATE shows SET status='CANCELLED', cancelled_at=now(), cancel_reason='Test' WHERE id=?", show);
        var other = tickets(owner, order).get(1);
        assertEquals("VOID", other.get("status").asString());
        assertFalse(other.hasNonNull("qrPng"));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM audit_log WHERE entity_id=?", Integer.class, id));
    }

    @Test
    void closedShowHasNoUsableCodes() throws Exception {
        var owner = buyer();
        var order = purchase(owner);
        var raw = tickets(owner, order).get(0).get("credential").asString();
        db.update("""
                UPDATE shows SET sales_open_at = now() - interval '2 days', sales_close_at = now() - interval '2 hours',
                    starts_at = now() - interval '1 hour', ends_at = now() WHERE id = ?
                """, show);
        assertEquals("ENTRY_CLOSED", scan(organizer("one"), show, raw, "closed").expect(409).get("code").asString());
        assertFalse(tickets(owner, order).get(0).hasNonNull("credential"));
        assertEquals(1, send(owner, "GET", "/bookings?filter=PAST", null, null).expect(200).get("items").size());
    }

    @Test
    void twoDevicesCanAdmitOnlyOnce() throws Exception {
        var owner = buyer();
        var order = purchase(owner);
        var ticket = tickets(owner, order).get(0);
        var raw = ticket.get("credential").asString();
        var first = organizer("one");
        var second = organizer("one");
        entryWindow();
        try (var gate = block(seat("A5"))) {
            Callable<Reply> a = () -> scan(first, show, raw, "reader-a");
            Callable<Reply> b = () -> scan(second, show, raw, "reader-b");
            var pair = race(List.of(a, b), () -> {
                waitForLocks(gate, 2);
                unlock(gate);
            });
            assertEquals(List.of(200, 409), pair.stream().map(Reply::status).sorted().toList());
            var ok = pair.getFirst().status() == 200 ? 0 : 1;
            var admitted = pair.get(ok).expect(200);
            assertFalse(admitted.get("replayed").asBoolean());
            assertEquals("A5", admitted.get("seatLabel").asString());
            assertEquals("ALREADY_USED", pair.get(1 - ok).expect(409).get("code").asString());
            var replay = scan(first, show, raw, ok == 0 ? "reader-a" : "reader-b").expect(200);
            assertTrue(replay.get("replayed").asBoolean());
            assertEquals(admitted.get("usedAt"), replay.get("usedAt"));
        }
        assertEquals(1, db.queryForObject("SELECT count(*) FROM tickets WHERE id = ? AND status='USED' AND used_by = ?",
                Integer.class, UUID.fromString(ticket.get("id").asString()), first.user()));
        assertFalse(tickets(owner, order).get(0).hasNonNull("credential"));
        assertEquals(1, db.queryForObject("SELECT count(*) FROM audit_log WHERE entity_id=? AND action='CHECK_IN'",
                Integer.class, UUID.fromString(ticket.get("id").asString())));
        assertFalse(db.queryForObject("SELECT EXISTS (SELECT 1 FROM idempotency_keys k WHERE k::text LIKE ?)",
                Boolean.class, "%" + raw + "%"));
    }
}
