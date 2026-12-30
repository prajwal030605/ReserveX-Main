package com.reservex.catalog;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class CatalogHttpTests {
    private static final String VENUES = "/organizer/venues";
    private static final String EVENTS = "/organizer/events";
    private static final String SHOWS = "/organizer/shows/";
    private static final String LAYOUT = """
            {"name":"Test Hall","address":"1 Test Street","city":"Delhi","timezone":"Asia/Kolkata",
             "sections":[{"name":"Platinum","seats":[
                {"rowLabel":"A","seatNo":5,"x":5,"y":1,"segment":1,"accessible":false},
                {"rowLabel":"A","seatNo":6,"x":7,"y":1,"segment":2,"accessible":true}]}]}
            """;

    @Autowired JdbcTemplate db;
    @Autowired DataSource pool;
    @Autowired ObjectMapper json;
    @Autowired PasswordEncoder encoder;
    @LocalServerPort int port;
    @Value("${spring.datasource.url}") String url;
    @Value("${spring.flyway.user}") String migrator;
    @Value("${spring.flyway.password}") String migrationPassword;

    private final HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final String password = UUID.randomUUID().toString();
    private String csrf;

    @BeforeEach
    void fixtures() {
        assertEquals("reservex_test", db.queryForObject("SELECT current_database()", String.class));
        String hash = encoder.encode(password);
        for (var user : new UUID[]{owner, other}) {
            db.update("INSERT INTO users (id, email, display_name, password_hash) VALUES (?, ?, 'Test', ?)",
                    user, user + "@example.test", hash);
            db.update("INSERT INTO user_roles (user_id, role) VALUES (?, ?)", user,
                    user.equals(owner) ? "ORGANIZER" : "CUSTOMER");
        }
    }

    @AfterEach
    void removeOnlyThisTestsFixtures() throws Exception {
        client.close();
        // HTTP transactions commit independently. Delete only the two random owners' rows, children first.
        try (var connection = DriverManager.getConnection(url, migrator, migrationPassword)) {
            assertEquals("reservex_test", connection.getCatalog());
            connection.setAutoCommit(false);
            String venues = "SELECT id FROM venues WHERE owner_id IN (?, ?)";
            String events = "SELECT id FROM events WHERE organizer_id IN (?, ?)";
            for (var sql : new String[]{
                    "DELETE FROM show_seats WHERE show_id IN (SELECT id FROM shows WHERE event_id IN (" + events + "))",
                    "DELETE FROM shows WHERE event_id IN (" + events + ")",
                    "DELETE FROM events WHERE organizer_id IN (?, ?)",
                    "DELETE FROM seats WHERE venue_id IN (" + venues + ")",
                    "DELETE FROM sections WHERE venue_id IN (" + venues + ")",
                    "DELETE FROM venues WHERE owner_id IN (?, ?)",
                    "DELETE FROM user_roles WHERE user_id IN (?, ?)",
                    "DELETE FROM users WHERE id IN (?, ?)"}) {
                try (var command = connection.prepareStatement(sql)) {
                    command.setObject(1, owner);
                    command.setObject(2, other);
                    command.executeUpdate();
                }
            }
            connection.commit();
        }
    }

    private JsonNode send(String method, String path, String body, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path));
        if (body != null) {
            request.header("Origin", "http://127.0.0.1:5173").header("Content-Type", "application/json");
            if (csrf != null) request.header("X-CSRF-TOKEN", csrf);
            request.method(method, HttpRequest.BodyPublishers.ofString(body));
        }
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), path);
        assertTrue(response.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertFalse(response.body().contains(password));
        var data = json.readTree(response.body());
        if (status >= 400) {
            assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/problem+json"));
            assertEquals(status, data.get("status").asInt());
            assertTrue(data.has("requestId"));
            assertEquals(5, data.size());
        }
        return data;
    }

    private void login(UUID user) throws Exception {
        csrf = send("GET", "/auth/csrf", null, 200).get("token").asString();
        send("POST", "/auth/login", """
                {"email":"%s@example.test","password":"%s"}
                """.formatted(user, password), 200);
        csrf = send("GET", "/auth/csrf", null, 200).get("token").asString();
    }

    @Test
    void organizerReadsTheirOwnNestedLayout() throws Exception {
        login(owner);
        var venue = send("POST", VENUES, LAYOUT, 201);
        var read = send("GET", VENUES + "/" + venue.get("id").asString(), null, 200);
        assertEquals(venue, read);
        var seats = read.at("/sections/0/seats");
        assertEquals("A5", seats.get(0).get("label").asString());
        assertEquals("A6", seats.get(1).get("label").asString());
        assertTrue(seats.get(1).get("accessible").asBoolean());
        assertNotEquals(seats.get(0).get("segment"), seats.get(1).get("segment"));
        assertEquals(1, send("GET", VENUES, null, 200).get("items").size());
    }

    @Test
    void deniesSignedOutCustomerAndSuspendedOrganizer() throws Exception {
        send("GET", VENUES, null, 401);
        login(other);
        send("GET", VENUES, null, 403);
        send("POST", VENUES, LAYOUT, 403);
        login(owner);
        send("GET", VENUES, null, 200);
        db.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", owner);
        send("GET", VENUES, null, 403);
        send("POST", VENUES, LAYOUT, 403);
    }

    @Test
    void rejectsDuplicateLabelsPositionsInvalidTimezonesAndOwnerInjection() throws Exception {
        login(owner);
        assertEquals("DUPLICATE_LABEL", send("POST", VENUES, LAYOUT.replace("\"seatNo\":6", "\"seatNo\":5"), 422)
                .get("code").asString());
        assertEquals("DUPLICATE_POSITION", send("POST", VENUES, LAYOUT.replace("\"x\":7", "\"x\":5"), 422)
                .get("code").asString());
        send("POST", VENUES, LAYOUT.replace("Asia/Kolkata", "Madeup/City"), 422);
        send("POST", VENUES, LAYOUT.replace("\"address\"", "\"ownerId\":\"" + other + "\",\"address\""), 400);
        send("POST", VENUES, LAYOUT.replace("\"seatNo\":5", "\"seatNo\":5.1"), 400);
        assertEquals(0, send("GET", VENUES, null, 200).get("items").size());
        csrf = null;
        send("POST", VENUES, LAYOUT, 403);
    }

    @Test
    void paginatesOwnedVenuesAndAllowsUnusedLayoutCorrection() throws Exception {
        login(owner);
        var path = VENUES + "/" + send("POST", VENUES, LAYOUT, 201).get("id").asString();
        var fixed = send("PATCH", path, LAYOUT.replace("\"seatNo\":5", "\"seatNo\":4"), 200);
        assertEquals("A4", fixed.at("/sections/0/seats/0/label").asString());
        send("POST", VENUES, LAYOUT, 201);
        var first = send("GET", VENUES + "?limit=1", null, 200);
        var last = send("GET", VENUES + "?limit=1&cursor=" + first.get("nextCursor").asString(), null, 200);
        assertNotEquals(first.at("/items/0/id"), last.at("/items/0/id"));
        assertTrue(last.get("nextCursor").isNull());
        send("GET", VENUES + "?limit=101", null, 400);
        send("GET", VENUES + "?cursor=invalid", null, 400);
        secondOrganizer();
        assertEquals(0, send("GET", VENUES + "?organizer=" + owner, null, 200).get("items").size());
        send("GET", path + "?organizer=" + owner, null, 404);
        send("PATCH", path, LAYOUT, 404);
    }

    private void secondOrganizer() throws Exception {
        db.update("INSERT INTO user_roles (user_id, role) VALUES (?, 'ORGANIZER')", other);
        login(other);
    }

    private String event() {
        return """
                {"title":"Test concert","slug":"%s","category":"CONCERT","description":"Two nights"}
                """.formatted(owner);
    }

    private String performance(JsonNode venue, int version, int day) {
        return """
                {"version":%d,"venueId":"%s","startsAt":"2027-03-%02dT14:00:00Z","endsAt":"2027-03-%02dT16:00:00Z",
                 "salesOpenAt":"2027-03-01T14:00:00Z","salesCloseAt":"2027-03-%02dT13:55:00Z",
                 "sectionPrices":[{"sectionId":"%s","pricePaise":499900}],"blockedSeatIds":[]}
                """.formatted(version, venue.get("id").asString(), day, day, day,
                venue.at("/sections/0/id").asString());
    }

    @Test
    void configuresTwoNightsAndRepricesOnlyTheDraftBeingEdited() throws Exception {
        login(owner);
        var hall = send("POST", VENUES, LAYOUT, 201);
        String path = EVENTS + "/" + send("POST", EVENTS, event(), 201).get("id").asString();
        var first = send("POST", path + "/shows", performance(hall, 0, 20), 201);
        var second = send("POST", path + "/shows", performance(hall, 1, 21), 201);
        assertEquals(2, second.get("version").asInt());
        var a5 = hall.at("/sections/0/seats/0/id");
        assertEquals(a5, first.at("/show/seats/0/seatId"));
        assertEquals(a5, second.at("/show/seats/0/seatId"));
        assertNotEquals(first.at("/show/seats/0/id"), second.at("/show/seats/0/id"));
        var edit = performance(hall, 2, 20).replace("499900", "299900").replace("[]", "[" + a5 + "]");
        String update = SHOWS + first.at("/show/id").asString();
        send("PATCH", update, edit, 200);
        send("PATCH", update, edit, 409);
        var detail = send("GET", path, null, 200);
        assertEquals(3, detail.get("version").asInt());
        assertTrue(detail.at("/shows/0/seats/0/blocked").asBoolean());
        assertEquals(299900, detail.at("/shows/0/seats/0/pricePaise").asInt());
        assertFalse(detail.at("/shows/1/seats/0/blocked").asBoolean());
        assertEquals(499900, detail.at("/shows/1/seats/0/pricePaise").asInt());
        assertEquals(first.at("/show/seats/0/id"), detail.at("/shows/0/seats/0/id"));
        send("PATCH", VENUES + "/" + hall.get("id").asString(), LAYOUT, 409);
    }

    @Test
    void failedPricesBlocksAndWindowsRollBackTheEntireChange() throws Exception {
        login(owner);
        var hall = send("POST", VENUES, LAYOUT, 201);
        var initial = send("POST", EVENTS, event(), 201);
        var path = EVENTS + "/" + initial.get("id").asString();
        var input = performance(hall, 0, 20);
        for (var invalid : new String[]{
                input.replace("499900", "0"),
                input.replace("499900", "999.9"),
                input.replace("499900", "\"499900\""),
                input.replace("14:00:00Z", "14:00:00"),
                input.replace("\"sectionPrices\"", "\"version2\":0,\"sectionPrices\"")}) {
            send("POST", path + "/shows", invalid, 400);
        }
        for (var invalid : new String[]{
                input.replace("13:55:00Z", "13:55:01Z"),
                input.replace("16:00:00Z", "14:00:00Z"),
                input.replace("03-01", "03-21"),
                input.replace(hall.at("/sections/0/id").asString(), other.toString()),
                input.replace("[]", "[\"" + other + "\"]")}) {
            send("POST", path + "/shows", invalid, 422);
        }
        assertEquals(initial, send("GET", path, null, 200));
        var show = send("POST", path + "/shows", input, 201);
        var saved = send("GET", path, null, 200);
        var second = send("POST", VENUES, LAYOUT, 201);
        String edit = SHOWS + show.at("/show/id").asString();
        String move = performance(second, 1, 21);
        send("PATCH", edit, move.replace("[]", "[" + hall.at("/sections/0/seats/0/id") + "]"), 422);
        assertEquals(saved, send("GET", path, null, 200));
        var moved = send("PATCH", edit, move, 200);
        assertEquals(second.at("/sections/0/seats/0/id"), moved.at("/show/seats/0/seatId"));
        assertEquals(2, moved.at("/show/seats").size());
    }

    @Test
    void blocksForeignReadsEditsAndShowConfiguration() throws Exception {
        login(owner);
        var hall = send("POST", VENUES, LAYOUT, 201);
        var id = send("POST", EVENTS, event(), 201).get("id").asString();
        var path = EVENTS + "/" + id;
        var show = send("POST", path + "/shows", performance(hall, 0, 20), 201);
        var before = send("GET", path, null, 200);
        secondOrganizer();
        assertEquals(0, send("GET", EVENTS, null, 200).get("items").size());
        send("GET", path, null, 404);
        send("PATCH", path, event().replace("{", "{\"version\":1,"), 404);
        send("POST", path + "/shows", performance(hall, 1, 21), 404);
        send("PATCH", SHOWS + show.at("/show/id").asString(), performance(hall, 1, 21), 404);
        var own = send("POST", EVENTS, event().replace(owner.toString(), other.toString()), 201);
        send("POST", EVENTS + "/" + own.get("id").asString() + "/shows", performance(hall, 0, 21), 404);
        login(owner);
        assertEquals(before, send("GET", path, null, 200));
    }

    @Test
    void protectsDraftFieldsVersionsAndFrozenRecords() throws Exception {
        login(owner);
        var hall = send("POST", VENUES, LAYOUT, 201);
        send("POST", EVENTS, event().replace("{", "{\"status\":\"APPROVED\","), 400);
        send("POST", EVENTS, event().replace("CONCERT", "OTHER"), 400);
        var draft = send("POST", EVENTS, event(), 201);
        send("POST", EVENTS, event(), 409);
        var path = EVENTS + "/" + draft.get("id").asString();
        send("PATCH", path, event(), 400);
        var change = event().replace("{", "{\"version\":0,").replace("concert", "performance");
        var edited = send("PATCH", path, change, 200);
        assertEquals(1, edited.get("version").asInt());
        assertEquals("Test performance", edited.get("title").asString());
        send("PATCH", path, change, 409);
        var show = send("POST", path + "/shows", performance(hall, 1, 20), 201);
        db.update("UPDATE events SET status = 'REVIEW' WHERE organizer_id = ?", owner);
        send("PATCH", path, change.replace("\"version\":0", "\"version\":2"), 409);
        send("POST", path + "/shows", performance(hall, 2, 21), 409);
        send("PATCH", SHOWS + show.at("/show/id").asString(), performance(hall, 2, 21), 409);
        assertEquals(2, send("GET", path, null, 200).get("version").asInt());
    }

    @Test
    void rejectsOverlapsInOneDraftAndAgainstPublishedPerformances() throws Exception {
        login(owner);
        var hall = send("POST", VENUES, LAYOUT, 201);
        var path = EVENTS + "/" + send("POST", EVENTS, event(), 201).get("id").asString();
        var show = send("POST", path + "/shows", performance(hall, 0, 20), 201);
        send("POST", path + "/shows", performance(hall, 1, 20), 409);
        var next = send("POST", EVENTS, event().replace(owner.toString(), other.toString()), 201);
        var nextPath = EVENTS + "/" + next.get("id").asString() + "/shows";
        db.update("UPDATE shows SET status = 'PUBLISHED' WHERE id = ?", UUID.fromString(show.at("/show/id").asString()));
        send("PATCH", SHOWS + show.at("/show/id").asString(), performance(hall, 1, 21), 409);
        send("POST", nextPath, performance(hall, 0, 20), 409);
        var adjacent = performance(hall, 0, 20).replace("16:00:00Z", "18:00:00Z").replace("14:00:00Z", "16:00:00Z");
        send("POST", nextPath, adjacent, 201);
    }

    @Test
    void concurrentEditsFromOneVersionHaveExactlyOneWinner() throws Exception {
        login(owner);
        var draft = send("POST", EVENTS, event(), 201);
        var id = UUID.fromString(draft.get("id").asString());
        var gate = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> rename(id, "Matinee", gate));
            var second = executor.submit(() -> rename(id, "Evening", gate));
            assertEquals(Set.of("SAVED", "STALE_VERSION"),
                    Set.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)));
        }
        var result = send("GET", EVENTS + "/" + id, null, 200);
        assertEquals(1, result.get("version").asLong());
        assertTrue(Set.of("Matinee", "Evening").contains(result.get("title").asString()));
    }

    private String rename(UUID id, String title, CyclicBarrier gate) throws Exception {
        var body = event().replace("{", "{\"version\":0,").replace("Test concert", title);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + EVENTS + "/" + id))
                .header("Origin", "http://127.0.0.1:5173").header("Content-Type", "application/json")
                .header("X-CSRF-TOKEN", csrf).timeout(java.time.Duration.ofSeconds(8))
                .method("PATCH", HttpRequest.BodyPublishers.ofString(body)).build();
        gate.await(5, TimeUnit.SECONDS);
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 200) return "SAVED";
        assertEquals(409, response.statusCode());
        return json.readTree(response.body()).get("code").asString();
    }

    @Test
    void separateDatabaseTransactionsCannotPublishClashingShows() throws Exception {
        login(owner);
        var hall = send("POST", VENUES, LAYOUT, 201);
        var first = send("POST", EVENTS, event(), 201);
        var second = send("POST", EVENTS, event().replace(owner.toString(), other.toString()), 201);
        var input = performance(hall, 0, 20);
        var a = send("POST", EVENTS + "/" + first.get("id").asString() + "/shows", input, 201);
        var b = send("POST", EVENTS + "/" + second.get("id").asString() + "/shows", input, 201);
        var gate = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = executor.submit(() -> publishFixture(a, gate));
            var two = executor.submit(() -> publishFixture(b, gate));
            assertEquals(Set.of("PUBLISHED", "23P01"),
                    Set.of(one.get(10, TimeUnit.SECONDS), two.get(10, TimeUnit.SECONDS)));
        }
        assertEquals(1, db.queryForObject("""
                SELECT count(*) FROM shows WHERE venue_id = ? AND status = 'PUBLISHED'
                """, Integer.class, UUID.fromString(hall.get("id").asString())));
    }

    // Exercise the schema with two physical connections. No admin approval endpoint is involved.
    private String publishFixture(JsonNode data, CyclicBarrier gate) throws Exception {
        try (var connection = pool.getConnection()) {
            connection.setAutoCommit(false);
            try (var lock = connection.prepareStatement("SELECT id FROM venues WHERE id = ? FOR UPDATE");
                 var publish = connection.prepareStatement("UPDATE shows SET status = 'PUBLISHED' WHERE id = ?")) {
                lock.setQueryTimeout(4);
                publish.setQueryTimeout(4);
                lock.setObject(1, UUID.fromString(data.at("/show/venueId").asString()));
                publish.setObject(1, UUID.fromString(data.at("/show/id").asString()));
                gate.await(5, TimeUnit.SECONDS);
                try (var venue = lock.executeQuery()) {
                    assertTrue(venue.next());
                }
                assertEquals(1, publish.executeUpdate());
                connection.commit();
                return "PUBLISHED";
            } catch (java.sql.SQLException failure) {
                connection.rollback();
                return failure.getSQLState();
            }
        }
    }

    @Test
    void rejectsMissingSectionsDuplicatePricesAndDuplicateBlockIds() throws Exception {
        login(owner);
        var hall = send("POST", VENUES, LAYOUT, 201);
        String path = EVENTS + "/" + send("POST", EVENTS, event(), 201).get("id").asString();
        String valid = performance(hall, 0, 20);
        String price = json.readTree(valid).at("/sectionPrices/0").toString();
        var seat = hall.at("/sections/0/seats/1/id");
        send("POST", path + "/shows", valid.replace(price, ""), 400);
        send("POST", path + "/shows", valid.replace(price, price + "," + price), 422);
        send("POST", path + "/shows", valid.replace("[]", "[" + seat + "," + seat + "]"), 422);
        var event = send("GET", path, null, 200);
        assertTrue(event.get("shows").isEmpty());
        assertEquals(0, event.get("version").asInt());
    }

    @Test
    void refusesInvalidCalendarAndClockValuesInsteadOfNormalizingThem() throws Exception {
        login(owner);
        var hall = send("POST", VENUES, LAYOUT, 201);
        var path = EVENTS + "/" + send("POST", EVENTS, event(), 201).get("id").asString() + "/shows";
        var input = performance(hall, 0, 20);
        send("POST", path, input.replace("03-20T16", "02-30T16"), 400);
        send("POST", path, input.replace("16:00:00Z", "24:00:00Z"), 400);
    }
}
