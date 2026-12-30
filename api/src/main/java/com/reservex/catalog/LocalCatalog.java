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
    private final Moderation moderation;

    LocalCatalog(JdbcTemplate db, Venues venues, Events events, Moderation moderation) {
        this.db = db;
        this.venues = venues;
        this.events = events;
        this.moderation = moderation;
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
                    OR EXISTS (SELECT 1 FROM events WHERE organizer_id = ? OR slug IN
                        ('midnight-frequencies','the-last-metro','clay-sunday','monsoon-stories',
                         'rooftop-sessions','open-mic-rehearsal','soundcheck-live'))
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

        // Exercise the real review rules only for drafts just created by this transaction.
        var reviewers = db.queryForList("""
                SELECT u.id FROM users u JOIN user_roles r ON r.user_id = u.id
                WHERE u.email = 'admin@demo.reservex.test' AND u.status = 'ACTIVE' AND r.role = 'ADMIN'
                """, UUID.class);
        if (reviewers.isEmpty()) return;
        var admin = reviewers.getFirst();
        review(owner, admin, event.id(), version, true);
        for (var sample : SAMPLES) addSample(owner, admin, today, sample);

        // Opt in on an empty local demo so the entry window is real and the public seed stays stable.
        if (args != null && List.of("true").equals(args.getOptionValues("reservex.demo.entry"))) {
            var now = db.queryForObject("SELECT clock_timestamp()", java.sql.Timestamp.class).toInstant();
            var live = events.create(owner, new Events.Input("Soundcheck Live", "soundcheck-live", "CONCERT",
                    "An intimate live set before the doors open at Riverlight Hall.", null));
            var saved = events.addShow(owner, live.id(), new Shows.Input(live.version(), venue.id(),
                    now.plusSeconds(3000).toString(), now.plusSeconds(9000).toString(), now.minusSeconds(60).toString(),
                    now.plusSeconds(2700).toString(), prices, blocked));
            review(owner, admin, live.id(), saved.version(), true);
        }
    }

    private record Sample(String title, String slug, String category, String description,
                          String venue, String street, int day, int hour, long pricePaise, int opensInDays,
                          boolean approved) {}

    private static final List<Sample> SAMPLES = List.of(
            new Sample("The Last Metro", "the-last-metro", "COMEDY",
                    "Stand-up stories from the last train home, live in a small Delhi comedy room.",
                    "Platform Club", "12 Junction Road", 8, 20, 49900, 0, true),
            new Sample("Clay Sunday", "clay-sunday", "WORKSHOP",
                    "Throw a small bowl on the pottery wheel. Clay and tools are provided for this beginner workshop.",
                    "Earth Studio", "21 Potter Lane", 9, 11, 89900, 0, true),
            new Sample("Monsoon Stories", "monsoon-stories", "THEATRE",
                    "A stage play about two sisters who find their childhood diaries during the first rains.",
                    "Courtyard Theatre", "4 Rain Tree Walk", 11, 18, 69900, 0, true),
            new Sample("Rooftop Sessions", "rooftop-sessions", "CONCERT",
                    "An acoustic quartet plays original songs under the lights of a Delhi terrace.",
                    "Amber Terrace", "18 Skyline Lane", 14, 19, 79900, 3, true),
            new Sample("Open Mic Rehearsal", "open-mic-rehearsal", "COMEDY",
                    "A first look at new material from local comedians.",
                    "Studio Eight", "8 Garden Lane", 16, 20, 39900, 0, false));

    private void addSample(UUID owner, UUID admin, LocalDate today, Sample sample) {
        var venue = venues.create(owner, new Venues.Input(sample.venue(), sample.street(), "Delhi",
                DELHI.getId(), List.of(area("Main", 'A'))));
        var event = events.create(owner, new Events.Input(sample.title(), sample.slug(), sample.category(),
                sample.description(), null));
        var open = today.plusDays(sample.opensInDays()).atStartOfDay(DELHI).toInstant();
        var start = today.plusDays(sample.day()).atTime(sample.hour(), 0).atZone(DELHI).toInstant();
        var price = new Shows.Price(venue.sections().getFirst().id(), sample.pricePaise());
        var saved = events.addShow(owner, event.id(), new Shows.Input(event.version(), venue.id(), start.toString(),
                start.plusSeconds(5400).toString(), open.toString(), start.minusSeconds(300).toString(),
                List.of(price), List.of()));
        review(owner, admin, event.id(), saved.version(), sample.approved());
    }

    private void review(UUID owner, UUID admin, UUID event, long version, boolean approve) {
        var submitted = moderation.submit(owner, event, version);
        moderation.decide(admin, event, new Moderation.Review(submitted.version(), approve ? "APPROVE" : "REJECT",
                approve ? "Demo schedule and prices checked." : "Please add the running time to the description."));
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
