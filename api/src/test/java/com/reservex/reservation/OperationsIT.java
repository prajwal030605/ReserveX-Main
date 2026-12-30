package com.reservex.reservation;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = {"reservex.expiry.enabled=false", "reservex.delivery.enabled=false"})
class OperationsIT extends HoldHttpFixture {
    private Session demo(String user) throws Exception {
        String email = user + "@demo.reservex.test";
        return login(db.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email), email);
    }

    private Reply change(Session actor, UUID account, String status, String reason) throws Exception {
        return send(actor, "PATCH", "/admin/users/" + account + "/status",
                Map.of("status", status, "reason", reason), null);
    }

    @Test
    void t11AccountChangesAreRestrictedAuditedAndEffectiveOnTheNextRequest() throws Exception {
        var admin = demo("admin");
        var customer = buyer();
        send(null, "GET", "/admin/users", null, null).expect(401);
        send(customer, "GET", "/admin/users", null, null).expect(403);
        change(customer, admin.user(), "SUSPENDED", "Unauthorized").expect(403);
        var results = send(admin, "GET", "/admin/users?q=mira", null, null).expect(200).get("items");
        assertEquals(1, results.size());
        assertTrue(results.get(0).get("self").asBoolean());
        assertFalse(results.toString().contains("@"));
        assertFalse(results.toString().contains("password"));
        change(admin, admin.user(), "SUSPENDED", "Self suspension").expect(409);
        change(admin, UUID.randomUUID(), "SUSPENDED", "Unknown user").expect(404);
        change(admin, customer.user(), "SUSPENDED", "  ").expect(400);
        change(admin, customer.user(), "SUSPENDED", "x".repeat(301)).expect(400);
        change(admin, customer.user(), "ARCHIVED", "Invalid state").expect(400);
        change(new Session(admin.user(), admin.cookie(), null), customer.user(), "SUSPENDED", "No CSRF").expect(403);
        change(admin, customer.user(), "SUSPENDED", "  Investigating demo  ").expect(204);
        send(customer, "GET", "/notifications", null, null).expect(403);
        // The account endpoint also invalidates this inactive session.
        send(customer, "GET", "/me", null, null).expect(403);
        send(customer, "GET", "/notifications", null, null).expect(401);
        change(admin, customer.user(), "ACTIVE", "Review completed").expect(204);
        send(customer, "GET", "/notifications", null, null).expect(401);
        var renewed = login(customer.user(), customer.user() + "@example.test");
        send(renewed, "GET", "/notifications", null, null).expect(200);
        assertEquals(List.of("Investigating demo", "Review completed"), db.queryForList("""
                SELECT reason FROM audit_log WHERE actor_id = ? AND entity_id = ? ORDER BY created_at
                """, String.class, admin.user(), customer.user()));
    }

    @Test
    void simultaneousSuspensionsCannotRemoveEveryAdmin() throws Exception {
        var first = demo("admin");
        var second = buyer();
        db.update("INSERT INTO user_roles (user_id, role) VALUES (?, 'ADMIN')", second.user());
        try {
            var replies = race(List.of(
                    () -> change(first, second.user(), "SUSPENDED", "First review"),
                    () -> change(second, first.user(), "SUSPENDED", "Second review")
            ), () -> {});
            assertEquals(List.of(204, 403), replies.stream().map(Reply::status).sorted().toList());
            assertEquals(1, db.queryForObject("""
                    SELECT count(*) FROM users u JOIN user_roles r ON r.user_id=u.id
                    WHERE r.role='ADMIN' AND u.status='ACTIVE'
                    """, Integer.class));
        } finally {
            db.update("UPDATE users SET status='ACTIVE' WHERE id=?", first.user());
            db.update("UPDATE users SET status='SUSPENDED' WHERE id=?", second.user());
        }
    }

    @Test
    void notificationPagesAndReadTimestampsBelongToTheRecipient() throws Exception {
        var owner = buyer();
        var stranger = buyer();
        for (int i = 0; i < 2; i++) {
            var event = UUID.randomUUID();
            db.update("""
                    WITH source AS (
                        INSERT INTO outbox_events (topic, aggregate_id, dedupe_key, payload)
                        VALUES ('NOTICE', ?, ?, jsonb_build_object('schemaVersion', 1, 'aggregateId', ?::uuid))
                        RETURNING id
                    )
                    INSERT INTO notifications (source_event_id, recipient_id, kind, message)
                    SELECT id, ?, 'NOTICE', 'Demo notice' FROM source
                    """, event, event.toString(), event, owner.user());
        }
        String list = "/notifications?limit=1";
        send(null, "GET", list, null, null).expect(401);
        var first = send(owner, "GET", list, null, null).expect(200);
        var next = send(owner, "GET", list + "&cursor=" + first.get("nextCursor").asString(), null, null).expect(200);
        var item = first.get("items").get(0);
        assertTrue(item.get("readAt").isNull());
        assertNotEquals(item.get("id"), next.get("items").get(0).get("id"));
        assertTrue(next.get("nextCursor").isNull());
        String mark = "/notifications/" + item.get("id").asString();
        assertEquals(0, send(stranger, "GET", list, null, null).expect(200).get("items").size());
        send(stranger, "PATCH", mark, Map.of(), null).expect(404);
        send(owner, "PATCH", mark, Map.of("readAt", "yesterday"), null).expect(400);
        send(owner, "PATCH", mark, Map.of(), null).expect(204);
        var read = send(owner, "GET", list, null, null).expect(200).get("items").get(0).get("readAt");
        assertFalse(read.isNull());
        send(owner, "PATCH", mark, Map.of(), null).expect(204);
        assertEquals(read, send(owner, "GET", list, null, null).expect(200).get("items").get(0).get("readAt"));
    }

    private HttpResponse<String> csv(Session user, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                .header("Cookie", user.cookie()).GET().build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void attendeesRequireOwnershipAndExposeOnlyEntryReferences() throws Exception {
        var owner = demo("organizer.one");
        var guest = buyer();
        var order = timedHold(guest, 60000, seat("A5"), seat("A6"));
        String roster = "/organizer/shows/" + show + "/attendees";
        send(guest, "GET", roster, null, null).expect(403);
        send(demo("organizer.two"), "GET", roster + "?format=csv", null, null).expect(404);
        send(owner, "GET", roster + "?status=VOID", null, null).expect(400);
        assertEquals(0, send(owner, "GET", roster, null, null).expect(200).get("items").size());
        send(guest, "POST", "/payments", Map.of("orderId", order), "pay").expect(202);
        var first = send(owner, "GET", roster + "?limit=1", null, null).expect(200);
        var item = first.get("items").get(0);
        assertEquals(4, item.size());
        String ref = item.get("ticketRef").asString();
        assertEquals(1, send(owner, "GET", roster + "?reference=" + ref, null, null).expect(200).get("items").size());
        assertEquals(0, send(owner, "GET", roster + "?status=USED", null, null).expect(200).get("items").size());
        var csv = csv(owner, roster + "?format=csv&status=VALID&limit=1");
        assertEquals(200, csv.statusCode());
        assertTrue(csv.headers().firstValue("Content-Type").orElseThrow().startsWith("text/csv"));
        assertTrue(csv.headers().firstValue("Cache-Control").orElseThrow().contains("no-store"));
        assertEquals(3, csv.body().lines().count());
        assertTrue(csv.body().contains(ref));
        assertFalse(csv.body().contains(item.get("id").asString()));
        assertFalse(csv.body().contains(order.toString()));
        send(guest, "POST", "/bookings/" + order + "/cancel", Map.of("confirm", true), "cancel").expect(200);
        assertEquals(1, csv(owner, roster + "?format=csv").body().lines().count());
    }

    @Test
    void csvEscapesSpreadsheetFormulasQuotesAndCommas() throws Exception {
        var staff = demo("organizer.one");
        var customer = buyer();
        var order = timedHold(customer, 60000, seat("A5"));
        send(customer, "POST", "/payments", Map.of("orderId", order), "buy").expect(202);
        // Only the isolated test container can supply a legacy reference outside the issuer's format.
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var update = connection.prepareStatement("""
                     UPDATE reservex.tickets SET ticket_ref=?, status='USED', used_at=now(), used_by=?
                     WHERE order_seat_id IN (SELECT id FROM reservex.order_seats WHERE order_id=?)
                     """)) {
            update.setString(1, "=SUM(1,2)\"demo\"");
            update.setObject(2, staff.user());
            update.setObject(3, order);
            assertEquals(1, update.executeUpdate());
        }
        var result = csv(staff, "/organizer/shows/" + show + "/attendees?format=csv&status=USED");
        assertEquals(200, result.statusCode());
        assertTrue(result.body().contains("\"'=SUM(1,2)\"\"demo\"\"\""));
    }
}
