-- Run with psql -X -qAt -v phase=before after seeding and again after browsing.
-- Use -v phase=after immediately after the race, before the five-minute hold expires.
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SET LOCAL search_path = pg_catalog, reservex;
SET LOCAL statement_timeout = '5s';

DO $$
BEGIN
    IF current_database() !~ '^reservex_m7a_[a-z0-9]{8}$' THEN
        RAISE EXCEPTION 'Expected an isolated M7A database';
    END IF;
END $$;

-- A5 exists on multiple nights. Identify the exact inventory row independently of HTTP.
WITH first_show AS (
    SELECT h.id
    FROM shows h JOIN events e ON e.id = h.event_id
    WHERE e.slug = 'midnight-frequencies' AND h.status = 'PUBLISHED'
    ORDER BY h.starts_at LIMIT 1
), target AS (
    SELECT ss.id
    FROM first_show h JOIN show_seats ss ON ss.show_id = h.id
    JOIN seats s ON s.id = ss.seat_id
    WHERE s.label = 'A5' AND NOT ss.blocked AND ss.price_paise = 499900
), attempts AS (
    SELECT k.user_id, k.resource_id, k.response_code, k.safe_result
    FROM idempotency_keys k JOIN users u ON u.id = k.user_id
    WHERE k.operation = 'HOLD' AND u.email ~ '^m7-buyer-[0-9]{3}@example[.]test$'
), counts AS (
    SELECT
        (SELECT count(*) FROM users) AS accounts,
        (SELECT count(*) FROM venues) AS venues,
        (SELECT count(*) FROM seats) AS seats,
        (SELECT count(*) FROM events) AS events,
        (SELECT count(*) FROM events WHERE status = 'APPROVED') AS approved,
        (SELECT count(*) FROM events WHERE status = 'REJECTED') AS rejected,
        (SELECT count(*) FROM shows) AS shows,
        (SELECT count(*) FROM shows WHERE status = 'PUBLISHED') AS published,
        (SELECT count(*) FROM show_seats) AS offers,
        (SELECT count(*) FROM show_seats WHERE blocked) AS blocked,
        (SELECT count(*) FROM orders) AS orders,
        (SELECT count(*) FROM order_seats) AS allocations,
        (SELECT count(*) FROM order_seats WHERE released_at IS NOT NULL) AS released,
        (SELECT count(*) - count(DISTINCT show_seat_id)
         FROM order_seats WHERE released_at IS NULL) AS duplicate_owners,
        (SELECT count(*) FROM idempotency_keys) AS requests,
        (SELECT count(DISTINCT user_id) FROM attempts) AS buyers,
        (SELECT count(*) FROM attempts WHERE response_code = 409 AND resource_id IS NULL
             AND safe_result->>'code' = 'SEAT_CONFLICT') AS conflicts,
        (SELECT count(*) FROM attempts k
         JOIN orders o ON o.id = k.resource_id AND o.customer_id = k.user_id
         JOIN order_seats a ON a.order_id = o.id JOIN target t ON t.id = a.show_seat_id
         WHERE k.response_code = 201 AND o.status = 'HELD' AND o.expires_at > statement_timestamp()
           AND a.released_at IS NULL AND a.price_paise = 499900 AND o.total_paise = a.price_paise) AS a5_winners,
        (SELECT count(*) FROM outbox_events WHERE topic = 'HOLD_CREATED') AS hold_events,
        (SELECT count(*) FROM payments) AS payments,
        (SELECT count(*) FROM payment_events) AS payment_events,
        (SELECT count(*) FROM simulator_operations) AS simulator_operations,
        (SELECT count(*) FROM refunds) AS refunds,
        (SELECT count(*) FROM tickets) AS tickets,
        (SELECT count(*) FROM audit_log WHERE action = 'CHECK_IN') AS admissions
), expected AS (
    SELECT CASE :'phase' WHEN 'before' THEN 0 WHEN 'after' THEN 1 ELSE -1 END AS wins
)
SELECT row_to_json(c) AS result,
       accounts = 5 + 100 * wins AND venues = 6 AND seats = 160
       AND events = 6 AND approved = 5 AND rejected = 1 AND shows = 7 AND published = 6
       AND offers = 220 AND blocked = 2 AND EXISTS (SELECT FROM target)
       AND orders = wins AND allocations = wins AND released = 0 AND duplicate_owners = 0
       AND requests = 100 * wins AND buyers = requests AND conflicts = 99 * wins
       AND a5_winners = wins AND hold_events = wins
       AND payments = 0 AND payment_events = 0 AND simulator_operations = 0
       AND refunds = 0 AND tickets = 0 AND admissions = 0 AS passed
FROM counts c CROSS JOIN expected
\gset

\echo :result
\if :passed
    COMMIT;
\else
    DO $$ BEGIN RAISE EXCEPTION 'Unexpected M7A counts. Check the fixture, phase and race results.'; END $$;
\endif
