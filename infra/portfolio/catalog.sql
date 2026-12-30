-- Run once as the schema owner on the new, empty ReserveX database after Flyway V7.
-- Run verify-catalog.sql afterwards. Repeating this statement never moves a show.
DO $catalog$
DECLARE
    today date := (statement_timestamp() AT TIME ZONE 'Asia/Kolkata')::date;
    publisher uuid;
    reviewer uuid;
    venue uuid;
    listing uuid;
    sample record;
    start_time timestamptz;
    night integer;
    performance uuid;
BEGIN
    -- Serialize two copies of this initializer without locking any customer rows.
    PERFORM pg_advisory_xact_lock(801208, 1);
    IF NOT EXISTS (SELECT FROM reservex.flyway_schema_history
                   WHERE type = 'SQL' AND version = '7' AND success) THEN
        RAISE EXCEPTION 'Apply and validate ReserveX migrations through V7 first';
    END IF;

    IF EXISTS (SELECT FROM reservex.users) THEN
        IF (SELECT count(*) FROM reservex.users u
            WHERE u.email IN ('catalog.owner@demo.reservex.test', 'catalog.review@demo.reservex.test')
              AND u.status = 'SUSPENDED' AND u.password_hash = '!'
              AND NOT EXISTS (SELECT FROM reservex.user_roles r WHERE r.user_id = u.id)) = 2
           AND (SELECT count(*) FROM reservex.events e
                JOIN reservex.users o ON o.id = e.organizer_id
                JOIN reservex.users r ON r.id = e.reviewed_by
                WHERE o.email = 'catalog.owner@demo.reservex.test'
                  AND r.email = 'catalog.review@demo.reservex.test'
                  AND e.slug IN ('midnight-frequencies', 'the-last-metro', 'clay-sunday',
                                 'monsoon-stories', 'rooftop-sessions')) = 5 THEN
            RAISE NOTICE 'Catalog already initialized. Keeping all existing data.';
            RETURN;
        END IF;
        RAISE EXCEPTION 'Refusing to seed a nonempty or partially initialized database';
    END IF;

    -- Foreign-key references only. The reserved domain cannot register or log in
    -- on the hosted profile. Neither suspended identity has a password or any roles.
    INSERT INTO reservex.users (email, display_name, password_hash, status)
    VALUES ('catalog.owner@demo.reservex.test', 'Fictional venue team', '!', 'SUSPENDED')
    RETURNING id INTO publisher;
    INSERT INTO reservex.users (email, display_name, password_hash, status)
    VALUES ('catalog.review@demo.reservex.test', 'Fictional catalog review', '!', 'SUSPENDED')
    RETURNING id INTO reviewer;

    -- Match the five public LocalCatalog listings and their bundled artwork.
    FOR sample IN
        SELECT * FROM (VALUES
            ('Midnight Frequencies', 'midnight-frequencies', 'CONCERT',
             'Two nights of live electronic music at Riverlight Hall in Delhi.',
             'Riverlight Hall', '7 Riverlight Lane', 7, time '19:30', 2, 120, 0, 499900),
            ('The Last Metro', 'the-last-metro', 'COMEDY',
             'Stand-up stories from the last train home, live in a small Delhi comedy room.',
             'Platform Club', '12 Junction Road', 8, time '20:00', 1, 90, 0, 49900),
            ('Clay Sunday', 'clay-sunday', 'WORKSHOP',
             'Throw a small bowl on the pottery wheel. Clay and tools are provided for this beginner workshop.',
             'Earth Studio', '21 Potter Lane', 9, time '11:00', 1, 90, 0, 89900),
            ('Monsoon Stories', 'monsoon-stories', 'THEATRE',
             'A stage play about two sisters who find their childhood diaries during the first rains.',
             'Courtyard Theatre', '4 Rain Tree Walk', 11, time '18:00', 1, 90, 0, 69900),
            ('Rooftop Sessions', 'rooftop-sessions', 'CONCERT',
             'An acoustic quartet plays original songs under the lights of a Delhi terrace.',
             'Amber Terrace', '18 Skyline Lane', 14, time '19:00', 1, 90, 3, 79900)
        ) AS fixture(title, slug, category, description, hall, street, first_day,
                     start_local, nights, duration_minutes, open_day, price_paise)
    LOOP
        INSERT INTO reservex.venues (owner_id, name, address, city, timezone)
        VALUES (publisher, sample.hall, sample.street, 'Delhi', 'Asia/Kolkata')
        RETURNING id INTO venue;

        INSERT INTO reservex.sections (venue_id, name, display_order)
        SELECT venue, CASE WHEN sample.slug = 'midnight-frequencies' THEN tier ELSE 'Main' END, position
        FROM (VALUES ('Platinum', 0), ('Gold', 1), ('Silver', 2)) AS tiers(tier, position)
        WHERE position = 0 OR sample.slug = 'midnight-frequencies';

        -- Two rows per section. Leave column six empty for the aisle.
        INSERT INTO reservex.seats (section_id, venue_id, row_label, seat_no, label, x, y, segment, accessible)
        SELECT a.id, venue, chr(64 + y), n, chr(64 + y) || n,
               CASE WHEN n <= 5 THEN n ELSE n + 1 END, y, CASE WHEN n <= 5 THEN 1 ELSE 2 END,
               y = 6 AND n <= 2
        FROM reservex.sections a
        CROSS JOIN LATERAL generate_series(2 * a.display_order + 1, 2 * a.display_order + 2) AS rows(y)
        CROSS JOIN generate_series(1, 10) AS columns(n)
        WHERE a.venue_id = venue;

        INSERT INTO reservex.events (organizer_id, title, slug, category, description,
                                     status, review_note, reviewed_by, reviewed_at, version)
        VALUES (publisher, sample.title, sample.slug, sample.category, sample.description,
                'APPROVED', 'Fictional portfolio listing.', reviewer, statement_timestamp(), sample.nights + 2)
        RETURNING id INTO listing;

        FOR night IN 1..sample.nights LOOP
            start_time := (today + sample.first_day + (night - 1) + sample.start_local) AT TIME ZONE 'Asia/Kolkata';
            INSERT INTO reservex.shows (event_id, venue_id, starts_at, ends_at, sales_open_at, sales_close_at, status)
            VALUES (listing, venue, start_time, start_time + make_interval(mins => sample.duration_minutes),
                    (today + sample.open_day)::timestamp AT TIME ZONE 'Asia/Kolkata',
                    start_time - interval '5 minutes', 'PUBLISHED')
            RETURNING id INTO performance;

            INSERT INTO reservex.show_seats (show_id, venue_id, seat_id, price_paise, blocked)
            SELECT performance, venue, s.id,
                   CASE a.name WHEN 'Silver' THEN 99900 WHEN 'Gold' THEN 249900 ELSE sample.price_paise END,
                   s.label = 'F10'
            FROM reservex.seats s JOIN reservex.sections a ON a.id = s.section_id
            WHERE s.venue_id = venue;
        END LOOP;
    END LOOP;
END
$catalog$;
