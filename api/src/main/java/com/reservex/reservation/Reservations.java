package com.reservex.reservation;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.reservex.db.ShortTransactions;
import com.reservex.http.ApiFailure;
import com.reservex.live.SeatChanges;
import com.reservex.monitoring.BookingMetrics;
import com.reservex.reservation.HoldRequests.Result;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class Reservations {
    private record Window(Timestamp open, Timestamp close) {}
    private record Offer(UUID id, long price, String label, String section, boolean blocked) {}
    private record Order(String status, Timestamp expires) {}
    private record Occupant(UUID seat, UUID order, String status, Timestamp expires) {}

    // Leave the current transaction (including its key claim) before taking any other order lock.
    private static class ElapsedHolds extends RuntimeException {
        final List<UUID> ids;

        ElapsedHolds(List<UUID> ids) {
            this.ids = ids;
        }
    }

    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;
    private final ShortTransactions transactions;
    private final HoldRequests requests;
    private final SeatChanges changes;
    private final BookingMetrics metrics;

    Reservations(JdbcTemplate db, NamedParameterJdbcTemplate named, ShortTransactions transactions,
            HoldRequests requests, SeatChanges changes, BookingMetrics metrics) {
        this.metrics = metrics;
        this.db = db;
        this.changes = changes;
        this.named = named;
        this.transactions = transactions;
        this.requests = requests;
    }

    Hold create(UUID customer, String key, UUID show, List<UUID> ids) {
        // One pass can find the customer's old hold, the next all stale owners of the requested seats.
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                var result = transactions.run("RESERVATION_BUSY", () -> requests.once(customer, key, show, ids,
                        () -> allocate(customer, show, ids)));
                return result.requireHold();
            } catch (ElapsedHolds elapsed) {
                if (attempt == 2) break;
                for (var id : elapsed.ids) expire(id);
            }
        }
        throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "RESERVATION_BUSY",
                "Seat availability changed. Retry the same request shortly.");
    }

    private Result allocate(UUID customer, UUID show, List<UUID> ids) {
        var windows = db.query("""
                SELECT h.sales_open_at, h.sales_close_at
                FROM shows h JOIN events e ON e.id = h.event_id JOIN venues v ON v.id = h.venue_id
                WHERE h.id = ? AND h.status = 'PUBLISHED' AND e.status = 'APPROVED' AND v.archived_at IS NULL
                FOR SHARE OF h
                """, (rs, n) -> new Window(rs.getTimestamp(1), rs.getTimestamp(2)), show);
        if (windows.isEmpty()) throw ReservationViews.unavailable();
        var window = windows.getFirst();
        record Current(UUID id, Timestamp expires) {}
        var existing = db.query("""
                SELECT id, expires_at FROM orders
                WHERE customer_id = ? AND show_id = ? AND status = 'HELD' FOR UPDATE
                """, (rs, n) -> new Current(rs.getObject(1, UUID.class), rs.getTimestamp(2)), customer, show);
        if (!existing.isEmpty()) {
            var current = existing.getFirst();
            if (!clock().before(current.expires())) throw new ElapsedHolds(List.of(current.id()));
            return alreadyHeld();
        }

        // The SQL order is shared by every buyer and release, regardless of click order.
        var offers = metrics.timeSeatLock(() -> named.query("""
                SELECT ss.id, ss.price_paise, s.label, sec.name, ss.blocked
                FROM show_seats ss JOIN seats s ON s.id = ss.seat_id JOIN sections sec ON sec.id = s.section_id
                WHERE ss.show_id = :show AND ss.id IN (:ids)
                ORDER BY ss.id FOR UPDATE OF ss
                """, Map.of("show", show, "ids", ids), (rs, n) -> new Offer(rs.getObject(1, UUID.class),
                rs.getLong(2), rs.getString(3), rs.getString(4), rs.getBoolean(5))));
        if (offers.size() != ids.size() || offers.stream().anyMatch(s -> s.blocked() || s.price() <= 0)) {
            throw new ApiFailure(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_SEATS",
                    "Choose unblocked seats from this performance.");
        }

        // The lock query's snapshot can predate a competing commit. Never lock another buyer's order here.
        var occupants = named.query("""
                SELECT a.show_seat_id, o.id, o.status, o.expires_at
                FROM order_seats a JOIN orders o ON o.id = a.order_id
                WHERE a.show_seat_id IN (:ids) AND a.released_at IS NULL ORDER BY a.show_seat_id
                """, Map.of("ids", ids), (rs, n) -> new Occupant(rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class), rs.getString(3), rs.getTimestamp(4)));
        var now = clock();
        if (now.before(window.open()) || !now.before(window.close())) {
            return Result.conflict("SALES_CLOSED", "Sales are not open. Choose another performance.", List.of());
        }
        if (!occupants.isEmpty()) {
            var elapsed = occupants.stream().filter(o -> o.status().equals("HELD") && !now.before(o.expires()))
                    .map(Occupant::order).distinct().toList();
            if (!elapsed.isEmpty()) throw new ElapsedHolds(elapsed);
            metrics.conflict();
            return Result.conflict("SEAT_CONFLICT", "Some seats were taken. Choose replacements.",
                    occupants.stream().map(Occupant::seat).toList());
        }

        long total = 0;
        try {
            for (var offer : offers) total = Math.addExact(total, offer.price());
        } catch (ArithmeticException overflow) {
            throw new ApiFailure(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_TOTAL", "Choose a different group.");
        }
        var deadline = Timestamp.from(now.toInstant().plusSeconds(300));
        var inserted = db.queryForList("""
                INSERT INTO orders (customer_id, show_id, total_paise, created_at, updated_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (customer_id, show_id) WHERE status = 'HELD' DO NOTHING RETURNING id
                """, UUID.class, customer, show, total, now, now, deadline);
        if (inserted.isEmpty()) return alreadyHeld();

        var id = inserted.getFirst();
        try {
            db.batchUpdate("""
                    INSERT INTO order_seats (order_id, show_id, show_seat_id, price_paise, seat_label, section_name,
                        created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, offers.stream().map(s -> new Object[]{id, show, s.id(), s.price(), s.label(), s.section(),
                    now, now}).toList());
        } catch (DuplicateKeyException duplicate) {
            // Last line of defense. Throw through the transaction boundary to roll back the entire batch.
            throw new ApiFailure(HttpStatus.CONFLICT, "SEAT_CONFLICT", "Refresh the seating plan and choose again.");
        }
        enqueue(id, "HOLD_CREATED", now);
        metrics.won();
        var seatIds = offers.stream().map(Offer::id).toList();
        changes.seats(show, seatIds);
        return Result.accepted(new Hold(id, show, "HELD", seatIds,
                offers.stream().map(Offer::label).toList(), total, "INR", now.toInstant(), deadline.toInstant(), false));
    }

    private static Result alreadyHeld() {
        return Result.conflict("HOLD_EXISTS", "Review your current hold before choosing new seats.", List.of());
    }

    void release(UUID customer, UUID id) {
        boolean expired = transactions.run("RESERVATION_BUSY", () -> {
            var shows = db.queryForList("""
                    SELECT h.id FROM shows h JOIN orders o ON o.show_id = h.id
                    WHERE o.id = ? AND o.customer_id = ? FOR SHARE OF h
                    """, UUID.class, id, customer);
            if (shows.isEmpty()) throw Hold.missing();
            return close(shows.getFirst(), id, true);
        });
        // Returning 410 inside the transaction would roll back the expiry.
        if (expired) throw Hold.expired();
    }

    boolean expire(UUID id) {
        return transactions.run("RESERVATION_BUSY", () -> {
            var shows = db.queryForList("""
                    SELECT h.id FROM shows h JOIN orders o ON o.show_id = h.id
                    WHERE o.id = ? AND o.status = 'HELD' FOR SHARE OF h
                    """, UUID.class, id);
            return !shows.isEmpty() && close(shows.getFirst(), id, false);
        });
    }

    // Both paths already hold the show lock. Only a customer may release a still-valid group.
    private boolean close(UUID show, UUID id, boolean customerRelease) {
        var order = db.queryForObject("""
                SELECT status, expires_at FROM orders WHERE id = ? FOR UPDATE
                """, (rs, n) -> new Order(rs.getString(1), rs.getTimestamp(2)), id);
        if (!order.status().equals("HELD")) {
            if (!customerRelease || order.status().equals("RELEASED")) return false;
            if (order.status().equals("EXPIRED")) return true;
            throw new ApiFailure(HttpStatus.CONFLICT, "NOT_A_HOLD", "Review this order in My bookings.");
        }
        var seats = db.queryForList("""
                SELECT ss.id FROM show_seats ss JOIN order_seats a ON a.show_seat_id = ss.id
                WHERE a.order_id = ? ORDER BY ss.id FOR UPDATE OF ss
                """, UUID.class, id);
        var now = clock();
        boolean expired = !now.before(order.expires());
        if (!expired && !customerRelease) return false;
        int released = db.update("""
                UPDATE order_seats SET released_at = ?, updated_at = ?
                WHERE order_id = ? AND released_at IS NULL
                """, now, now, id);
        if (seats.isEmpty() || released != seats.size()) {
            throw new ApiFailure(HttpStatus.CONFLICT, "HOLD_CHANGED", "Refresh this order before trying again.");
        }
        db.update("""
                UPDATE orders SET status = ?, closed_at = ?, close_reason = ?, updated_at = ?
                WHERE id = ?
                """, expired ? "EXPIRED" : "RELEASED", now, expired ? "DEADLINE" : "CUSTOMER", now, id);
        enqueue(id, expired ? "HOLD_EXPIRED" : "HOLD_RELEASED", now);
        if (expired) metrics.expired();
        changes.seats(show, seats);
        return expired;
    }

    private Timestamp clock() {
        return db.queryForObject("SELECT clock_timestamp()", Timestamp.class);
    }

    private void enqueue(UUID order, String topic, Timestamp now) {
        db.update("""
                INSERT INTO outbox_events (topic, aggregate_id, dedupe_key, payload, available_at, created_at, updated_at)
                VALUES (?, ?, ?, jsonb_build_object('schemaVersion', 1, 'aggregateId', ?::uuid), ?, ?, ?)
                """, topic, order, topic + "/" + order, order, now, now, now);
    }
}
