package com.reservex.catalog;

import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

class ModerationHttpTests extends CatalogHttpFixture {
    private static final String QUEUE = "/admin/events";
    private static final String APPROVE = "APPROVE";
    private static final String REJECT = "REJECT";

    private void grantAdmin(UUID user) {
        db.update("INSERT INTO user_roles (user_id, role) VALUES (?, 'ADMIN')", user);
    }

    private String draft() throws Exception {
        return send("POST", EVENTS, event().replace(owner.toString(), UUID.randomUUID().toString()), 201)
                .get("id").asString();
    }

    private JsonNode add(String id, JsonNode hall, int version, int day) throws Exception {
        return send("POST", EVENTS + "/" + id + "/shows", performance(hall, version, day), 201);
    }

    private JsonNode submit(String id, int version, int expected) throws Exception {
        return send("POST", EVENTS + "/" + id + "/submit", "{\"version\":" + version + "}", expected);
    }

    private String decision(int version, String action, String reason) {
        return json.writeValueAsString(java.util.Map.of("version", version, "decision", action, "reason", reason));
    }

    private JsonNode review(String id, int version, String action, String reason, int expected) throws Exception {
        return send("POST", QUEUE + "/" + id + "/review", decision(version, action, reason), expected);
    }

    @Test
    void rejectsEmptySubmissionsAndKeepsDraftsOutOfTheQueue() throws Exception {
        login(owner);
        var id = draft();
        assertEquals("NO_SHOWS", submit(id, 0, 422).get("code").asString());
        grantAdmin(other);
        login(other);
        send("GET", QUEUE + "/" + id, null, 404);
        assertFalse(send("GET", QUEUE, null, 200).get("items").toString().contains(id));
        review(id, 0, APPROVE, "Not submitted", 404);
    }

    @Test
    void rejectEditResubmitApproveAndFreezeBothNights() throws Exception {
        login(owner);
        var hall = send("POST", VENUES, LAYOUT, 201);
        var id = draft();
        add(id, hall, 0, 20);
        add(id, hall, 1, 21);
        submit(id, 1, 409);
        assertEquals("REVIEW", submit(id, 2, 200).get("status").asString());
        submit(id, 3, 409);
        send("PATCH", EVENTS + "/" + id, event().replace("{", "{\"version\":3,"), 409);
        send("PATCH", VENUES + "/" + hall.get("id").asString(), LAYOUT, 409);
        grantAdmin(other);
        login(other);
        assertTrue(send("GET", QUEUE, null, 200).get("items").toString().contains(id));
        var preview = send("GET", QUEUE + "/" + id, null, 200);
        assertEquals("Test", preview.get("organizer").asString());
        assertEquals(2, preview.at("/event/shows").size());
        assertFalse(preview.toString().contains("@example.test"));
        review(id, 3, REJECT, "  ", 400);
        review(id, 2, REJECT, "Old decision", 409);
        review(id, 3, REJECT, "  Clarify the running time.  ", 200);
        assertDecision(id, "REJECTED", "Clarify the running time.", 4);
        assertFalse(send("GET", QUEUE, null, 200).get("items").toString().contains(id));
        login(owner);
        var rejected = send("GET", EVENTS + "/" + id, null, 200);
        assertEquals("Clarify the running time.", rejected.get("reviewNote").asString());
        submit(id, 4, 409);
        String corrected = event().replace("{", "{\"version\":4,").replace("Two nights", "Two hours each night");
        assertEquals("DRAFT", send("PATCH", EVENTS + "/" + id, corrected, 200).get("status").asString());
        submit(id, 5, 200);
        login(other);
        review(id, 3, APPROVE, "Obsolete tab", 409);
        review(id, 6, APPROVE, "Timing verified", 200);
        assertDecision(id, "APPROVED", "Timing verified", 7);
        review(id, 7, REJECT, "Already decided", 409);
        login(owner);
        var published = send("GET", EVENTS + "/" + id, null, 200);
        for (var show : published.get("shows")) assertEquals("PUBLISHED", show.get("status").asString());
        assertEquals(2, published.get("shows").size());
        send("PATCH", EVENTS + "/" + id, corrected.replace("\"version\":4", "\"version\":7"), 409);
        send("POST", EVENTS + "/" + id + "/shows", performance(hall, 7, 22), 409);
    }

    private void assertDecision(String id, String status, String note, long version) {
        assertTrue(db.queryForObject("""
                SELECT status = ? AND review_note = ? AND reviewed_by = ?
                    AND reviewed_at IS NOT NULL AND version = ? FROM events WHERE id = ?
                """, Boolean.class, status, note, other, version, UUID.fromString(id)));
    }

    @Test
    void requiresLiveRolesOwnershipAndADifferentReviewer() throws Exception {
        send("GET", QUEUE, null, 401);
        login(owner);
        var id = draft();
        add(id, send("POST", VENUES, LAYOUT, 201), 0, 20);
        secondOrganizer();
        submit(id, 1, 404);
        send("GET", QUEUE, null, 403);
        login(owner);
        submit(id, 1, 200);
        review(id, 2, APPROVE, "Invalid role", 403);
        grantAdmin(owner);
        assertTrue(send("GET", QUEUE + "/" + id, null, 200).get("ownEvent").asBoolean());
        assertEquals("SELF_REVIEW", review(id, 2, APPROVE, "Mine", 403).get("code").asString());
        review(id, 2, REJECT, "Mine", 403);
        grantAdmin(other);
        login(other);
        send("POST", QUEUE + "/" + id + "/review", decision(2, "PUBLISH", "No"), 400);
        review(id, 2, APPROVE, "", 400);
        send("POST", QUEUE + "/" + id + "/review", "{\"version\":2,\"decision\":\"REJECT\"}", 400);
        var valid = csrf;
        csrf = null;
        review(id, 2, APPROVE, "Missing token", 403);
        csrf = valid;
        db.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", other);
        send("GET", QUEUE, null, 403);
        review(id, 2, APPROVE, "Inactive admin", 403);
        assertEquals("REVIEW", status(id));
    }

    private String status(String id) {
        return db.queryForObject("SELECT status FROM events WHERE id = ?", String.class, UUID.fromString(id));
    }

    @Test
    void rechecksOrganizerVenueAndInventoryWhenApproving() throws Exception {
        login(owner);
        var hall = send("POST", VENUES, LAYOUT, 201);
        var id = draft();
        var show = add(id, hall, 0, 20);
        submit(id, 1, 200);
        grantAdmin(other);
        login(other);
        db.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", owner);
        assertEquals("ORGANIZER_INACTIVE", review(id, 2, APPROVE, "Inactive", 409).get("code").asString());
        db.update("UPDATE users SET status = 'ACTIVE' WHERE id = ?", owner);
        var venueId = UUID.fromString(hall.get("id").asString());
        db.update("UPDATE venues SET owner_id = ? WHERE id = ?", other, venueId);
        assertEquals("INVALID_VENUE", review(id, 2, APPROVE, "Wrong venue", 409).get("code").asString());
        db.update("UPDATE venues SET owner_id = ? WHERE id = ?", owner, venueId);
        db.update("DELETE FROM show_seats WHERE id = ?", UUID.fromString(show.at("/show/seats/0/id").asString()));
        assertEquals("INCOMPLETE_INVENTORY", review(id, 2, APPROVE, "Missing price", 409).get("code").asString());
        assertEquals("REVIEW", status(id));
        review(id, 2, REJECT, "Reconfigure seat prices", 200);
    }

    @Test
    void detectsConflictInsideOneSubmission() throws Exception {
        login(owner);
        var hall = send("POST", VENUES, LAYOUT, 201);
        var id = draft();
        add(id, hall, 0, 20);
        var later = add(id, hall, 1, 21);
        db.update("""
                UPDATE shows SET starts_at = starts_at - interval '1 day', ends_at = ends_at - interval '1 day',
                    sales_close_at = sales_close_at - interval '1 day' WHERE id = ?
                """, UUID.fromString(later.at("/show/id").asString()));
        assertEquals("VENUE_CONFLICT", submit(id, 2, 409).get("code").asString());
        assertEquals("DRAFT", status(id));
    }

    @Test
    void racingApprovalsPublishOneWholeScheduleAndLeaveTheOtherInReview() throws Exception {
        login(owner);
        var east = send("POST", VENUES, LAYOUT, 201);
        var west = send("POST", VENUES, LAYOUT.replace("Test Hall", "West"), 201);
        var a = draft();
        var b = draft();
        add(a, east, 0, 20);
        add(a, west, 1, 21);
        add(b, west, 0, 21);
        add(b, east, 1, 22);
        submit(a, 2, 200);
        submit(b, 2, 200);
        grantAdmin(other);
        login(other);
        var gate = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var x = executor.submit(() -> approveTogether(a, gate));
            var y = executor.submit(() -> approveTogether(b, gate));
            assertEquals(java.util.Set.of("APPROVED", "VENUE_CONFLICT"),
                    java.util.Set.of(x.get(10, TimeUnit.SECONDS), y.get(10, TimeUnit.SECONDS)));
        }
        String winner = status(a).equals("APPROVED") ? a : b;
        String loser = winner.equals(a) ? b : a;
        assertEquals("REVIEW", status(loser));
        assertEquals("APPROVED", status(winner));
        for (String id : new String[]{winner, loser}) {
            assertEquals(2, db.queryForObject("SELECT count(*) FROM shows WHERE event_id = ? AND status = ?",
                    Integer.class, UUID.fromString(id), id.equals(winner) ? "PUBLISHED" : "DRAFT"));
        }
        var pending = send("GET", QUEUE + "/" + loser, null, 200);
        assertEquals(1, pending.get("conflictShowIds").size());
        assertEquals(3, pending.at("/event/version").asInt());
        review(loser, 3, REJECT, "Move the clashing date", 200);
    }

    private String approveTogether(String id, CyclicBarrier gate) throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                        "http://127.0.0.1:" + port + "/api/v1" + QUEUE + "/" + id + "/review"))
                .header("Origin", "http://127.0.0.1:5173").header("Content-Type", "application/json")
                .header("X-CSRF-TOKEN", csrf).timeout(java.time.Duration.ofSeconds(8))
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(decision(3, APPROVE, "Checked both venues")))
                .build();
        gate.await(5, TimeUnit.SECONDS);
        var result = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
        var body = json.readTree(result.body());
        if (result.statusCode() == 200) return body.at("/event/status").asString();
        assertEquals(409, result.statusCode());
        return body.get("code").asString();
    }
}
