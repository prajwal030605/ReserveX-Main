package com.reservex.reservation;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "reservex.login.ip-limit=2000")
@ActiveProfiles("local")
abstract class HoldHttpFixture {
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final AtomicInteger DAYS = new AtomicInteger(30);
    private static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @Container
    static final PostgreSQLContainer POSTGRES = postgres();

    private static PostgreSQLContainer postgres() {
        var container = new PostgreSQLContainer("postgres:17.12-alpine")
                .withDatabaseName("reservex_race").withPassword(UUID.randomUUID().toString())
                .withLabel("reservex.test", "holds");
        if (Boolean.getBoolean("reservex.test.colima")) {
            container.setPortBindings(List.of("127.0.0.1:15432:5432"));
        }
        return container;
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        // Only the container bootstrap uses the superuser. Run Flyway and the API with their usual roles.
        String app = UUID.randomUUID().toString();
        String migrator = UUID.randomUUID().toString();
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(), POSTGRES.getPassword()); var sql = connection.createStatement()) {
            assertEquals("reservex_race", connection.getCatalog());
            sql.execute("CREATE ROLE reservex_app LOGIN PASSWORD '" + app + "'");
            sql.execute("CREATE ROLE reservex_migrator LOGIN PASSWORD '" + migrator + "'");
            sql.execute("GRANT CREATE ON DATABASE reservex_race TO reservex_migrator");
        }
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.hikari.schema", () -> "reservex");
        registry.add("spring.datasource.password", () -> app);
        registry.add("spring.flyway.password", () -> migrator);
        registry.add("reservex.demo.password", () -> PASSWORD);
    }

    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired PasswordEncoder encoder;
    @LocalServerPort int port;

    final UUID show = UUID.randomUUID();
    UUID otherShow;
    String hash;

    @BeforeEach
    void separatePerformance() {
        assertEquals("reservex_race", db.queryForObject("SELECT current_database()", String.class));
        assertEquals("reservex_app", db.queryForObject("SELECT current_user", String.class));
        hash = encoder.encode(PASSWORD);
        otherShow = db.queryForObject("""
                SELECT h.id FROM shows h JOIN events e ON h.event_id = e.id
                WHERE e.slug = 'midnight-frequencies' ORDER BY h.starts_at LIMIT 1
                """, UUID.class);
        db.update("""
                INSERT INTO shows (id, event_id, venue_id, starts_at, ends_at, sales_open_at, sales_close_at, status)
                SELECT ?, event_id, venue_id, t, t + interval '2 hours', now(), t - interval '5 minutes', 'PUBLISHED'
                FROM shows CROSS JOIN (SELECT now() + ? * interval '1 day' AS t) timing WHERE id = ?
                """, show, DAYS.incrementAndGet(), otherShow);
        db.update("""
                INSERT INTO show_seats (show_id, venue_id, seat_id, price_paise, blocked)
                SELECT ?, venue_id, seat_id, price_paise, blocked FROM show_seats WHERE show_id = ?
                """, show, otherShow);
    }

    UUID offer(UUID performance, String label) {
        return db.queryForObject("""
                SELECT ss.id FROM show_seats ss JOIN seats s ON ss.seat_id = s.id
                WHERE ss.show_id = ? AND s.label = ?
                """, UUID.class, performance, label);
    }

    UUID seat(String label) {
        return offer(show, label);
    }

    record Session(UUID user, String cookie, String token) {}
    record Reply(int status, JsonNode body, String cookie) {
        JsonNode expect(int expected) {
            assertEquals(expected, status, () -> "Response code " + body.path("code").asString(""));
            return body;
        }
    }

    Session buyer() throws Exception {
        UUID id = UUID.randomUUID();
        String email = id + "@example.test";
        db.update("INSERT INTO users (id, email, display_name, password_hash) VALUES (?, ?, 'Buyer', ?)", id, email, hash);
        db.update("INSERT INTO user_roles (user_id, role) VALUES (?, 'CUSTOMER')", id);
        return login(id, email);
    }

    Session login(UUID user, String email) throws Exception {
        var first = send(null, "GET", "/auth/csrf", null, null);
        var guest = new Session(user, first.cookie(), first.expect(200).get("token").asString());
        var signedIn = send(guest, "POST", "/auth/login", Map.of("email", email, "password", PASSWORD), null);
        assertEquals(user.toString(), signedIn.expect(200).get("id").asString());
        var session = new Session(user, signedIn.cookie(), null);
        var token = send(session, "GET", "/auth/csrf", null, null).expect(200).get("token").asString();
        return new Session(user, signedIn.cookie(), token);
    }

    Reply hold(Session session, String key, UUID... seats) throws Exception {
        return send(session, "POST", "/reservations", Map.of("showId", show, "showSeatIds", seats), key);
    }

    Reply send(Session session, String method, String path, Object body, String key) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                .timeout(Duration.ofSeconds(15)).header("Origin", "http://127.0.0.1:5173");
        if (session != null) {
            request.header("Cookie", session.cookie());
            if (session.token() != null) request.header("X-CSRF-TOKEN", session.token());
        }
        if (key != null) request.header("Idempotency-Key", key);
        if (body != null) request.header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        var result = CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(result.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertFalse(result.body().contains(PASSWORD));
        if (result.statusCode() == 429 || result.statusCode() == 503) {
            assertTrue(result.headers().firstValueAsLong("Retry-After").orElse(0) > 0);
        }
        var cookie = result.headers().firstValue("Set-Cookie").orElse("").split(";")[0];
        return new Reply(result.statusCode(), json.readTree(result.body().isEmpty() ? "{}" : result.body()), cookie);
    }
}
