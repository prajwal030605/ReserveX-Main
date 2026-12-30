package com.reservex.reservation;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "reservex.login.ip-limit=2000")
@ActiveProfiles("local")
public abstract class HoldHttpFixture {
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final AtomicInteger DAYS = new AtomicInteger(30);
    private static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @Container
    protected static final PostgreSQLContainer POSTGRES = postgres();

    private static PostgreSQLContainer postgres() {
        var container = new PostgreSQLContainer("postgres:17.12-alpine")
                .withDatabaseName("reservex_race").withPassword(UUID.randomUUID().toString())
                .withLabel("reservex.test", "holds");
        if (Boolean.getBoolean("reservex.test.colima")) {
            // A separate loopback forward can keep the development preview online during integration tests.
            int port = Integer.getInteger("reservex.test.port", 15432);
            container.setPortBindings(List.of("127.0.0.1:" + port + ":5432"));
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
        String key = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        registry.add("reservex.tickets.signing-key", () -> key);
    }

    @Autowired protected JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired PasswordEncoder encoder;
    @Autowired TransactionTemplate transaction;
    @LocalServerPort int port;

    protected final UUID show = UUID.randomUUID();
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

    protected UUID seat(String label) {
        return offer(show, label);
    }

    // Backdate the start, keeping the real five-minute database constraint intact.
    protected UUID timedHold(Session user, int remainingMillis, UUID... offers) {
        return transaction.execute(tx -> {
            long total = 0;
            for (var offer : offers) {
                total += db.queryForObject("SELECT price_paise FROM show_seats WHERE id = ?", Long.class, offer);
            }
            var id = db.queryForObject("""
                    INSERT INTO orders (customer_id, show_id, total_paise, created_at, expires_at)
                    SELECT ?, ?, ?, deadline - interval '5 minutes', deadline
                    FROM (SELECT now() + ? * interval '1 millisecond' AS deadline) timing RETURNING id
                    """, UUID.class, user.user(), show, total, remainingMillis);
            for (var offer : offers) {
                db.update("""
                        INSERT INTO order_seats (order_id, show_id, show_seat_id, price_paise,
                            seat_label, section_name, created_at)
                        SELECT o.id, o.show_id, ss.id, ss.price_paise, s.label, sec.name, o.created_at
                        FROM orders o JOIN show_seats ss ON ss.show_id = o.show_id JOIN seats s ON ss.seat_id = s.id
                        JOIN sections sec ON sec.id = s.section_id WHERE o.id = ? AND ss.id = ?
                        """, id, offer);
            }
            return id;
        });
    }

    protected String status(UUID id) {
        return db.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, id);
    }

    protected int live(UUID offer) {
        return db.queryForObject("SELECT count(*) FROM order_seats WHERE show_seat_id = ? AND released_at IS NULL",
                Integer.class, offer);
    }

    int expiredEvents(UUID id) {
        return db.queryForObject("""
                SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND topic = 'HOLD_EXPIRED'
                """, Integer.class, id);
    }

    protected static List<Reply> race(List<Callable<Reply>> actions, Runnable afterStart) throws Exception {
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

    protected Connection block(UUID offer) throws Exception {
        var gate = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        gate.setAutoCommit(false);
        try (var lock = gate.prepareStatement("SELECT id FROM reservex.show_seats WHERE id = ? FOR UPDATE")) {
            lock.setObject(1, offer);
            assertTrue(lock.executeQuery().next());
        }
        return gate;
    }

    protected void unlock(Connection gate) {
        try {
            gate.commit();
        } catch (SQLException ex) {
            throw new AssertionError(ex);
        }
    }

    protected void waitForLocks(Connection gate, int expected) {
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

    public record Session(UUID user, String cookie, String token) {}
    public record Reply(int status, JsonNode body, String cookie) {
        public JsonNode expect(int expected) {
            assertEquals(expected, status, () -> "Response code " + body.path("code").asString(""));
            return body;
        }
    }

    protected Session buyer() throws Exception {
        UUID id = UUID.randomUUID();
        String email = id + "@example.test";
        db.update("INSERT INTO users (id, email, display_name, password_hash) VALUES (?, ?, 'Buyer', ?)", id, email, hash);
        db.update("INSERT INTO user_roles (user_id, role) VALUES (?, 'CUSTOMER')", id);
        return login(id, email);
    }

    protected Session login(UUID user, String email) throws Exception {
        var first = send(null, "GET", "/auth/csrf", null, null);
        var guest = new Session(user, first.cookie(), first.expect(200).get("token").asString());
        var signedIn = send(guest, "POST", "/auth/login", Map.of("email", email, "password", PASSWORD), null);
        assertEquals(user.toString(), signedIn.expect(200).get("id").asString());
        var session = new Session(user, signedIn.cookie(), null);
        var token = send(session, "GET", "/auth/csrf", null, null).expect(200).get("token").asString();
        return new Session(user, signedIn.cookie(), token);
    }

    protected Reply hold(Session session, String key, UUID... seats) throws Exception {
        return send(session, "POST", "/reservations", Map.of("showId", show, "showSeatIds", seats), key);
    }

    protected Reply send(Session session, String method, String path, Object body, String key) throws Exception {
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
        var response = json.readTree(result.body().isEmpty() ? "{}" : result.body());
        if (result.statusCode() == 202 && path.equals("/payments")) {
            assertEquals("/api/v1/payments/" + response.get("paymentId").asString(),
                    result.headers().firstValue("Location").orElseThrow());
        }
        return new Reply(result.statusCode(), response, cookie);
    }
}
