package com.reservex.catalog;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import com.reservex.http.Page;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Events {
    record Input(@NotBlank @Size(max = 150) String title,
                 @NotNull @Size(max = 160) @Pattern(regexp = "[a-z0-9]+(-[a-z0-9]+)*") String slug,
                 @NotNull @Pattern(regexp = "CONCERT|COMEDY|SPORTS|COLLEGE_FEST|WORKSHOP|THEATRE") String category,
                 @NotBlank @Size(max = 5000) String description, @PositiveOrZero Long version) {}
    record Summary(UUID id, String title, String status, long version, String category,
                   int showCount, Instant nextShow, String timezone) implements Page.Item {}
    record Detail(UUID id, String title, String slug, String category, String description, String status,
                  String reviewNote, long version, List<Shows.Detail> shows) {}
    record Configured(long version, Shows.Detail show) {}

    private final JdbcTemplate db;
    private final Shows shows;

    Events(JdbcTemplate db, Shows shows) {
        this.db = db;
        this.shows = shows;
    }

    Page<Summary> list(UUID owner, String cursor, int limit) {
        var after = Page.after(cursor, limit);
        var rows = db.query("""
                SELECT e.id, e.title, e.status, e.version, e.category, upcoming.starts_at, upcoming.timezone,
                    (SELECT count(*) FROM shows WHERE event_id = e.id) AS show_count
                FROM events e LEFT JOIN LATERAL (
                    SELECT s.starts_at, v.timezone FROM shows s JOIN venues v ON v.id = s.venue_id
                    WHERE s.event_id = e.id AND s.starts_at >= now() AND s.status IN ('DRAFT', 'PUBLISHED')
                    ORDER BY s.starts_at, s.id LIMIT 1
                ) upcoming ON true
                WHERE e.organizer_id = ? AND (?::uuid IS NULL OR e.id > ?) ORDER BY e.id LIMIT ?
                """, (rs, n) -> new Summary(rs.getObject("id", UUID.class), rs.getString("title"),
                rs.getString("status"), rs.getLong("version"), rs.getString("category"), rs.getInt("show_count"),
                rs.getTimestamp("starts_at") == null ? null : rs.getTimestamp("starts_at").toInstant(),
                rs.getString("timezone")), owner, after, after, limit + 1);
        return Page.of(rows, limit);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail get(UUID owner, UUID id) {
        var event = db.query("""
                SELECT title, slug, category, description, status, review_note, version
                FROM events WHERE id = ? AND organizer_id = ?
                """, (rs, n) -> new Detail(id, rs.getString("title"), rs.getString("slug"),
                rs.getString("category"), rs.getString("description"), rs.getString("status"),
                rs.getString("review_note"), rs.getLong("version"), new ArrayList<>()), id, owner)
                .stream().findFirst().orElseThrow(Events::missing);
        event.shows().addAll(shows.forEvent(id));
        return event;
    }

    @Transactional
    public Detail create(UUID owner, Input input) {
        if (input.version() != null) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Omit the version on a new event.");
        }
        try {
            var id = db.queryForObject("""
                    INSERT INTO events (organizer_id, title, slug, category, description)
                    VALUES (?, ?, ?, ?, ?) RETURNING id
                    """, UUID.class, owner, input.title().strip(), input.slug(), input.category(),
                    input.description().strip());
            return get(owner, id);
        } catch (DuplicateKeyException duplicate) {
            throw slugTaken();
        }
    }

    @Transactional
    public Detail edit(UUID owner, UUID id, Input input) {
        if (input.version() == null) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Include the current event version.");
        }
        // Saving a returned listing reopens it. Shows remain locked until this explicit edit.
        db.update("""
                UPDATE events SET status = 'DRAFT'
                WHERE id = ? AND organizer_id = ? AND status = 'REJECTED' AND version = ?
                """, id, owner, input.version());
        advanceVersion(owner, id, input.version());
        try {
            db.update("""
                    UPDATE events SET title = ?, slug = ?, category = ?, description = ?
                    WHERE id = ? AND organizer_id = ?
                    """, input.title().strip(), input.slug(), input.category(), input.description().strip(), id, owner);
        } catch (DuplicateKeyException duplicate) {
            throw slugTaken();
        }
        return get(owner, id);
    }

    @Transactional
    public Configured addShow(UUID owner, UUID event, Shows.Input input) {
        long version = advanceVersion(owner, event, input.version());
        return new Configured(version, shows.configure(owner, event, null, input));
    }

    @Transactional
    public Configured editShow(UUID owner, UUID id, Shows.Input input) {
        var event = db.queryForList("""
                SELECT e.id FROM events e JOIN shows s ON s.event_id = e.id
                WHERE s.id = ? AND e.organizer_id = ?
                """, UUID.class, id, owner).stream().findFirst().orElseThrow(Events::missing);
        long version = advanceVersion(owner, event, input.version());
        return new Configured(version, shows.configure(owner, event, id, input));
    }

    // This guarded write serializes changes to an event and its shows. Any later failure rolls it back.
    private long advanceVersion(UUID owner, UUID event, long expected) {
        int updated = db.update("""
                UPDATE events SET version = version + 1, updated_at = now()
                WHERE id = ? AND organizer_id = ? AND version = ? AND status = 'DRAFT'
                """, event, owner, expected);
        if (updated == 1) return expected + 1;
        var status = db.queryForList("SELECT status FROM events WHERE id = ? AND organizer_id = ?",
                String.class, event, owner).stream().findFirst().orElseThrow(Events::missing);
        if (!status.equals("DRAFT")) {
            throw new ApiFailure(HttpStatus.CONFLICT, "EVENT_LOCKED", "Only drafts can be edited.");
        }
        throw new ApiFailure(HttpStatus.CONFLICT, "STALE_VERSION", "Reload this event before editing it.");
    }

    private static ApiFailure missing() {
        return new ApiFailure(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "Choose an event from your list.");
    }

    private static ApiFailure slugTaken() {
        return new ApiFailure(HttpStatus.CONFLICT, "SLUG_TAKEN", "Choose a different event slug.");
    }
}
