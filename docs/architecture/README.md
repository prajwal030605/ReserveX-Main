# Reading the ReserveX diagrams

These pictures render the three Mermaid blocks from [RESERVEX.md](../../RESERVEX.md) with Mermaid 11.17.2. All three parsed and rendered offline. The review checked key labels, text bounds and the rendered images. Extra space above the first sequence message keeps the buyer labels readable. The source blocks are unchanged.

## 1. Where does a booking decision happen?

The [system diagram](system.png) shows the proposed portfolio deployment. Start with the browser, follow the API request through Spring Security to seat allocation and end at PostgreSQL. Spring Boot contains the modules and the outbox worker in one process. An outbox entry is work saved in the same transaction as the order so the worker can retry it after a crash.

For M1 the browser uses a local Vite proxy, Spring Boot runs locally and PostgreSQL runs in Compose. The hosting boxes describe a later option. The WebSocket arrow represents a subscription. After a committed change, an update tells the browser to refresh availability. It cannot grant a hold.

## 2. What if another buyer wants A6?

In the [sequence diagram](reservation.png), A requests A5/A6 while B asks for A6. A commits a hold and releases the locks. B sees the allocation and receives a conflict. A payment request first records a pending attempt. The simulator runs separately, after that commit.

The arrow labelled “apply once” abbreviates validation. A successful capture can confirm an order only if its amount, ownership and deadline still pass under the locks. Otherwise a late capture needs a refund. T01 also asks B to request A7 with A6 to prove that B cannot end up with a partial group.

## 3. What exactly is unique?

Trace the [data model](data-model.png) from `SEATS` through `SHOW_SEATS` to `ORDER_SEATS`. A physical seat can appear in many shows. A show seat can have many historical allocations. [V4](../../api/src/main/resources/db/migration/V4__orders_and_allocations.sql) creates the partial unique index `uq_live_allocation`. It permits one row for that show seat whose `released_at` is null. An explicit release removes the row from this index and preserves its history. See the [two-connection test](../../api/src/test/java/com/reservex/reservation/AllocationRaceTests.java).

**Reading the audit relationship.** The original diagram shows exactly one user per entry. [V5](../../api/src/main/resources/db/migration/V5__idempotency_outbox_notifications_and_audit.sql) follows the written rule in §6.5 of the brief. A system action can have a null `actor_id`. A human action references an existing user. Both require a request ID. The application role can append and read audit rows.
