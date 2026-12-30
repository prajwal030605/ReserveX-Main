package com.reservex;

import java.sql.SQLException;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@Transactional
class IdentitySchemaTests {

    private static final String INSERT_USER = """
            INSERT INTO users (id, email, display_name, password_hash)
            VALUES (?, ?, 'Test Customer', 'unused-test-value')
            """;
    private static final String ADD_ROLE = "INSERT INTO user_roles (user_id, role) VALUES (?, ?)";

    @Autowired
    JdbcTemplate jdbc;

    private final UUID customer = UUID.randomUUID();

    @BeforeEach
    void createCustomerInTestDatabase() {
        assertEquals("reservex_test", jdbc.queryForObject("SELECT current_database()", String.class));
        assertEquals("reservex_app", jdbc.queryForObject("SELECT current_user", String.class));
        jdbc.update(INSERT_USER, customer, "customer@example.test");
    }

    @Test
    void storesAnActiveUserWithDistinctRoles() {
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM users WHERE id = ? AND status = 'ACTIVE'
                AND last_login_at IS NULL AND created_at IS NOT NULL AND updated_at IS NOT NULL
                """, Integer.class, customer));
        jdbc.update(ADD_ROLE, customer, "CUSTOMER");
        jdbc.update(ADD_ROLE, customer, "ORGANIZER");
        jdbc.update(ADD_ROLE, customer, "ADMIN");
        assertEquals(3, jdbc.queryForObject(
                "SELECT count(*) FROM user_roles WHERE user_id = ?", Integer.class, customer));
        assertEquals(1, jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", customer));
    }

    @Test
    void runtimeCannotCreateTablesOrChangeMigrationHistory() {
        assertFalse(jdbc.queryForObject(
                "SELECT has_schema_privilege('reservex', 'CREATE')", Boolean.class));
        assertFalse(jdbc.queryForObject(
                "SELECT has_table_privilege('reservex.flyway_schema_history', 'UPDATE')", Boolean.class));
    }

    @Test
    void triggerFunctionsUseAFixedSearchPathAndCallerPrivileges() {
        assertEquals(7, jdbc.queryForObject("""
                SELECT count(*) FROM pg_proc
                WHERE pronamespace = 'reservex'::regnamespace
                  AND prorettype = 'trigger'::regtype
                  AND NOT prosecdef
                  AND 'search_path=pg_catalog, pg_temp' = ANY(proconfig)
                """, Integer.class));
    }

    @Test
    void rejectsDuplicateEmail() {
        assertRejected("23505", INSERT_USER, UUID.randomUUID(), "customer@example.test");
    }

    @Test
    void allowsTheSameRoleForDifferentUsers() {
        var other = jdbc.queryForObject("""
                INSERT INTO users (email, display_name, password_hash)
                VALUES ('other@example.test', 'Another Customer', 'unused-test-value') RETURNING id
                """, UUID.class);
        jdbc.update(ADD_ROLE, customer, "CUSTOMER");
        assertEquals(1, jdbc.update(ADD_ROLE, other, "CUSTOMER"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Other@example.test", " other@example.test", "other@example.test "})
    void requiresNormalizedEmail(String email) {
        assertRejected("23514", INSERT_USER, UUID.randomUUID(), email);
    }

    @Test
    void requiresEmail() {
        assertRejected("23502", INSERT_USER, UUID.randomUUID(), null);
    }

    @Test
    void rejectsBlankName() {
        assertRejected("23514", "UPDATE users SET display_name = '  ' WHERE id = ?", customer);
    }

    @Test
    void rejectsBlankPasswordHash() {
        assertRejected("23514", "UPDATE users SET password_hash = '' WHERE id = ?", customer);
    }

    @Test
    void rejectsUnknownStatus() {
        assertRejected("23514", "UPDATE users SET status = 'UNKNOWN' WHERE id = ?", customer);
    }

    @Test
    void rejectsUnknownRole() {
        assertRejected("23514", ADD_ROLE, customer, "UNKNOWN");
    }

    @Test
    void rejectsDuplicateRoleForOneUser() {
        jdbc.update(ADD_ROLE, customer, "CUSTOMER");
        assertRejected("23505", ADD_ROLE, customer, "CUSTOMER");
    }

    @Test
    void rejectsRoleWithoutUser() {
        assertRejected("23503", ADD_ROLE, UUID.randomUUID(), "CUSTOMER");
    }

    // Check the PostgreSQL error code so an unrelated SQL failure cannot pass a test.
    private void assertRejected(String sqlState, String sql, Object... args) {
        var failure = assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(sql, args));
        var cause = assertInstanceOf(SQLException.class, failure.getMostSpecificCause());
        assertEquals(sqlState, cause.getSQLState());
    }
}
