package com.reservex.catalog;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("local")
@Order(2) // LocalAccounts creates the fictional organizer first.
class LocalCatalog implements ApplicationRunner {
    private static final ZoneId DELHI = ZoneId.of("Asia/Kolkata");

    private final JdbcTemplate db;
    private final Venues venues;
    private final Events events;

    LocalCatalog(JdbcTemplate db, Venues venues, Events events) {
        this.db = db;
        this.venues = venues;
        this.events = events;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        var ids = db.queryForList("""
                SELECT u.id FROM users u JOIN user_roles r ON r.user_id = u.id
                WHERE u.email = 'organizer.one@demo.reservex.test' AND u.status = 'ACTIVE'
                    AND r.role = 'ORGANIZER' FOR UPDATE OF u
                """, UUID.class);
        if (ids.isEmpty()) return;
        var owner = ids.getFirst();
        // Never duplicate or reset a demo that someone has edited or moved into review.
        if (db.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM venues WHERE owner_id = ?)
                    OR EXISTS (SELECT 1 FROM events WHERE organizer_id = ? OR slug = 'midnight-frequencies')
                """, Boolean.class, owner, owner)) return;

        var today = db.queryForObject("SELECT (clock_timestamp() AT TIME ZONE 'Asia/Kolkata')::date", LocalDate.class);
        var venue = venues.create(owner, new Venues.Input("Riverlight Hall", "7 Riverlight Lane", "Delhi",
                DELHI.getId(), List.of(area("Platinum", 'A'), area("Gold", 'C'), area("Silver", 'E'))));
        var event = events.create(owner, new Events.Input("Midnight Frequencies", "midnight-frequencies", "CONCERT",
                "Two nights of live electronic music at Riverlight Hall in Delhi.", null));

        var prices = List.of(new Shows.Price(venue.sections().get(0).id(), 499900L),
                new Shows.Price(venue.sections().get(1).id(), 249900L),
                new Shows.Price(venue.sections().get(2).id(), 99900L));
        var blocked = venue.sections().getLast().seats().stream()
                .filter(seat -> seat.label().equals("F10")).map(Venues.Seat::id).toList();
        var open = today.atStartOfDay(DELHI).toInstant();
        long version = event.version();
        for (int days : List.of(7, 8)) {
            var start = today.plusDays(days).atTime(19, 30).atZone(DELHI).toInstant();
            var performance = new Shows.Input(version, venue.id(), start.toString(), start.plusSeconds(7200).toString(),
                    open.toString(), start.minusSeconds(300).toString(), prices, blocked);
            version = events.addShow(owner, event.id(), performance).version();
        }
    }

    private Venues.Area area(String name, char firstRow) {
        var seats = new ArrayList<Venues.Position>();
        for (char row = firstRow; row <= firstRow + 1; row++) {
            for (int number = 1; number <= 10; number++) {
                boolean acrossAisle = number > 5;
                seats.add(new Venues.Position(String.valueOf(row), number, acrossAisle ? number + 1 : number,
                        row - 'A' + 1, acrossAisle ? 2 : 1, row == 'F' && number <= 2));
            }
        }
        return new Venues.Area(name, seats);
    }
}
