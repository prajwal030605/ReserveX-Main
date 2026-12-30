package com.reservex.catalog;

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

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@Transactional
class CatalogSchemaTests {
    @Autowired JdbcTemplate db;
    private UUID owner;
    private UUID hall;
    private UUID section;
    private UUID a5;

    @BeforeEach
    void fixture() {
        assertEquals("reservex_test", db.queryForObject("SELECT current_database()", String.class));
        owner = id("INSERT INTO users (email, display_name, password_hash) VALUES (?, 'Test', 'unused') RETURNING id",
                UUID.randomUUID() + "@example.test");
        db.update("INSERT INTO user_roles (user_id, role) VALUES (?, 'ORGANIZER')", owner);
        hall = venue();
        section = section(hall, "Platinum");
        a5 = seat(hall, section);
    }

    private UUID id(String sql, Object... args) {
        return db.queryForObject(sql, UUID.class, args);
    }

    private UUID venue() {
        return id("""
                INSERT INTO venues (owner_id, name, address, city, timezone)
                VALUES (?, 'Test Hall', 'Test Street', 'Delhi', 'Asia/Kolkata') RETURNING id
                """, owner);
    }

    private UUID section(UUID venue, String name) {
        return id("INSERT INTO sections (venue_id, name, display_order) VALUES (?, ?, 1) RETURNING id", venue, name);
    }

    private UUID seat(UUID venue, UUID area) {
        return id("""
                INSERT INTO seats (venue_id, section_id, row_label, seat_no, label, x, y, segment, accessible)
                VALUES (?, ?, 'A', 5, 'A5', 5, 1, 1, false) RETURNING id
                """, venue, area);
    }

    private void rejected(String state, Runnable action) {
        var failure = assertThrows(DataIntegrityViolationException.class, action::run);
        assertEquals(state, assertInstanceOf(SQLException.class, failure.getMostSpecificCause()).getSQLState());
    }

    @Test
    void rejectsDuplicateLabelsEvenInDifferentSections() {
        var other = section(hall, "Gold");
        rejected("23505", () -> seat(hall, other));
    }

    @Test
    void rejectsTwoSeatsAtOnePosition() {
        rejected("23505", () -> db.update("""
                INSERT INTO seats (venue_id, section_id, row_label, seat_no, label, x, y, segment, accessible)
                VALUES (?, ?, 'B', 1, 'B1', 5, 1, 2, false)
                """, hall, section));
    }

    @Test
    void rejectsSectionFromAnotherVenue() {
        var other = venue();
        var emptyArea = section(hall, "Gold");
        rejected("23503", () -> seat(other, emptyArea));
    }

    private UUID event() {
        return id("""
                INSERT INTO events (organizer_id, title, slug, category, description)
                VALUES (?, 'Test show', ?, 'CONCERT', 'For a test') RETURNING id
                """, owner, UUID.randomUUID().toString());
    }

    @Test
    void requiresReasonForRejection() {
        var event = event();
        rejected("23514", () -> db.update("UPDATE events SET status = 'REJECTED' WHERE id = ?", event));
    }

    private UUID show(UUID venue, int hour, String status) {
        return id("""
                INSERT INTO shows (event_id, venue_id, starts_at, ends_at, sales_open_at, sales_close_at, status)
                SELECT ?, ?, t, t + interval '2 hours', t - interval '7 days', t - interval '5 minutes', ?
                FROM (SELECT timestamptz '2027-03-20 00:00:00Z' + ? * interval '1 hour' AS t) timing
                RETURNING id
                """, event(), venue, status, hour);
    }

    private UUID inventory(UUID show, UUID venue, UUID seat, long price) {
        return id("""
                INSERT INTO show_seats (show_id, venue_id, seat_id, price_paise, blocked)
                VALUES (?, ?, ?, ?, false) RETURNING id
                """, show, venue, seat, price);
    }

    @Test
    void onePhysicalA5HasIndependentPricesAndBlocksPerShow() {
        UUID first = inventory(show(hall, 14, "DRAFT"), hall, a5, 499900);
        UUID second = inventory(show(hall, 38, "DRAFT"), hall, a5, 499900);
        assertNotEquals(first, second);
        assertEquals(1, db.update("UPDATE show_seats SET blocked = true, price_paise = 300000 WHERE id = ?", first));
        assertEquals(1, db.queryForObject("""
                SELECT count(*) FROM show_seats WHERE id = ? AND seat_id = ? AND NOT blocked AND price_paise = 499900
                """, Integer.class, second, a5));
    }

    @Test
    void rejectsTwoPricesForOneSeatOnOneShow() {
        UUID show = show(hall, 14, "DRAFT");
        inventory(show, hall, a5, 499900);
        rejected("23505", () -> inventory(show, hall, a5, 100));
    }

    @Test
    void rejectsInventoryWithForeignSeat() {
        var other = venue();
        var performance = show(other, 14, "DRAFT");
        rejected("23503", () -> inventory(performance, other, a5, 499900));
    }

    @Test
    void rejectsInventoryWithForeignShow() {
        var performance = show(venue(), 14, "DRAFT");
        rejected("23503", () -> inventory(performance, hall, a5, 499900));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void enforcesPositivePaise(long price) {
        var show = show(hall, 14, "DRAFT");
        rejected("23514", () -> inventory(show, hall, a5, price));
    }

    @ParameterizedTest
    @ValueSource(strings = {"sales_open_at = sales_close_at", "sales_close_at = starts_at - interval '299 seconds'",
            "ends_at = starts_at", "ends_at = starts_at - interval '1 hour'"})
    void rejectsInvalidWindow(String change) {
        var show = show(hall, 14, "DRAFT");
        rejected("23514", () -> db.update("UPDATE shows SET " + change + " WHERE id = ?", show));
    }

    @Test
    void publishedTimesCanTouchButCannotOverlapAtTheSameVenue() {
        show(hall, 14, "PUBLISHED");
        show(hall, 16, "PUBLISHED");
        show(venue(), 14, "PUBLISHED");
        var draft = show(hall, 15, "DRAFT");
        rejected("23P01", () -> db.update("UPDATE shows SET status = 'PUBLISHED' WHERE id = ?", draft));
    }
}
