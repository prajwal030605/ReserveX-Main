# M5A · Simulated payment attempts

This records the behavior at [M5A](https://github.com/prajwal030605/ReserveX-Main/commit/7556a61c7a5bab49064b3f440dba25150ad98d6f). For the current Bruno sequence and booking behavior, see [M5B](m5b.md).

Local run on 30 December 2026 with Java 21, PostgreSQL 17.12 and fictional accounts. No payment credentials or external payment service.

## Reproduce a retry

1. Start the [local demo](../../README.md#optional-staff-demo) with A5 and A6 available on the first Riverlight night. Run [Bruno](../../tests/bruno/) in order with cookies enabled. The collection creates a disposable customer. Requests 9–11 hold the pair and check reservation retries.
2. Request 12 sends the order ID and reuses the hold's key string in the separate payment operation. Expect 202, 999800 paise, `PENDING` and a Location header pointing to the payment.
3. Request 13 repeats the command. Expect the same payment ID. Request 14 substitutes a different UUID and gets 409 `KEY_REUSED`. Request 15 reads the current result, normally `SUCCEEDED`. Request 16 releases the pair.
4. Repeat with `--reservex.simulator.scenario=DUPLICATE_SUCCESS` appended to the local JAR command. Inspect the SQL below. The simulator sends the same event twice, then sends the same outcome under a different event ID. Expect one operation, one received result and one duplicate effect for this attempt.

### Other local scenarios

Use a new hold for each scenario. For modes other than the two above, pause after request 14 and poll the Location manually. Request 15 asserts immediate success. The server reads the scenario on startup with the local profile. The browser cannot select a mode, supply an amount or submit a callback.

| Scenario | Simulator operation | What the owner sees |
| --- | --- | --- |
| `SUCCESS` (default) | Captured once | The first GET normally shows SUCCEEDED. |
| `DUPLICATE_SUCCESS` | One capture with repeated delivery | SUCCEEDED with the same amount. |
| `FAILURE` | Declined | FAILED. A fresh key can start a new attempt before expiry. |
| `TIMEOUT` | Captured, reply lost | PENDING. Retrying the same key returns the same receipt. A new key gets 409 while the hold is active. |
| `DELAYED_SUCCESS` | Due three seconds after dispatch | PENDING until the next simulator tick after it becomes due. |
| `LATE_SUCCESS` | Due one second after the original hold deadline | SUCCEEDED can appear after another customer has acquired the seats. |

The API saves the attempt, original response and dispatch request together. After that commit it hands off to the simulator. The simulator writes its own transaction before delivering an internal notification. The dispatch row tracks the handoff. A completed dispatch alone says nothing about callback delivery. A pending attempt can survive a restart. Recovery and booking confirmation belong to M5B.

## Inspect the local results

Run these read-only queries against the demo database. The first shows recent attempts, including ones that never reached the provider. The second should return zero rows. The event counts are separate from seat allocations so a pair of seats cannot double the charge.

```sql
SELECT p.status AS payment, p.amount_paise, s.scenario, s.outcome AS provider,
       e.status AS dispatch, o.status AS order_state, p.applied_at,
       (SELECT count(*) FROM reservex.payment_events m
        WHERE m.payment_id = p.id AND m.disposition = 'RECEIVED') AS first_results,
       (SELECT count(*) FROM reservex.payment_events m
        WHERE m.payment_id = p.id AND m.disposition = 'DUPLICATE_EFFECT') AS repeats
FROM reservex.payments p
JOIN reservex.orders o ON o.id = p.order_id
JOIN reservex.outbox_events e ON e.aggregate_id = p.id AND e.topic = 'PAYMENT_REQUESTED'
LEFT JOIN reservex.simulator_operations s ON s.external_ref = p.provider_ref
ORDER BY p.created_at DESC LIMIT 5;

SELECT order_id FROM reservex.payments
GROUP BY order_id
HAVING count(*) FILTER (WHERE status = 'PENDING') > 1
    OR count(*) FILTER (WHERE applied_at IS NOT NULL) > 1;
```

## Checks performed

| Check | Observed result |
| --- | --- |
| [V6](../../api/src/main/resources/db/migration/V6__payments_simulator_refunds_and_tickets.sql) | Empty install and upgrade from a populated V5 demo passed. Compared all 14 existing application tables and the previous migration records before exercising the new endpoints. |
| [Schema tests](../../api/src/test/java/com/reservex/reservation/PaymentSchemaTests.java) | 15 passed within 145 tests from `./mvnw -o -B -ntp clean verify` in `api/`. Includes amount checks, one pending attempt and one applied capture per order, immutable outcomes, refund and ticket constraints. |
| [Isolated integration suite](../../README.md#run-the-reservation-integration-tests) | All 41 passed. [17 payment tests](../../api/src/test/java/com/reservex/payment/PaymentIT.java) exercised concurrent keys, owner access, tampered input, lock waits, outage and callback rollback, mismatches, duplicates, expiry and resale. The existing 100-buyer race had 1 winner, 99 conflicts and no duplicate owners. |
| Packaged API | All 29 [OpenAPI operations](../openapi.yaml) exercised. Bruno passed 23 checks on 21 requests with the catalog. With an empty catalog, 14 checks passed and nine fixture requests were skipped. All 40 Playwright regression tests passed. |
| Restart after lost reply | Restarted in duplicate-success mode. The original attempt remained PENDING at the same deadline, with one successful simulator operation, zero callback records and no second charge. A fresh hold exercised duplicate delivery separately. |

These checks cover the retry and callback portions of T06. End-to-end T05–T07 also require confirmation, tickets, late-capture refunds and automatic recovery. Here `applied_at` remains empty. A simulated capture never extends a hold or creates a ticket in M5A.
