package com.reservex.account;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.servlet.session.cookie.name=RESERVEX_DEMO_SESSION")
@ActiveProfiles("test")
class AccountHttpTests {
    private static final String ORIGIN = "http://127.0.0.1:5173";
    private static final String REGISTER = "/auth/register";
    private static final String LOGIN = "/auth/login";
    private static final String LOGOUT = "/auth/logout";

    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired PasswordEncoder encoder;
    @Value("${spring.datasource.url}") String url;
    @Value("${spring.flyway.user}") String migrator;
    @Value("${spring.flyway.password}") String migrationPassword;

    private final HttpClient client = HttpClient.newHttpClient();
    private final String email = UUID.randomUUID() + "@example.test";
    private final String password = UUID.randomUUID().toString();
    private String cookie;
    private String token;
    private String origin = ORIGIN;

    @BeforeEach
    void requireTestDatabase() {
        assertEquals("reservex_test", db.queryForObject("SELECT current_database()", String.class));
    }

    @AfterEach
    void cleanOnlyThisFixture() throws Exception {
        client.close();
        // HTTP requests commit in their own transactions. The app role cannot delete users.
        try (var connection = DriverManager.getConnection(url, migrator, migrationPassword)) {
            assertEquals("reservex_test", connection.getCatalog());
            connection.setAutoCommit(false);
            try (var roles = connection.prepareStatement(
                    "DELETE FROM user_roles WHERE user_id IN (SELECT id FROM users WHERE email = ?)");
                 var user = connection.prepareStatement("DELETE FROM users WHERE email = ?")) {
                roles.setString(1, email);
                roles.executeUpdate();
                user.setString(1, email);
                user.executeUpdate();
                connection.commit();
            }
        }
    }

    private HttpResponse<String> send(String path, Object payload, int expected) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path));
        if (cookie != null) request.header("Cookie", cookie);
        if (payload != null) {
            if (origin != null) request.header("Origin", origin);
            if (token != null) request.header("X-CSRF-TOKEN", token);
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        }
        var result = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, result.statusCode(), path);
        assertTrue(result.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertFalse(result.body().contains(password));
        result.headers().firstValue("Set-Cookie").ifPresent(value -> cookie = value.split(";")[0]);
        return result;
    }

    private void error(String path, Object input, int status, String code) throws Exception {
        var response = send(path, input, status);
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/problem+json"));
        JsonNode problem = json.readTree(response.body());
        assertEquals(code, problem.get("code").asString());
        assertEquals(status, problem.get("status").asInt());
        assertTrue(problem.has("requestId"));
        assertEquals(5, problem.size());
    }

    private void csrf() throws Exception {
        var result = send("/auth/csrf", null, 200);
        var body = json.readTree(result.body());
        assertEquals("X-CSRF-TOKEN", body.get("headerName").asString());
        token = body.get("token").asString();
        assertFalse(token.isBlank());
    }

    private Map<String, String> registration() {
        return Map.of("email", email.toUpperCase(Locale.ROOT), "password", password, "displayName", "  Alex Demo  ");
    }

    private Map<String, String> credentials() {
        return Map.of("email", email, "password", password);
    }

    private void register() throws Exception {
        csrf();
        send(REGISTER, registration(), 201);
    }

    private void signIn() throws Exception {
        register();
        send(LOGIN, credentials(), 200);
        csrf();
    }

    @Test
    void anonymousAccountRequiresSignIn() throws Exception {
        error("/me", null, 401, "SIGN_IN_REQUIRED");
        csrf();
        error(LOGOUT, Map.of(), 401, "SIGN_IN_REQUIRED");
    }

    @Test
    void requiresBothCsrfAndAnAllowedOriginForWrites() throws Exception {
        error(REGISTER, registration(), 403, "INVALID_CSRF");
        csrf();
        origin = "https://example.invalid";
        error(LOGIN, credentials(), 403, "INVALID_ORIGIN");
        origin = null;
        error(REGISTER, registration(), 403, "INVALID_ORIGIN");
        origin = ORIGIN;
        token = "invalid";
        error(LOGIN, credentials(), 403, "INVALID_CSRF");
    }

    @Test
    void rejectsWritesToTheHealthEndpointEvenWithValidCsrf() throws Exception {
        csrf();
        send("/health", Map.of(), 405);
    }

    @Test
    void registrationRejectsPrivilegesInvalidFieldsAndDemoEmails() throws Exception {
        csrf();
        var fields = new HashMap<>(registration());
        fields.put("roles", "ADMIN");
        error(REGISTER, fields, 400, "INVALID_INPUT");
        fields.remove("roles");
        fields.put("role", "ORGANIZER");
        error(REGISTER, fields, 400, "INVALID_INPUT");
        fields.remove("role");
        fields.put("email", "admin@demo.reservex.test");
        error(REGISTER, fields, 400, "RESERVED_EMAIL");
        fields.put("email", "broken");
        error(REGISTER, fields, 400, "INVALID_INPUT");
        fields.put("email", email);
        fields.put("password", "short");
        error(REGISTER, fields, 400, "INVALID_INPUT");
        fields.put("password", password);
        fields.put("displayName", "   ");
        error(REGISTER, fields, 400, "INVALID_INPUT");
    }

    @Test
    void registersOnlyOneNormalizedCustomerWithAnEncodedPassword() throws Exception {
        register();
        error(REGISTER, registration(), 409, "EMAIL_IN_USE");
        error("/me", null, 401, "SIGN_IN_REQUIRED");
        String hash = db.queryForObject("SELECT password_hash FROM users WHERE email = ?", String.class, email);
        assertTrue(encoder.matches(password, hash));
        var body = json.readTree(send(LOGIN, credentials(), 200).body());
        assertEquals(4, body.size());
        assertEquals(email, body.get("email").asString());
        assertEquals("Alex Demo", body.get("displayName").asString());
        assertEquals(json.readTree("[\"CUSTOMER\"]"), body.get("roles"));
        assertTrue(db.queryForObject("SELECT last_login_at IS NOT NULL FROM users WHERE email = ?", Boolean.class, email));
    }

    @Test
    void rotatesSessionAndCsrfThenInvalidatesLogoutAndOldCookie() throws Exception {
        register();
        String anonymous = cookie;
        var login = send(LOGIN, credentials(), 200);
        String authenticated = cookie;
        assertTrue(authenticated.startsWith("RESERVEX_DEMO_SESSION="));
        assertFalse(anonymous.equals(authenticated));
        String attrs = login.headers().firstValue("Set-Cookie").orElseThrow().toLowerCase(Locale.ROOT);
        assertTrue(attrs.contains("httponly") && attrs.contains("samesite=lax") && !attrs.contains("domain="));
        cookie = anonymous;
        error("/me", null, 401, "SIGN_IN_REQUIRED");
        cookie = authenticated;
        error(LOGOUT, Map.of(), 403, "INVALID_CSRF");
        csrf();
        send("/me", null, 200);
        var cleared = send(LOGOUT, Map.of(), 204).headers().allValues("Set-Cookie");
        // Tomcat may use an expiry date in the past instead of an explicit zero lifetime.
        assertTrue(cleared.stream().anyMatch(c -> c.startsWith("RESERVEX_DEMO_SESSION=")
                && (c.contains("Max-Age=0") || c.contains(" 1970 "))));
        assertFalse(cleared.stream().anyMatch(c -> c.startsWith("JSESSIONID=")));
        cookie = authenticated;
        error("/me", null, 401, "SIGN_IN_REQUIRED");
        error(LOGIN, credentials(), 403, "INVALID_CSRF");
    }

    @Test
    void readsOnlySessionOwnerAndRechecksWorkspaceMembership() throws Exception {
        signIn();
        var own = json.readTree(send("/me?userId=" + UUID.randomUUID(), null, 200).body());
        assertEquals(email, own.get("email").asString());
        send("/me?workspace=CUSTOMER", null, 200);
        error("/me?workspace=ADMIN", null, 403, "WORKSPACE_FORBIDDEN");
        error("/me?workspace=ORGANIZER", null, 403, "WORKSPACE_FORBIDDEN");
        db.update("INSERT INTO user_roles (user_id, role) SELECT id, 'ORGANIZER' FROM users WHERE email = ?", email);
        send("/me?workspace=ORGANIZER", null, 200);
        error("/me?workspace=ADMIN", null, 403, "WORKSPACE_FORBIDDEN");
    }

    @Test
    void suspendedAccountLosesAccessAndCannotSignInAgain() throws Exception {
        signIn();
        db.update("UPDATE users SET status = 'SUSPENDED' WHERE email = ?", email);
        error("/me", null, 403, "ACCOUNT_INACTIVE");
        error("/me", null, 401, "SIGN_IN_REQUIRED");
        csrf();
        error(LOGIN, credentials(), 401, "BAD_CREDENTIALS");
    }

    @Test
    void refusesBadPasswordsAndThrottlesRepeatedAttempts() throws Exception {
        register();
        var wrong = Map.of("email", email, "password", UUID.randomUUID().toString());
        for (int attempt = 0; attempt < 5; attempt++) error(LOGIN, wrong, 401, "BAD_CREDENTIALS");
        var limited = send(LOGIN, credentials(), 429);
        assertEquals("60", limited.headers().firstValue("Retry-After").orElseThrow());
        error("/me", null, 401, "SIGN_IN_REQUIRED");
    }
}
