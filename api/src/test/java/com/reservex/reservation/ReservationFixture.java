package com.reservex.reservation;

import java.sql.SQLException;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
abstract class ReservationFixture {
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate transaction;

    final UUID organizer = UUID.randomUUID();
    final UUID alice = UUID.randomUUID();
    final UUID bob = UUID.randomUUID();
    final UUID hall = UUID.randomUUID();
    final UUID event = UUID.randomUUID();
    final UUID seat = UUID.randomUUID();
    final UUID tonight = UUID.randomUUID();
    final UUID tomorrow = UUID.randomUUID();
    UUID a5;
    UUID nextA5;

    @BeforeEach
    void fixture() {
        assertEquals("reservex_test", db.queryForObject("SELECT current_database()", String.class));
        assertEquals("reservex_app", db.queryForObject("SELECT current_user", String.class));
        // Joins the rollback-only test transaction except when two independent writers need committed parents.
        transaction.executeWithoutResult(tx -> {
            for (UUID id : new UUID[]{organizer, alice, bob}) {
                db.update("INSERT INTO users (id, email, display_name, password_hash) VALUES (?, ?, 'Test', 'unused')",
                        id, id + "@example.test");
                db.update("INSERT INTO user_roles (user_id, role) VALUES (?, ?)", id,
                        id.equals(organizer) ? "ORGANIZER" : "CUSTOMER");
            }
            db.update("""
                    INSERT INTO venues (id, owner_id, name, address, city, timezone)
                    VALUES (?, ?, 'Test hall', 'Test street', 'Delhi', 'Asia/Kolkata')
                    """, hall, organizer);
            var section = db.queryForObject("""
                    INSERT INTO sections (venue_id, name, display_order) VALUES (?, 'Platinum', 1) RETURNING id
                    """, UUID.class, hall);
            db.update("""
                    INSERT INTO seats (id, venue_id, section_id, row_label, seat_no, label, x, y, segment, accessible)
                    VALUES (?, ?, ?, 'A', 5, 'A5', 5, 1, 1, false)
                    """, seat, hall, section);
            db.update("""
                    INSERT INTO events (id, organizer_id, title, slug, category, description, status)
                    VALUES (?, ?, 'Test concert', ?, 'CONCERT', 'Two nights', 'APPROVED')
                    """, event, organizer, event.toString());
            a5 = performance(tonight, 1);
            nextA5 = performance(tomorrow, 2);
        });
    }

    private UUID performance(UUID show, int days) {
        db.update("""
                INSERT INTO shows (id, event_id, venue_id, starts_at, ends_at, sales_open_at, sales_close_at, status)
                SELECT ?, ?, ?, t, t + interval '2 hours', now(), t - interval '5 minutes', 'PUBLISHED'
                FROM (SELECT now() + ? * interval '1 day' AS t) timing
                """, show, event, hall, days);
        return db.queryForObject("""
                INSERT INTO show_seats (show_id, venue_id, seat_id, price_paise, blocked)
                VALUES (?, ?, ?, 499900, false) RETURNING id
                """, UUID.class, show, hall, seat);
    }

    UUID hold(UUID buyer, UUID show) {
        return db.queryForObject("""
                INSERT INTO orders (customer_id, show_id, total_paise) VALUES (?, ?, 499900) RETURNING id
                """, UUID.class, buyer, show);
    }

    UUID allocate(UUID order, UUID show, UUID offer) {
        return db.queryForObject("""
                INSERT INTO order_seats (order_id, show_id, show_seat_id, price_paise, seat_label, section_name)
                VALUES (?, ?, ?, 499900, 'A5', 'Platinum') RETURNING id
                """, UUID.class, order, show, offer);
    }

    static void rejected(String state, Runnable action) {
        var failure = assertThrows(DataAccessException.class, action::run);
        assertEquals(state, assertInstanceOf(SQLException.class, failure.getMostSpecificCause()).getSQLState());
    }
}
