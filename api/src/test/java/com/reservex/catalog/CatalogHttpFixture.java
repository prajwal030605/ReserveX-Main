package com.reservex.catalog;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
abstract class CatalogHttpFixture {
    static final String VENUES = "/organizer/venues";
    static final String EVENTS = "/organizer/events";
    static final String SHOWS = "/organizer/shows/";
    static final String LAYOUT = """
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

    final HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
    final UUID owner = UUID.randomUUID();
    final UUID other = UUID.randomUUID();
    final String password = UUID.randomUUID().toString();
    String csrf;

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

    JsonNode send(String method, String path, String body, int status) throws Exception {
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

    void login(UUID user) throws Exception {
        csrf = send("GET", "/auth/csrf", null, 200).get("token").asString();
        send("POST", "/auth/login", """
                {"email":"%s@example.test","password":"%s"}
                """.formatted(user, password), 200);
        csrf = send("GET", "/auth/csrf", null, 200).get("token").asString();
    }

    void secondOrganizer() throws Exception {
        db.update("INSERT INTO user_roles (user_id, role) VALUES (?, 'ORGANIZER')", other);
        login(other);
    }

    String event() {
        return """
                {"title":"Test concert","slug":"%s","category":"CONCERT","description":"Two nights"}
                """.formatted(owner);
    }

    String performance(JsonNode venue, int version, int day) {
        return """
                {"version":%d,"venueId":"%s","startsAt":"2027-03-%02dT14:00:00Z","endsAt":"2027-03-%02dT16:00:00Z",
                 "salesOpenAt":"2027-03-01T14:00:00Z","salesCloseAt":"2027-03-%02dT13:55:00Z",
                 "sectionPrices":[{"sectionId":"%s","pricePaise":499900}],"blockedSeatIds":[]}
                """.formatted(version, venue.get("id").asString(), day, day, day,
                venue.at("/sections/0/id").asString());
    }
}
