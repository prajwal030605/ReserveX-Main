package com.reservex.catalog;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import com.reservex.http.Page;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Venues {
    record Input(@NotBlank @Size(max = 150) String name, @NotBlank @Size(max = 300) String address,
                 @NotBlank @Size(max = 100) String city, @NotBlank @Size(max = 100) String timezone,
                 @Size(min = 1) List<@NotNull @Valid Area> sections) {}
    record Area(@NotBlank @Size(max = 80) String name, @NotEmpty List<@NotNull @Valid Position> seats) {}
    record Position(@NotNull @Pattern(regexp = "[A-Z]{1,8}") String rowLabel, @NotNull @Positive Integer seatNo,
                    @NotNull @PositiveOrZero Integer x, @NotNull @PositiveOrZero Integer y,
                    @NotNull @PositiveOrZero Integer segment, @NotNull Boolean accessible) {
        String label() {
            return rowLabel + seatNo;
        }
    }

    record Summary(UUID id, String name, String city) implements Page.Item {}
    record Detail(UUID id, String name, String address, String city, String timezone, List<Section> sections) {}
    record Section(UUID id, String name, List<Seat> seats) {}
    record Seat(UUID id, String rowLabel, int seatNo, String label, int x, int y, int segment, boolean accessible) {}

    private final JdbcTemplate db;

    Venues(JdbcTemplate db) {
        this.db = db;
    }

    Page<Summary> list(UUID owner, String cursor, int limit) {
        var after = Page.after(cursor, limit);
        var rows = db.query("""
                SELECT id, name, city FROM venues WHERE owner_id = ? AND archived_at IS NULL
                    AND (?::uuid IS NULL OR id > ?) ORDER BY id LIMIT ?
                """, (rs, n) -> new Summary(rs.getObject("id", UUID.class), rs.getString("name"),
                rs.getString("city")), owner, after, after, limit + 1);
        return Page.of(rows, limit);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail get(UUID owner, UUID id) {
        var venue = db.query("""
                SELECT name, address, city, timezone FROM venues
                WHERE id = ? AND owner_id = ? AND archived_at IS NULL
                """, (rs, n) -> new Detail(id, rs.getString("name"), rs.getString("address"),
                rs.getString("city"), rs.getString("timezone"), new ArrayList<>()), id, owner)
                .stream().findFirst().orElseThrow(Venues::missing);
        var areas = new LinkedHashMap<UUID, Section>();
        db.query("""
                SELECT s.id, s.section_id, a.name, s.row_label, s.seat_no, s.label, s.x, s.y, s.segment, s.accessible
                FROM seats s JOIN sections a ON a.id = s.section_id
                WHERE s.venue_id = ? ORDER BY a.display_order, s.y, s.x
                """, rs -> {
            var areaId = rs.getObject("section_id", UUID.class);
            var name = rs.getString("name");
            var area = areas.computeIfAbsent(areaId, key -> new Section(key, name, new ArrayList<>()));
            area.seats().add(new Seat(rs.getObject("id", UUID.class), rs.getString("row_label"),
                    rs.getInt("seat_no"), rs.getString("label"), rs.getInt("x"), rs.getInt("y"),
                    rs.getInt("segment"), rs.getBoolean("accessible")));
        }, id);
        venue.sections().addAll(areas.values());
        return venue;
    }

    @Transactional
    public Detail create(UUID owner, Input input) {
        if (input.sections() == null) throw invalid("MISSING_LAYOUT", "Add a section and at least one seat.");
        validate(input);
        UUID id = db.queryForObject("""
                INSERT INTO venues (owner_id, name, address, city, timezone) VALUES (?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, owner, input.name().strip(), input.address().strip(), input.city().strip(), input.timezone());
        saveLayout(id, input.sections());
        return get(owner, id);
    }

    @Transactional
    public Detail edit(UUID owner, UUID id, Input input) {
        lock(owner, id);
        boolean locked = db.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM shows s JOIN events e ON e.id = s.event_id
                    WHERE s.venue_id = ? AND (s.status <> 'DRAFT' OR e.status <> 'DRAFT' OR ?))
                """, Boolean.class, id, input.sections() != null);
        if (locked) {
            throw new ApiFailure(HttpStatus.CONFLICT, "VENUE_IN_USE",
                    "This venue is in use. Create a new venue for a revised layout.");
        }
        validate(input);
        db.update("""
                UPDATE venues SET name = ?, address = ?, city = ?, timezone = ?, updated_at = now()
                WHERE id = ? AND owner_id = ?
                """, input.name().strip(), input.address().strip(), input.city().strip(), input.timezone(), id, owner);
        if (input.sections() != null) {
            db.update("DELETE FROM seats WHERE venue_id = ?", id);
            db.update("DELETE FROM sections WHERE venue_id = ?", id);
            saveLayout(id, input.sections());
        }
        return get(owner, id);
    }

    // A show cannot copy a layout while it is being replaced.
    void lock(UUID owner, UUID id) {
        var found = db.queryForList("""
                SELECT id FROM venues WHERE id = ? AND owner_id = ? AND archived_at IS NULL FOR UPDATE
                """, UUID.class, id, owner);
        if (found.isEmpty()) throw missing();
    }

    private void validate(Input input) {
        if (!ZoneId.getAvailableZoneIds().contains(input.timezone())) {
            throw invalid("INVALID_TIMEZONE", "Choose an IANA time zone such as Asia/Kolkata.");
        }
        if (input.sections() == null) return;
        var names = new HashSet<String>();
        var labels = new HashSet<String>();
        for (var area : input.sections()) {
            if (!names.add(area.name().strip().toLowerCase(Locale.ROOT))) {
                throw invalid("DUPLICATE_SECTION", "Use distinct section names.");
            }
            var positions = new HashSet<String>();
            for (var seat : area.seats()) {
                if (!labels.add(seat.label())) {
                    throw invalid("DUPLICATE_LABEL", "Seat " + seat.label() + " appears twice. Renumber it.");
                }
                if (!positions.add(seat.x() + "," + seat.y())) {
                    throw invalid("DUPLICATE_POSITION", "Move overlapping seats to distinct positions.");
                }
            }
        }
    }

    private void saveLayout(UUID venue, List<Area> areas) {
        int order = 0;
        for (var area : areas) {
            var section = db.queryForObject("""
                    INSERT INTO sections (venue_id, name, display_order) VALUES (?, ?, ?) RETURNING id
                    """, UUID.class, venue, area.name().strip(), order++);
            db.batchUpdate("""
                    INSERT INTO seats (section_id, venue_id, row_label, seat_no, label, x, y, segment, accessible)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, area.seats().stream().map(s -> new Object[]{section, venue, s.rowLabel(), s.seatNo(),
                    s.label(), s.x(), s.y(), s.segment(), s.accessible()}).toList());
        }
    }

    private static ApiFailure missing() {
        return new ApiFailure(HttpStatus.NOT_FOUND, "VENUE_NOT_FOUND", "Choose a venue from your list.");
    }

    private static ApiFailure invalid(String code, String message) {
        return new ApiFailure(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }
}
