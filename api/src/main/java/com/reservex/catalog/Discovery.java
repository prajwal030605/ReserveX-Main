package com.reservex.catalog;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class Discovery {
    record Filters(String query, String city, String category, LocalDate date, Long minPaise, Long maxPaise) {}
    record Performance(UUID id, String venueName, String city, String address, String timezone, Instant startsAt,
                       Instant endsAt, Instant salesOpenAt, Instant salesCloseAt, Instant cancelUntil, Instant serverNow,
                       String state, int remaining, int accessibleRemaining, Long minPaise, Long maxPaise) {}
    record Card(UUID id, String title, String slug, String category, Performance nextShow, Long fromPaise) {}
    record Results(List<Card> items, String nextCursor) {}
    record Detail(UUID id, String title, String slug, String category, String description, List<Performance> shows,
                  int holdSeconds, int maxSeats) {}
    record Row(UUID id, String title, String slug, String category, String description, Performance show, Long offer) {}

    // One snapshot for dates, sales state and actual unblocked prices. No private event or account fields.
    private static final String PUBLIC_SHOWS = """
            SELECT e.id, %s, h.id AS show_id, h.starts_at, h.ends_at,
                   h.sales_open_at, h.sales_close_at, v.name, v.address, v.city, v.timezone, statement_timestamp() AS as_of,
                   inventory.*
            FROM events e JOIN shows h ON h.event_id = e.id JOIN venues v ON v.id = h.venue_id
            CROSS JOIN LATERAL (
                SELECT count(*) AS remaining, count(*) FILTER (WHERE s.accessible) AS accessible_remaining,
                       min(ss.price_paise) AS low, max(ss.price_paise) AS high,
                       min(ss.price_paise) FILTER (WHERE ss.price_paise BETWEEN :minimum AND :maximum) AS offer
                FROM show_seats ss JOIN seats s ON s.id = ss.seat_id
                WHERE ss.show_id = h.id AND NOT ss.blocked
                  AND NOT EXISTS (
                      SELECT 1 FROM order_seats a JOIN orders o ON o.id = a.order_id
                      WHERE a.show_seat_id = ss.id AND a.released_at IS NULL
                        AND (o.status = 'CONFIRMED' OR (o.status = 'HELD' AND o.expires_at > statement_timestamp()))
                  )
            ) inventory
            WHERE e.status = 'APPROVED' AND h.status = 'PUBLISHED' AND h.starts_at > statement_timestamp()
              AND v.archived_at IS NULL
            """;

    // Match every filter on one performance. Choose one row per event BEFORE applying the page boundary.
    private static final String SEARCH = """
            WITH matches AS (
            """ + PUBLIC_SHOWS + """
                AND h.sales_close_at > statement_timestamp()
                AND (strpos(lower(e.title), lower(:query)) > 0 OR strpos(lower(v.name), lower(:query)) > 0)
                AND (:city = '' OR lower(v.city) = lower(:city))
                AND (:category = '' OR e.category = :category)
                AND (CAST(:day AS date) IS NULL OR (h.starts_at AT TIME ZONE v.timezone)::date = :day)
                AND (NOT :priceFilter OR inventory.offer IS NOT NULL)
            ), first_shows AS (
                SELECT DISTINCT ON (id) * FROM matches ORDER BY id, starts_at, show_id
            )
            SELECT * FROM first_shows
            WHERE CAST(:afterTime AS timestamptz) IS NULL OR (starts_at, id) > (:afterTime, :afterId)
            ORDER BY starts_at, id LIMIT :limit
            """;

    private final NamedParameterJdbcTemplate db;

    Discovery(NamedParameterJdbcTemplate db) {
        this.db = db;
    }

    Results search(Filters filters, String cursor, int limit) {
        var after = cursor == null ? null : Position.decode(cursor);
        var params = prices(filters.minPaise(), filters.maxPaise())
                .addValue("priceFilter", filters.minPaise() != null || filters.maxPaise() != null)
                .addValue("query", filters.query()).addValue("category", filters.category())
                .addValue("city", filters.city()).addValue("day", filters.date())
                .addValue("afterTime", after == null ? null : Timestamp.from(after.time()))
                .addValue("afterId", after == null ? null : after.id()).addValue("limit", limit + 1);
        var rows = read(SEARCH, params).stream()
                .map(r -> new Card(r.id(), r.title(), r.slug(), r.category(), r.show(), r.offer())).toList();
        if (rows.size() <= limit) return new Results(rows, null);
        var last = rows.get(limit - 1);
        return new Results(rows.subList(0, limit), new Position(last.nextShow().startsAt(), last.id()).encode());
    }

    Detail event(UUID id) {
        var sql = PUBLIC_SHOWS + " AND e.id = :id ORDER BY h.starts_at, h.id";
        var rows = read(sql, prices(null, null).addValue("id", id));
        if (rows.isEmpty()) {
            throw new ApiFailure(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "This event is unavailable. Browse other events.");
        }
        var first = rows.getFirst();
        return new Detail(id, first.title(), first.slug(), first.category(), first.description(),
                rows.stream().map(Row::show).toList(), 300, 6);
    }

    // Only the projection varies in the local benchmark. Filters and values always use bound parameters.
    List<Row> read(String query, MapSqlParameterSource params) {
        var sql = query.formatted("e.title, e.slug, e.category, e.description");
        return db.query(sql, params, (rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("title"),
                rs.getString("slug"), rs.getString("category"), rs.getString("description"),
                performance(rs), rs.getObject("offer", Long.class)));
    }

    private static MapSqlParameterSource prices(Long min, Long max) {
        return new MapSqlParameterSource().addValue("minimum", min == null ? 0L : min)
                .addValue("maximum", max == null ? Long.MAX_VALUE : max);
    }

    static Performance performance(ResultSet rs) throws SQLException {
        var now = rs.getTimestamp("as_of").toInstant();
        var open = rs.getTimestamp("sales_open_at").toInstant();
        var close = rs.getTimestamp("sales_close_at").toInstant();
        var start = rs.getTimestamp("starts_at").toInstant();
        int remaining = rs.getInt("remaining");
        String state;
        if (!now.isBefore(close)) state = "CLOSED";
        else if (remaining == 0) state = "UNAVAILABLE";
        else if (now.isBefore(open)) state = "UPCOMING";
        else state = "ON_SALE";
        return new Performance(rs.getObject("show_id", UUID.class), rs.getString("name"), rs.getString("city"),
                rs.getString("address"), rs.getString("timezone"), start, rs.getTimestamp("ends_at").toInstant(),
                open, close, start.minusSeconds(86400), now, state, remaining, rs.getInt("accessible_remaining"),
                rs.getObject("low", Long.class), rs.getObject("high", Long.class));
    }

    // The catalog is ordered by time, unlike the staff lists that only need a UUID.
    private record Position(Instant time, UUID id) {
        String encode() {
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString((time + "|" + id).getBytes(StandardCharsets.UTF_8));
        }

        static Position decode(String value) {
            if (value.length() <= 100) {
                try {
                    var text = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
                    int split = text.indexOf('|');
                    if (split > 0) {
                        var pos = new Position(Instant.parse(text.substring(0, split)), UUID.fromString(text.substring(split + 1)));
                        if (pos.time().toString().matches("[0-9]{4}-.*") && pos.encode().equals(value)) return pos;
                    }
                } catch (IllegalArgumentException | java.time.DateTimeException ignored) {
                    // All malformed cursors have the same public recovery instruction.
                }
            }
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_CURSOR", "Reload the first page.");
        }
    }
}
