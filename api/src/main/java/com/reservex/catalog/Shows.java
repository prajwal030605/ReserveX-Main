package com.reservex.catalog;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class Shows {
    record Price(@NotNull UUID sectionId, @NotNull @Positive Long pricePaise) {}
    record Input(@NotNull @PositiveOrZero Long version, @NotNull UUID venueId,
                 @NotBlank String startsAt, @NotBlank String endsAt,
                 @NotBlank String salesOpenAt, @NotBlank String salesCloseAt,
                 @NotEmpty List<@NotNull @Valid Price> sectionPrices, @NotNull List<@NotNull UUID> blockedSeatIds) {}
    record Detail(UUID id, UUID venueId, String venueName, String city, String timezone,
                  String status, Instant startsAt, Instant endsAt, Instant salesOpenAt,
                  Instant salesCloseAt, List<Offer> seats) {}
    record Offer(UUID id, UUID seatId, String label, UUID sectionId, String sectionName,
                 long pricePaise, boolean blocked) {}
    private record PhysicalSeat(UUID id, UUID section) {}

    private final JdbcTemplate db;
    private final Venues venues;

    Shows(JdbcTemplate db, Venues venues) {
        this.db = db;
        this.venues = venues;
    }

    // Called only inside the versioned event transaction.
    Detail configure(UUID owner, UUID event, UUID show, Input input) {
        var start = utc(input.startsAt());
        var end = utc(input.endsAt());
        var open = utc(input.salesOpenAt());
        var close = utc(input.salesCloseAt());
        if (!start.before(end) || !open.before(close) || close.toInstant().isAfter(start.toInstant().minusSeconds(300))) {
            throw invalid("INVALID_WINDOW", "Check the show times. End sales at least five minutes before the start.");
        }

        UUID venue = input.venueId();
        UUID previousVenue = show == null ? null : lockDraft(event, show);
        venues.lock(owner, venue);
        checkSchedule(event, venue, show, start, end);

        if (show == null) {
            show = db.queryForObject("""
                    INSERT INTO shows (event_id, venue_id, starts_at, ends_at, sales_open_at, sales_close_at)
                    VALUES (?, ?, ?, ?, ?, ?) RETURNING id
                    """, UUID.class, event, venue, start, end, open, close);
        } else {
            if (!venue.equals(previousVenue)) {
                db.update("DELETE FROM show_seats WHERE show_id = ?", show);
            }
            db.update("""
                    UPDATE shows SET venue_id = ?, starts_at = ?, ends_at = ?, sales_open_at = ?, sales_close_at = ?,
                        updated_at = now() WHERE id = ?
                    """, venue, start, end, open, close, show);
        }
        priceSeats(show, input);
        return read(event, show).getFirst();
    }

    private UUID lockDraft(UUID event, UUID show) {
        var venue = db.queryForList("""
                SELECT venue_id FROM shows WHERE id = ? AND event_id = ? AND status = 'DRAFT' FOR UPDATE
                """, UUID.class, show, event);
        if (venue.isEmpty()) {
            throw new ApiFailure(HttpStatus.CONFLICT, "SHOW_LOCKED", "Only draft shows can be edited.");
        }
        return venue.getFirst();
    }

    private void checkSchedule(UUID event, UUID venue, UUID show, Timestamp start, Timestamp end) {
        // [start, end) allows back-to-back shows. Unrelated drafts cannot reserve a venue.
        boolean overlap = db.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM shows
                  WHERE venue_id = ? AND id IS DISTINCT FROM ? AND starts_at < ? AND ends_at > ?
                    AND (status = 'PUBLISHED' OR (event_id = ? AND status = 'DRAFT')))
                """, Boolean.class, venue, show, end, start, event);
        if (overlap) {
            throw new ApiFailure(HttpStatus.CONFLICT, "VENUE_CONFLICT", "Choose another time or venue.");
        }
    }

    private void priceSeats(UUID show, Input input) {
        var seats = db.query("SELECT id, section_id FROM seats WHERE venue_id = ? ORDER BY id",
                (rs, n) -> new PhysicalSeat(rs.getObject("id", UUID.class), rs.getObject("section_id", UUID.class)),
                input.venueId());
        var prices = new HashMap<UUID, Long>();
        var sections = new HashSet<UUID>();
        for (var seat : seats) sections.add(seat.section());
        for (var price : input.sectionPrices()) {
            if (prices.put(price.sectionId(), price.pricePaise()) != null) {
                throw invalid("INVALID_PRICES", "Set just one price per section.");
            }
        }
        if (seats.isEmpty() || !prices.keySet().equals(sections)) {
            throw invalid("INVALID_PRICES", "Price every section of the chosen venue exactly once.");
        }

        var blocked = new HashSet<>(input.blockedSeatIds());
        if (blocked.size() != input.blockedSeatIds().size()) {
            throw invalid("INVALID_BLOCKS", "List each blocked seat once.");
        }
        var rows = new ArrayList<Object[]>();
        for (var seat : seats) {
            rows.add(new Object[]{show, input.venueId(), seat.id(), prices.get(seat.section()), blocked.remove(seat.id())});
        }
        if (!blocked.isEmpty()) {
            throw invalid("INVALID_BLOCKS", "Block only seats from the chosen venue.");
        }
        // Repricing in the same venue preserves the identity of each show seat.
        db.batchUpdate("""
                INSERT INTO show_seats (show_id, venue_id, seat_id, price_paise, blocked)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (show_id, seat_id) DO UPDATE
                    SET price_paise = EXCLUDED.price_paise, blocked = EXCLUDED.blocked, updated_at = now()
                """, rows);
    }

    List<Detail> forEvent(UUID event) {
        return read(event, null);
    }

    private List<Detail> read(UUID event, UUID show) {
        var results = new LinkedHashMap<UUID, Detail>();
        db.query("""
                SELECT sh.id, sh.venue_id, sh.status, sh.starts_at, sh.ends_at, sh.sales_open_at, sh.sales_close_at,
                       v.name AS venue_name, v.city, v.timezone, a.name AS section_name,
                       ss.id AS offer_id, ss.seat_id, s.label, s.section_id, ss.price_paise, ss.blocked
                FROM shows sh JOIN show_seats ss ON ss.show_id = sh.id
                JOIN venues v ON v.id = sh.venue_id
                JOIN seats s ON s.id = ss.seat_id JOIN sections a ON a.id = s.section_id
                WHERE sh.event_id = ? AND (?::uuid IS NULL OR sh.id = ?)
                ORDER BY sh.starts_at, sh.id, a.display_order, s.y, s.x
                """, rs -> {
            var id = rs.getObject("id", UUID.class);
            if (!results.containsKey(id)) {
                results.put(id, new Detail(id, rs.getObject("venue_id", UUID.class), rs.getString("venue_name"),
                        rs.getString("city"), rs.getString("timezone"), rs.getString("status"),
                        rs.getTimestamp("starts_at").toInstant(), rs.getTimestamp("ends_at").toInstant(),
                        rs.getTimestamp("sales_open_at").toInstant(), rs.getTimestamp("sales_close_at").toInstant(),
                        new ArrayList<>()));
            }
            results.get(id).seats().add(new Offer(rs.getObject("offer_id", UUID.class),
                    rs.getObject("seat_id", UUID.class), rs.getString("label"), rs.getObject("section_id", UUID.class),
                    rs.getString("section_name"), rs.getLong("price_paise"), rs.getBoolean("blocked")));
        }, event, show, show);
        return List.copyOf(results.values());
    }

    private static Timestamp utc(String value) {
        try {
            if (value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,6})?Z")
                    && !value.startsWith("0000")) {
                // Reject 24:00:00 rather than shifting a performance to the following date.
                return Timestamp.from(OffsetDateTime.parse(value).toInstant());
            }
        } catch (DateTimeParseException ignored) {
            // Return the same safe message for a bad date or missing UTC marker.
        }
        throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_TIME", "Use a UTC date and time ending in Z.");
    }

    private static ApiFailure invalid(String code, String detail) {
        return new ApiFailure(HttpStatus.UNPROCESSABLE_CONTENT, code, detail);
    }
}
