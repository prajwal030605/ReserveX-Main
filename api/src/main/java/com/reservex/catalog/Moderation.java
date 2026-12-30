package com.reservex.catalog;

import java.util.List;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import com.reservex.http.Page;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Moderation {
    record Submission(@NotNull @PositiveOrZero Long version) {}
    record Review(@NotNull @PositiveOrZero Long version, @NotNull @Pattern(regexp = "APPROVE|REJECT") String decision,
                  @NotBlank @Size(max = 1000) @Pattern(regexp = "[^\\x00]*") String reason) {}
    record Pending(UUID id, String title, String category, String organizer, int showCount) implements Page.Item {}
    record Preview(Events.Detail event, String organizer, boolean ownEvent, boolean organizerActive,
                   List<UUID> conflictShowIds) {}
    private record Listing(UUID owner, String organizer, String status, long version, boolean active) {}

    private final JdbcTemplate db;
    private final Events events;

    Moderation(JdbcTemplate db, Events events) {
        this.db = db;
        this.events = events;
    }

    Page<Pending> pending(String cursor, int limit) {
        var after = Page.after(cursor, limit);
        var rows = db.query("""
                SELECT e.id, e.title, e.category, u.display_name,
                    (SELECT count(*) FROM shows WHERE event_id = e.id) AS show_count
                FROM events e JOIN users u ON u.id = e.organizer_id
                WHERE e.status = 'REVIEW' AND (?::uuid IS NULL OR e.id > ?) ORDER BY e.id LIMIT ?
                """, (rs, n) -> new Pending(rs.getObject("id", UUID.class), rs.getString("title"),
                rs.getString("category"), rs.getString("display_name"), rs.getInt("show_count")),
                after, after, limit + 1);
        return Page.of(rows, limit);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public Preview preview(UUID reviewer, UUID id) {
        var listing = listing(id, null, false);
        return new Preview(events.get(listing.owner(), id), listing.organizer(), reviewer.equals(listing.owner()),
                listing.active(), conflicts(id));
    }

    @Transactional
    public Events.Detail submit(UUID owner, UUID id, long version) {
        var listing = listing(id, owner, true);
        checkVersion(listing, "DRAFT", version);
        validateShows(id, listing);
        db.update("UPDATE events SET status = 'REVIEW', version = version + 1, updated_at = now() WHERE id = ?", id);
        return events.get(owner, id);
    }

    @Transactional
    public Preview decide(UUID reviewer, UUID id, Review input) {
        var listing = listing(id, null, true);
        if (reviewer.equals(listing.owner())) {
            throw new ApiFailure(HttpStatus.FORBIDDEN, "SELF_REVIEW", "Another admin must review your event.");
        }
        checkVersion(listing, "REVIEW", input.version());
        boolean approve = input.decision().equals("APPROVE");
        if (approve) {
            validateShows(id, listing);
            db.update("UPDATE shows SET status = 'PUBLISHED', updated_at = now() WHERE event_id = ?", id);
        }
        db.update("""
                UPDATE events SET status = ?, review_note = ?, reviewed_by = ?, reviewed_at = clock_timestamp(),
                    version = version + 1, updated_at = clock_timestamp() WHERE id = ?
                """, approve ? "APPROVED" : "REJECTED", input.reason().strip(), reviewer, id);
        return preview(reviewer, id);
    }

    // The organizer can load only their own listing. Admins can see decisions but never private drafts.
    private Listing listing(UUID id, UUID owner, boolean lock) {
        if (lock) db.execute("SET LOCAL lock_timeout = '2s'");
        String sql = """
                SELECT e.organizer_id, e.status, e.version, u.display_name,
                       u.status = 'ACTIVE' AND EXISTS (SELECT 1 FROM user_roles r
                           WHERE r.user_id = u.id AND r.role = 'ORGANIZER') AS active
                FROM events e JOIN users u ON u.id = e.organizer_id
                WHERE e.id = ? AND ((?::uuid IS NULL AND e.status IN ('REVIEW', 'REJECTED', 'APPROVED'))
                                    OR e.organizer_id = ?)
                """;
        if (lock) sql += " FOR UPDATE OF e FOR SHARE OF u";
        return db.query(sql, (rs, n) -> new Listing(rs.getObject("organizer_id", UUID.class),
                rs.getString("display_name"), rs.getString("status"), rs.getLong("version"),
                rs.getBoolean("active")), id, owner, owner).stream().findFirst()
                .orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND",
                        "This event is unavailable. Return to your list."));
    }

    private void checkVersion(Listing listing, String expected, long version) {
        if (listing.version() != version || !listing.status().equals(expected)) {
            throw new ApiFailure(HttpStatus.CONFLICT, "STALE_VERSION", "This event has changed. Reload it to continue.");
        }
    }

    private void validateShows(UUID event, Listing listing) {
        if (!listing.active()) {
            throw new ApiFailure(HttpStatus.CONFLICT, "ORGANIZER_INACTIVE", "The organizer must be active to publish.");
        }
        // Lock the event first, then its shows, then all affected venues in stable order.
        var venues = db.queryForList("""
                SELECT venue_id FROM shows WHERE event_id = ? ORDER BY id FOR UPDATE
                """, UUID.class, event);
        if (venues.isEmpty()) {
            throw new ApiFailure(HttpStatus.UNPROCESSABLE_CONTENT, "NO_SHOWS", "Add a show before submitting.");
        }
        var owned = db.queryForList("""
                SELECT id FROM venues WHERE owner_id = ? AND archived_at IS NULL
                  AND id IN (SELECT venue_id FROM shows WHERE event_id = ?) ORDER BY id FOR UPDATE
                """, UUID.class, listing.owner(), event);
        if (owned.size() != venues.stream().distinct().count()) {
            throw new ApiFailure(HttpStatus.CONFLICT, "INVALID_VENUE", "Check venue ownership and availability.");
        }
        // Composite foreign keys and one offer per seat make equal nonzero counts a complete layout.
        boolean invalid = db.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM shows h WHERE h.event_id = ? AND (
                        h.status <> 'DRAFT'
                        OR NOT EXISTS (SELECT 1 FROM seats WHERE venue_id = h.venue_id)
                        OR (SELECT count(*) FROM seats WHERE venue_id = h.venue_id)
                           <> (SELECT count(*) FROM show_seats WHERE show_id = h.id AND price_paise > 0)
                    ))
                """, Boolean.class, event);
        if (invalid) {
            throw new ApiFailure(HttpStatus.CONFLICT, "INCOMPLETE_INVENTORY",
                    "Each draft performance needs a price for every seat.");
        }
        // A separate read after waiting for the venue lock sees any newly committed publication.
        if (!conflicts(event).isEmpty()) {
            throw new ApiFailure(HttpStatus.CONFLICT, "VENUE_CONFLICT",
                    "A performance overlaps another show at this venue. Choose another time or venue.");
        }
    }

    private List<UUID> conflicts(UUID event) {
        return db.queryForList("""
                SELECT a.id FROM shows a WHERE a.event_id = ? AND EXISTS (
                    SELECT 1 FROM shows b WHERE b.id <> a.id AND b.venue_id = a.venue_id
                      AND (b.status = 'PUBLISHED' OR b.event_id = a.event_id)
                      AND b.starts_at < a.ends_at AND b.ends_at > a.starts_at
                ) ORDER BY a.id
                """, UUID.class, event);
    }
}
