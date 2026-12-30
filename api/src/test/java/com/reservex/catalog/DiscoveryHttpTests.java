package com.reservex.catalog;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

class DiscoveryHttpTests extends CatalogHttpFixture {
    private static final String PUBLIC = "/events";
    private final Instant start = Instant.now().plusSeconds(864000).truncatedTo(java.time.temporal.ChronoUnit.DAYS)
            .plusSeconds(20 * 3600); // Already the following day in Delhi.

    @Test
    void anonymousReadsHidePrivateEventsAndNonPublicShowsEvenById() throws Exception {
        var event = listing("Night at 100%_Live");
        var show = performance(event, hall("Venue", "Delhi"), start, 90000);
        for (var status : new String[]{"DRAFT", "REVIEW", "REJECTED", "ARCHIVED"}) {
            db.update("UPDATE events SET status=?, review_note='Private feedback' WHERE id=?", status, event);
            missing(event);
        }
        db.update("UPDATE events SET status='APPROVED' WHERE id=?", event);
        for (var status : new String[]{"DRAFT", "CANCELLED", "ENDED"}) {
            db.update("UPDATE shows SET status=? WHERE id=?", status, show);
            missing(event);
        }
        db.update("UPDATE shows SET status='PUBLISHED' WHERE id=?", show);
        var page = get("?q=100%25_");
        var detail = get("/" + event);
        assertEquals(1, page.get("items").size());
        assertEquals("Night at 100%_Live", detail.get("title").asString());
        assertEquals(1, detail.get("shows").size());
        for (var data : new JsonNode[]{page, detail}) {
            for (var field : new String[]{owner.toString(), "reviewNote", "Private feedback", "reviewedBy",
                    "organizerId", "seatId", "version", "blocked", "email"}) {
                assertFalse(data.toString().contains(field), field);
            }
        }
        assertTrue(client.cookieHandler().isPresent());
        assertTrue(((java.net.CookieManager) client.cookieHandler().get()).getCookieStore().getCookies().isEmpty());
        send("GET", PUBLIC + "/" + UUID.randomUUID(), null, 404);
        send("GET", PUBLIC + "/" + event + "/review", null, 401);
    }

    @Test
    void filtersMustMatchOneShowAndOneRealPriceInVenueLocalTime() throws Exception {
        var event = listing("Songs of Rain");
        var first = performance(event, hall("Lotus Hall", "Delhi"), start, 99900);
        var second = performance(event, hall("Sea Room", "Mumbai"), start.plusSeconds(86400), 149950);
        db.update("UPDATE show_seats SET price_paise=499900 WHERE show_id=? AND seat_id IN "
                + "(SELECT id FROM seats WHERE accessible)", first);
        var date = start.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate();
        var match = get("?q=LOTus%20ha&category=CONCERT&city=delhi&date=" + date + "&minPaise=99900&maxPaise=99900");
        assertEquals(first.toString(), match.at("/items/0/nextShow/id").asString());
        assertEquals(second.toString(), get("?q=rain&city=MUMBAI").at("/items/0/nextShow/id").asString());
        assertEquals(499900, get("?minPaise=200000").at("/items/0/fromPaise").asLong());
        for (var query : new String[]{"city=Delhi&q=Sea", "city=Delhi&date=" + date.minusDays(1),
                "city=Delhi&minPaise=100000&maxPaise=400000", "category=SPORTS", "q=%25", "q=_", "maxPaise=0"}) {
            assertEquals(0, get("?" + query).get("items").size(), query);
        }
        assertEquals(1, get("").get("items").size());
        assertEquals(2, get("/" + event).get("shows").size());
    }

    @Test
    void countsOnlyUnblockedSeatsAndKeepsTheSalesWindowSeparateFromCapacity() throws Exception {
        var event = listing("Stage lights");
        var show = performance(event, hall("Moon", "Delhi"), start, 99900);
        String path = "/" + event;
        var data = get(path);
        var info = data.at("/shows/0");
        assertEquals("ON_SALE", info.get("state").asString());
        assertEquals(2, info.get("remaining").asInt());
        assertEquals(1, info.get("accessibleRemaining").asInt());
        assertEquals(start.minusSeconds(86400), Instant.parse(info.get("cancelUntil").asString()));
        assertEquals(300, data.get("holdSeconds").asInt());
        assertEquals(6, data.get("maxSeats").asInt());
        db.update("UPDATE show_seats SET blocked=true, price_paise=1 WHERE show_id=? AND seat_id IN "
                + "(SELECT id FROM seats WHERE accessible)", show);
        info = get(path).at("/shows/0");
        assertEquals(1, info.get("remaining").asInt());
        assertEquals(0, info.get("accessibleRemaining").asInt());
        assertEquals(99900, info.get("minPaise").asLong());
        assertEquals(99900, info.get("maxPaise").asLong());
        assertEquals(0, get("?maxPaise=1").get("items").size());
        db.update("UPDATE shows SET sales_open_at=now()+interval '1 day' WHERE id=?", show);
        assertEquals("UPCOMING", get(path).at("/shows/0/state").asString());
        db.update("UPDATE show_seats SET blocked=true WHERE show_id=?", show);
        db.update("UPDATE shows SET sales_open_at=now()-interval '1 day' WHERE id=?", show);
        assertEquals("UNAVAILABLE", get(path).at("/shows/0/state").asString());
        assertTrue(get(path).at("/shows/0/minPaise").isNull());
        db.update("UPDATE shows SET sales_close_at=now() WHERE id=?", show);
        assertEquals("CLOSED", get(path).at("/shows/0/state").asString());
        assertEquals(0, get("").get("items").size());
        db.update("UPDATE shows SET sales_open_at=now()-interval '4 days', sales_close_at=now()-interval '3 days',"
                + " starts_at=now()-interval '2 days', ends_at=now()-interval '1 day' WHERE id=?", show);
        missing(event);
    }

    @Test
    void pagesByFirstMatchingStartThenEventIdWithoutDuplicates() throws Exception {
        var a = listing("Set A");
        var b = listing("Set B");
        var c = listing("Set C");
        var one = hall("North", "Delhi");
        var two = hall("South", "Delhi");
        performance(a, one, start.plusSeconds(86400), 300);
        performance(a, one, start, 100);
        performance(b, two, start, 200);
        performance(c, two, start.plusSeconds(7200), 500);
        var first = a.toString().compareTo(b.toString()) < 0 ? a : b;
        var page = get("?limit=1");
        assertEquals(first.toString(), page.at("/items/0/id").asString());
        var next = get("?limit=2&cursor=" + page.get("nextCursor").asString());
        assertEquals((first.equals(a) ? b : a).toString(), next.at("/items/0/id").asString());
        assertEquals(c.toString(), next.at("/items/1/id").asString());
        assertTrue(next.get("nextCursor").isNull());
        assertEquals(3, get("?limit=100").get("items").size());
    }

    @Test
    void rejectsInvalidFiltersWithoutTurningThemIntoEmptySearches() throws Exception {
        for (var query : new String[]{"limit=0", "limit=101", "limit=no", "cursor=invalid", "cursor=",
                "minPaise=-1", "maxPaise=1.5", "minPaise=2&maxPaise=1", "category=UNKNOWN", "date=2027-02-29",
                "q=%00", "city=" + "a".repeat(101), "q=" + "a".repeat(151)}) {
            send("GET", PUBLIC + "?" + query, null, 400);
        }
        send("GET", PUBLIC + "/broken", null, 400);
    }

    private JsonNode get(String suffix) throws Exception {
        return send("GET", PUBLIC + suffix, null, 200);
    }

    private void missing(UUID event) throws Exception {
        assertEquals(0, get("").get("items").size());
        assertEquals("EVENT_NOT_FOUND", send("GET", PUBLIC + "/" + event, null, 404).get("code").asString());
    }

    private UUID listing(String title) {
        return db.queryForObject("""
                INSERT INTO events (organizer_id,title,slug,category,description,status)
                VALUES (?,?,gen_random_uuid()::text,'CONCERT','A live concert','APPROVED') RETURNING id
                """, UUID.class, owner, title);
    }

    private UUID hall(String name, String city) {
        var id = db.queryForObject("""
                INSERT INTO venues (owner_id,name,city,address,timezone)
                VALUES (?,?,?,'7 Park Lane','Asia/Kolkata') RETURNING id
                """, UUID.class, owner, name, city);
        db.update("""
                WITH area AS (INSERT INTO sections (venue_id,name,display_order) VALUES (?,'Main',0) RETURNING id)
                INSERT INTO seats (section_id,venue_id,row_label,seat_no,label,x,y,segment,accessible)
                SELECT area.id,?,'A',n,'A'||n,n,1,1,n=2 FROM area CROSS JOIN generate_series(1,2) n
                """, id, id);
        return id;
    }

    private UUID performance(UUID event, UUID venue, Instant at, long price) {
        var show = db.queryForObject("""
                INSERT INTO shows (event_id,venue_id,starts_at,ends_at,sales_open_at,sales_close_at,status)
                VALUES (?,?,?,?,now()-interval '1 day',?,'PUBLISHED') RETURNING id
                """, UUID.class, event, venue, Timestamp.from(at), Timestamp.from(at.plusSeconds(7200)),
                Timestamp.from(at.minusSeconds(300)));
        db.update("INSERT INTO show_seats (show_id,venue_id,seat_id,price_paise) SELECT ?,?,id,? FROM seats WHERE venue_id=?",
                show, venue, price, venue);
        return show;
    }
}
