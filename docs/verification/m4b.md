# M4B verification · group holds and release

Local run on 30 December 2026 using Java 21, PostgreSQL 17.12, Spring Boot 4.2.1 and Testcontainers 2.0.5. The isolated ReserveX VM used two CPUs and 2 GiB of memory. All buyers and prices were fictional.

## Repeat T01–T03

Follow the [initial setup](../../README.md#run-the-backend). Stop the API and finish other local database work first. Run these commands at the repository root while the ReserveX VM is running.

```sh
scripts/toolchain.sh db-down
scripts/toolchain.sh test-holds
# Optional larger runs on a machine with enough spare resources
RESERVEX_TEST_BUYERS=500 scripts/toolchain.sh test-holds
RESERVEX_TEST_BUYERS=1000 scripts/toolchain.sh test-holds
scripts/toolchain.sh db-up
```

The [test runner](../../scripts/toolchain.sh) checks port 15432 before starting. It refused to run while Compose was listening. The project VM forwards only that loopback port. The runner turns off Testcontainers' extra cleanup container for this command because it needs a second port. JUnit closes the test container and the script checks its removal. The Compose volume remains separate.

Each run uses a fresh database and applies the existing five Flyway migrations. [The fixture](../../api/src/test/java/com/reservex/reservation/HoldHttpFixture.java) creates two database roles, seeds the demo and creates a separate performance per test. The API connects as `reservex_app`. Test setup raises only the login budget per IP to 2,000 for the single loopback address. Each buyer signs in through the real login route before the synchronized start. Normal login limits stay at 60 per IP and five per email each minute. New hold requests have their own limit of 30 per customer per minute on one app instance.

## Observed output

Taken from the [integration tests](../../api/src/test/java/com/reservex/reservation/ReservationIT.java). The T02 rows come from separate runs.

```text
T01 two blocked writers, 1 complete pair, 1 conflict on A6, 0 duplicate owners
T02 users=100 won=1 conflicts=99 busy=0 unexpected=0 duplicateOwners=0
T02 users=500 won=1 conflicts=499 busy=0 unexpected=0 duplicateOwners=0
T02 users=1000 won=1 conflicts=999 busy=0 unexpected=0 duplicateOwners=0
T03 rejected 6 invalid groups, 0 inventory changes, A5 held independently on 2 nights
[INFO] Tests run: 15, Failures: 0, Errors: 0, Skipped: 0
```

- **T01.** The groups were A5/A6 and A7/A6. A separate connection held A6 until PostgreSQL showed two different waiting sessions. Once released, one request returned 201 and the other 409 with only A6 in the conflict list. The single order contained exactly the winner's requested pair. Its total matched the two price snapshots and it had one ready event.
- **T02.** All clients used distinct authenticated sessions and started at a barrier. The four-connection application pool served the requests. For each run, the test compared the sole order owner with the successful session, counted the effects and checked the invariant below. These counts measure local correctness. They do not establish a throughput or latency target.
- **T03.** Zero, duplicate, seven, mixed-show and blocked selections returned 422. A client price returned 400. The test compared the inventory rows before and after, checked for zero orders and allocations, then successfully held the same physical seat on different nights.

### Invariant query

```sql
SELECT show_seat_id
FROM reservex.order_seats
WHERE released_at IS NULL
GROUP BY show_seat_id
HAVING count(*) > 1;
```

The query returned zero rows in all three race sizes. That alone cannot rule out an empty order or a partial group. T01 and T02 also check the order count, customer, exact seat set, total and event.

## What else passed

| Area | Evidence |
| --- | --- |
| Replay | Two simultaneous requests with one key and reversed seat order returned the same order and deadline. Changing the group returned 409. A replay after release left the order released. |
| Release | Two deletes of one six-seat hold produced one release event. All original receipt rows survived. A later delete left the next owner's six seats intact. A confirmed order refused release. |
| Time and failure | The clock reading followed the test lock wait. A forced timeout showed three distinct transactions, then 503 and Retry-After. Retrying the same key succeeded once unlocked. Denying the final event insert rolled back the entire write. |
| Access and reads | Tested anonymous, non-customer, suspended, missing CSRF and cross-account requests. Counts changed from 59 to 57 to 59. Public inventory showed no order or customer IDs. |
| Regression | The separate Maven build passed 130 tests. Playwright passed 27. Bruno passed 19 checks on the seeded demo. A separate live check covered all 27 [OpenAPI operations](../openapi.yaml), including owner pagination and the Location link. |

## Boundary

The API uses the [M4A database constraints](m4a.md). A hold lasts five minutes from the database decision. An elapsed hold disappears from the active list and its owner gets 410 on review. Its unreleased rows can still block another purchase until M4C adds cleanup. The browser seat picker, payment and delivery workers are later steps.
