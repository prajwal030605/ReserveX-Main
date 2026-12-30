-- Read-only postcondition. Run immediately after catalog.sql, before public access.
-- Expect both checks true, 5 listings, 6 shows, 200 offers and 198 unblocked seats.
WITH identities AS (
    SELECT u.id, u.status = 'SUSPENDED' AND u.password_hash = '!'
           AND NOT EXISTS (SELECT FROM reservex.user_roles r WHERE r.user_id = u.id) AS disabled
    FROM reservex.users u
    WHERE u.email IN ('catalog.owner@demo.reservex.test', 'catalog.review@demo.reservex.test')
), performances AS (
    SELECT e.id AS event_id, h.id, e.slug,
           count(ss.id) AS offers,
           count(ss.id) FILTER (WHERE NOT ss.blocked) AS unblocked,
           count(ss.id) FILTER (WHERE s.label IN ('A5', 'A6') AND NOT ss.blocked) AS demo_pair,
           count(ss.id) FILTER (WHERE s.accessible AND NOT ss.blocked) AS accessible
    FROM reservex.events e
    JOIN reservex.shows h ON h.event_id = e.id
    JOIN reservex.venues v ON v.id = h.venue_id AND v.owner_id = e.organizer_id
    LEFT JOIN reservex.show_seats ss ON ss.show_id = h.id
    LEFT JOIN reservex.seats s ON s.id = ss.seat_id
    WHERE e.organizer_id IN (SELECT id FROM identities)
      AND e.reviewed_by IN (SELECT id FROM identities)
      AND e.status = 'APPROVED' AND h.status = 'PUBLISHED'
      AND h.sales_close_at > statement_timestamp() AND v.archived_at IS NULL AND v.city = 'Delhi'
    GROUP BY e.id, h.id
)
SELECT (SELECT count(*) = 2 AND bool_and(disabled) FROM identities) AS identities_locked,
       count(DISTINCT event_id) = 5 AND count(*) = 6
       AND count(*) FILTER (WHERE slug = 'midnight-frequencies') = 2
       AND bool_and(demo_pair = 2 AND CASE WHEN slug = 'midnight-frequencies'
           THEN offers = 60 AND unblocked = 59 AND accessible = 2
           ELSE offers = 20 AND unblocked = 20 END) AS catalog_ready,
       count(DISTINCT event_id) AS listings, count(*) AS shows,
       sum(offers) AS offers, sum(unblocked) AS unblocked
FROM performances;
