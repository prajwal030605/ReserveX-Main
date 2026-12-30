# M4C verification · hold expiry

## How to reproduce T04

Use a disposable database and the [local demo](../../README.md#optional-staff-demo). Add `--reservex.expiry.enabled=false` to the packaged JAR command. Keep the same demo password if you restart. Use two independent customer sessions with the current CSRF token and the [reservation API](../openapi.yaml). The fifth minute is measured by PostgreSQL.

1. Read the seating plan for Midnight Frequencies. Have the first customer hold A5/A6. Keep the order ID, request key, server time and expiry. A second customer's attempt to take A6/A7 should get 409 for A6.
2. Read the hold again. Restart the app with cleanup still off, sign in again and check the active list. Replay the original key and selection. The deadline should match down to the stored timestamp.
3. Wait until the original deadline has passed. The active list should be empty and the owner receipt should return 410. The first SQL query below should still find the old unreleased group on a fresh demo.
4. Ask for A6/A7 with a **new** key. Reusing the previous conflict key would replay its recorded outcome. Expect one 201, A5 free and A6/A7 held together. Retry the old owner's DELETE and check that the new group remains intact.
5. Release the new order. Restart normally to re-enable automatic cleanup.

### Read-only checks

The first query lists overdue groups that still have unreleased seats. Run it before and after the replacement request. With the worker disabled, the demo goes from one overdue pair to no overdue groups.

```sql
SELECT o.id, o.expires_at, count(*) AS unreleased
FROM reservex.orders o
JOIN reservex.order_seats a ON a.order_id = o.id
WHERE o.status = 'HELD' AND o.expires_at <= statement_timestamp()
  AND a.released_at IS NULL
GROUP BY o.id;
```

The second query should return no rows. It looks for an incomplete release, an early expiry or a missing or repeated expiry event.

```sql
SELECT o.id
FROM reservex.orders o
WHERE o.status = 'EXPIRED' AND (
    o.closed_at < o.expires_at
    OR EXISTS (
        SELECT 1 FROM reservex.order_seats a
        WHERE a.order_id = o.id AND a.released_at IS DISTINCT FROM o.closed_at
    )
    OR (SELECT count(*) FROM reservex.outbox_events
        WHERE aggregate_id = o.id AND topic = 'HOLD_EXPIRED') <> 1
);
```

## Observed results

Local run on 30 December 2026 with the packaged Java 21 app and PostgreSQL 17.12. The worker stayed off across the restart. The hold was created over HTTP and ran the full five minutes without changing clocks or editing its deadline.

| Observation | Result |
| --- | --- |
| Original hold | A5/A6 created at 06:42:18.229625 UTC and due at 06:47:18.229625 UTC. The competing request conflicted on A6. |
| API restart | A fresh login, the receipt, the active list and a replay returned the exact original expiry with about 260 seconds left. |
| After the deadline | PostgreSQL still had two unreleased allocations on the old HELD order. Public A5 and A6 read AVAILABLE. The owner's active list was empty and GET returned 410. |
| Fresh request | The second buyer acquired A6/A7 at 06:47:18.711146 UTC. The first order became EXPIRED, both old rows were released at its closure time and A5 was free. |
| Retries | One expiry event, zero duplicate owners. The old DELETE returned 410. Replaying the original receipt left A6/A7 with the replacement buyer. |
| Scheduled recovery | After a normal restart with the default worker enabled, a separate overdue C3/C4 fixture expired without a reservation request. Both allocations were released together. |

## Repeat the faster regression tests

[Run the integration tests](../../README.md#run-the-reservation-integration-tests) with Compose stopped. Each test class has an isolated PostgreSQL database. The short expiry fixtures backdate the start and preserve the exact five-minute interval. T04 waits for PostgreSQL to cross the stored deadline with no scheduler bean present.

```text
T04 worker off, deadline preserved, A5 freed, A6/A7 held, old confirmation rejected
[INFO] Tests run: 23, Failures: 0, Errors: 0, Skipped: 0
```

- [HoldExpiryIT](../../api/src/test/java/com/reservex/reservation/HoldExpiryIT.java) tests the buyer's own stale hold, multiple previous groups, a mix of elapsed and active seats, two buyers competing for the same expired group and a release waiting across the deadline. Denying the expiry event insert kept both original allocations and rolled back the new request key. The next attempt succeeded. PostgreSQL rejected a direct attempt to confirm the terminal order.
- [ExpiryWorkerIT](../../api/src/test/java/com/reservex/reservation/ExpiryWorkerIT.java) uses a shorter polling delay to verify idle cleanup. The worker leaves valid holds alone, handles another group while one stays locked and returns to the deferred group on a later pass.
- [ReservationIT](../../api/src/test/java/com/reservex/reservation/ReservationIT.java) repeats the 15 M4B checks. The default 100-customer run produced one winner and 99 conflicts. Repeating the full 23-test suite with `RESERVEX_TEST_BUYERS=1000 scripts/toolchain.sh test-holds` produced one winner and 999 conflicts. Both runs had zero busy responses, unexpected errors or duplicate owners. These results describe local correctness under contention.

## Why the order of operations matters

The [worker](../../api/src/main/java/com/reservex/reservation/HoldExpiryWorker.java) scans up to 25 due IDs with the existing expiry index. The scan takes no order locks. The [reservation service](../../api/src/main/java/com/reservex/reservation/Reservations.java) rechecks the order under the shared show lock, order lock and sorted inventory locks. The PostgreSQL wall clock is sampled after waiting. Expiry marks only unreleased rows of that order. The outbox event commits with the order and seats.

A customer encountering a stale allocation first rolls back the in-progress request. Taking another order lock while holding inventory could deadlock with cleanup. Each elapsed group is then handled independently, and the original request is checked again. After two cleanup passes, continued changes return a retryable 503. A genuine seat conflict remains a 409.

This milestone covers the API and database. The browser checkout and simulated payment callback are later work. The confirmation check above exercises the database transition rule directly.
