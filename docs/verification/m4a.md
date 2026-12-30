# M4A verification · one owner per show seat

Local run on 30 December 2026 with PostgreSQL 17.12, Java 21, Node 24 and Chromium. The [M3 record](m3.md) covers the earlier application.

## The race for A5

[AllocationRaceTests](../../api/src/test/java/com/reservex/reservation/AllocationRaceTests.java) uses two independent transactions under the application role. The first inserts an allocation for A5 and keeps its transaction open. The second inserts its own order and tries to allocate the same show seat. The first checks `pg_blocking_pids` until PostgreSQL identifies it as the blocker. A timeout fails the test.

| First transaction | Observed result |
| --- | --- |
| Commit | The waiting insert fails with SQLSTATE `23505` on `uq_live_allocation`. Its order rolls back. One order and one current owner remain. |
| Roll back | The waiting insert succeeds. One order and one allocation remain, both for the second buyer. |
| Commit, then release in a new transaction | The other buyer can retry successfully. The released row still records A5, Platinum and 499900 paise. |

Both cases passed five additional runs. This tests the final uniqueness constraint independently of the future hold API.

Use this read-only query to find any show seat with multiple current owners.

```sql
SELECT show_seat_id, count(*) AS owners
FROM reservex.order_seats
WHERE released_at IS NULL
GROUP BY show_seat_id
HAVING count(*) > 1;
```

It returned zero rows before and after recreating the local database container with its volume intact. The disposable example contained **two allocations for the same A5**, one released and one live. Row counts and content hashes matched across two orders, two allocations, two outbox events, one replay record, one notice and one audit entry. One event remained ready for dispatch.

## Repeat the automated checks

Follow [local setup](../../README.md#run-the-backend). The Java suite uses the separate `reservex_test` database. After the first dependency download, run the following in `api/` with Java 21.

```sh
./mvnw -o -B -ntp -Dtest=OrderSchemaTests,AllocationRaceTests,OperationsSchemaTests test
./mvnw -o -B -ntp clean verify
```

| Check | Local result |
| --- | --- |
| [Order rules](../../api/src/test/java/com/reservex/reservation/OrderSchemaTests.java) | 35 passed. Includes per-show ownership, one open hold per customer and show, five-minute deadlines, receipt protection and terminal states. |
| Two-connection race | 2 passed. Commit and rollback both exercised a real lock wait. |
| [Operational records](../../api/src/test/java/com/reservex/reservation/OperationsSchemaTests.java) | 25 passed. Includes rollback of the entire write, key scope and retention, lease recovery, event and notice deduplication and append-only audit. |
| Full Java build | 130 passed including the 62 above, zero failures, errors or skips. |
| [Browser and API regression](../../README.md#run-the-browser-and-api-tests) | 27 Playwright tests passed with local fixtures. Bruno passed 13 checks across 11 requests. A separate HTTP check exercised all 22 [documented operations](../openapi.yaml). |

## Migration checks

- A new database applied V1 through V5. An M3C database applied only [V4](../../api/src/main/resources/db/migration/V4__orders_and_allocations.sql) and [V5](../../api/src/main/resources/db/migration/V5__idempotency_outbox_notifications_and_audit.sql). The version lists, checksums and success flags matched.
- V1–V3 installation timestamps and data stayed intact on upgrade. The previous dataset included five users, seven role assignments, six venues, eight sections, 160 seats, six events, seven shows and 220 offers. All five public listings were still visible.
- Checked the predicates of `uq_live_allocation`, `uq_one_hold`, `ix_expiry`, `ix_outbox_due` and `ix_reclaim`. The test database retained no fixture rows.

## What remains

Passing a deadline alone leaves the allocation in the unique index until a transaction releases it. M4B will handle entire groups of one to six seats and roll back a partial attempt. M4C will reclaim elapsed holds. The current schema can store a retry result and a queued event. HTTP replay, background delivery, payment and the seat picker remain future work.
