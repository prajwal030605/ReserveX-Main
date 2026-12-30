package com.reservex.catalog;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@Transactional
class DemoCatalogTests {
    @Autowired JdbcTemplate db;
    @Autowired Venues venues;
    @Autowired Events events;

    @Test
    void seedsTwoDelhiPerformancesOnceAndPreservesEdits() {
        assertEquals("reservex_test", db.queryForObject("SELECT current_database()", String.class));
        var owner = db.queryForObject("""
                INSERT INTO users (email, display_name, password_hash)
                VALUES ('organizer.one@demo.reservex.test', 'Test', 'unused') RETURNING id
                """, UUID.class);
        db.update("INSERT INTO user_roles (user_id, role) VALUES (?, 'ORGANIZER')", owner);
        var seed = new LocalCatalog(db, venues, events);
        seed.run(null);
        var venue = venues.get(owner, venues.list(owner, null, 20).items().getFirst().id());
        var draft = events.get(owner, events.list(owner, null, 20).items().getFirst().id());
        assertEquals("Riverlight Hall", venue.name());
        assertEquals("Delhi", venue.city());
        assertEquals("Asia/Kolkata", venue.timezone());
        assertEquals("Midnight Frequencies", draft.title());
        assertEquals("DRAFT", draft.status());
        assertEquals(2, draft.shows().size());
        var rows = venue.sections().stream().flatMap(s -> s.seats().stream()).toList();
        assertEquals(60, rows.size());
        assertEquals("A5", rows.get(4).label());
        assertEquals("A6", rows.get(5).label());
        assertNotEquals(rows.get(4).segment(), rows.get(5).segment());
        assertEquals("C3", rows.get(22).label());
        assertEquals("C4", rows.get(23).label());
        assertEquals(rows.get(22).segment(), rows.get(23).segment());
        assertEquals(java.util.List.of("F1", "F2"),
                rows.stream().filter(Venues.Seat::accessible).map(Venues.Seat::label).toList());

        for (var show : draft.shows()) {
            assertEquals(60, show.seats().size());
            for (int i = 0; i < 60; i++) {
                var offer = show.seats().get(i);
                assertEquals(rows.get(i).id(), offer.seatId());
                assertEquals(i < 20 ? 499900 : i < 40 ? 249900 : 99900, offer.pricePaise());
                assertEquals("F10".equals(offer.label()), offer.blocked());
            }
            assertEquals(show.startsAt().minusSeconds(300), show.salesCloseAt());
        }
        assertEquals(2, db.queryForObject("""
                SELECT count(*) FROM shows WHERE event_id = ?
                AND (starts_at AT TIME ZONE 'Asia/Kolkata')::date - (created_at AT TIME ZONE 'Asia/Kolkata')::date IN (7,8)
                AND (starts_at AT TIME ZONE 'Asia/Kolkata')::time = '19:30:00'
                """, Integer.class, draft.id()));
        assertEquals(draft.shows().getFirst().startsAt().plusSeconds(86400), draft.shows().getLast().startsAt());
        db.update("UPDATE events SET title = 'Retitled', slug = 'retitled' WHERE id = ?", draft.id());
        seed.run(null);
        assertEquals(1, venues.list(owner, null, 20).items().size());
        assertEquals(1, events.list(owner, null, 20).items().size());
        assertEquals("Retitled", events.get(owner, draft.id()).title());
        assertEquals(draft.shows(), events.get(owner, draft.id()).shows());
    }
}
