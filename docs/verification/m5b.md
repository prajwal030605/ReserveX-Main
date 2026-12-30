# M5B · Booking confirmation and recovery

Local checks on 30 December 2026. Java 21, PostgreSQL 17.12, Node 24.22.1 and Chromium. All identities, purchases and refunds were simulated.

## What the payment response means

Run the [local demo](../../README.md#optional-staff-demo) with a disposable catalog and follow the [Bruno sequence](../../README.md#simulate-a-payment). A5 and A6 cost 999800 paise together. Completing the sequence leaves both seats booked.

| Owner’s GET response | Meaning |
| --- | --- |
| PENDING | Stay with this payment ID. A provider reply may be missing. |
| FAILED | The simulator declined. A new attempt needs a fresh key and a still-valid hold. |
| SUCCEEDED with `bookingRef` | The order was confirmed. There is one ticket record for each paid seat. |
| SUCCEEDED with `refundStatus` of QUEUED | The capture could not be applied. A full refund is queued. A late capture cannot reclaim the seats. |

The original POST always replays its 202 receipt after acceptance. The owner polls the Location URL for current status. Other customers get 404. No public callback or scenario selector exists.

## Reproduce the checks

Use the [integration test instructions](../../README.md#run-the-reservation-integration-tests). The command starts disposable PostgreSQL instances. [PaymentIT](../../api/src/test/java/com/reservex/payment/PaymentIT.java) exercises the HTTP flow. [PaymentRecoveryIT](../../api/src/test/java/com/reservex/payment/PaymentRecoveryIT.java) also controls locks, delivery and simulator commits directly.

| Gate | Exercise | Observed result |
| --- | --- | --- |
| T05 | Block an inventory row, start the callback, observe the PostgreSQL lock wait before expiry, then unlock at or after the deadline. Sell the pair to a second buyer and replay two notifications. | Old order expired. Both old allocations were released at the decision time. Zero old tickets. One full queued refund and one refund request event. Both new allocations stayed live. |
| T06 | Replay the same payment, change the order under that key, repeat a success under the same and different event IDs, then race two notifications. | Original receipt returned, changed input refused with 409. One applied capture, two distinct tickets and one notice. A separate additional capture produced one EXTRA_CAPTURE refund. |
| T07 | Interrupt the packaged JVM after two captures with replies lost. Restart after one deadline. Sign in again and replay both original requests. | The valid pair received two tickets and one notice. The expired single seat received no ticket and one queued refund. A second restart preserved those outcomes. A separate lost reply recovered while the server stayed online. |

### Restart drill

1. In a **disposable local catalog**, append `--reservex.simulator.scenario=TIMEOUT` to the local demo JAR command. This mode records a successful simulator operation and withholds its reply. For a manual drill, also use `--reservex.delivery.enabled=false` to pause the scheduled recovery pass until restart.
2. In a local API client follow [Bruno requests 01–14](../../tests/bruno/accounts/). Use a fictional account you can sign into again. Keep its password private. The automated collection generates a new identity each run, so for this drill reuse your own demo session through the hold and payment steps. Keep the payment ID from request 12. Poll its Location URL using the same session. The status should be PENDING. Request 15 in the default collection expects a completed booking.
3. Stop the test API. For the timely case, restart without either flag before expiry. For the expired case, wait until the original five-minute deadline passes first. Sign in again as the same customer, refresh CSRF for writes and read the same URL. Use a fresh pair or a fresh disposable catalog for another run.
4. Check the queries below and restart again. Counts must remain unchanged. With no scheduled pause, a lost reply is normally retried after five seconds. A claim interrupted mid-delivery is eligible for another worker after its ten-second lease expires.

The actual crash check used a forced stop of the isolated Java process after verifying two committed captures, two pending payments and zero callbacks. A local fixture backdated one hold’s creation to leave nine seconds. The five-minute database constraint and the stored deadlines stayed intact.

## How delivery survives interruptions

- [BookingSettlement](../../api/src/main/java/com/reservex/payment/BookingSettlement.java) locks the show, order and inventory. [PaymentCallbacks](../../api/src/main/java/com/reservex/payment/PaymentCallbacks.java) locks the payment and checks the simulator. One PostgreSQL clock sample in the guarded update decides confirmation or expiry. A failed ticket insert rolls back the order, application, tickets, event and queued notice. The simulator retains the capture independently.
- [DeliveryQueue](../../api/src/main/java/com/reservex/payment/DeliveryQueue.java) claims only payment requests and booking notices. It commits the lease before doing work. An expired owner cannot acknowledge a newer claim. Failed work uses exponential backoff, capped at five minutes, and enters DEAD for review after five failures. Notice uniqueness prevents a second notice if acknowledgement is lost.
- [PaymentWorker](../../api/src/main/java/com/reservex/payment/PaymentWorker.java) rechecks on startup and polls while running. It can reopen a completed dispatch with a missing final callback or an older unapplied M5A capture. It consults the existing simulator operation before attempting another dispatch. Refund requests stay queued for M5D.
- [V6.1](../../api/src/main/resources/db/migration/V6_1__booking_decision_timestamps.sql) permits the runtime role to supply creation and update timestamps on ticket and refund inserts. The previous migrations stayed unchanged. Upgrading a V6 demo recovered one existing M5A capture into a booking with two tickets and one notice. A blank installation also reached V6.1.

## Inspect the demo

These read-only queries use the private application schema. Counts are distinct because a payment and a notice can join to multiple seats. The final two queries should return zero rows after recovery settles.

```sql
SELECT o.status, count(DISTINCT o.id) AS orders,
       count(DISTINCT t.id) AS tickets, count(DISTINCT r.id) AS refunds,
       count(DISTINCT n.id) AS notices
FROM reservex.orders o
JOIN reservex.payments p ON p.order_id = o.id AND p.status = 'SUCCEEDED'
LEFT JOIN reservex.order_seats a ON a.order_id = o.id
LEFT JOIN reservex.tickets t ON t.order_seat_id = a.id
LEFT JOIN reservex.refunds r ON r.payment_id = p.id
LEFT JOIN reservex.notifications n ON n.order_id = o.id AND n.kind = 'BOOKING_CONFIRMED'
GROUP BY o.status ORDER BY o.status;

SELECT o.id FROM reservex.orders o
WHERE o.status = 'CONFIRMED' AND (
    (SELECT count(*) FROM reservex.payments p
     WHERE p.order_id = o.id AND p.applied_at IS NOT NULL) <> 1
    OR (SELECT count(*) FROM reservex.order_seats a WHERE a.order_id = o.id) NOT BETWEEN 1 AND 6
    OR EXISTS (
        SELECT FROM reservex.order_seats a LEFT JOIN reservex.tickets t ON t.order_seat_id = a.id
        WHERE a.order_id = o.id AND (a.released_at IS NOT NULL OR t.id IS NULL)
    )
);

SELECT p.id FROM reservex.payments p
LEFT JOIN reservex.refunds r ON r.payment_id = p.id
WHERE p.status = 'SUCCEEDED' AND p.applied_at IS NULL
  AND (r.id IS NULL OR r.amount_paise <> p.amount_paise OR r.currency <> p.currency);
```

The upgraded demo finished with four confirmed pairs, eight tickets, four notices and one expired capture with a queued refund. The separate fresh demo had one confirmed pair and one notice. Both had zero unfinished payment requests or booking notices.

## Regression checks

- Java 21 `./mvnw -o -B -ntp clean verify` in `api/` passed 148 tests. `scripts/toolchain.sh test-holds` passed 52 integration tests. The 100-buyer race produced one winner, 99 conflicts and zero duplicate owners.
- `npm run test:e2e` passed the production build and 40 existing browser checks. All 29 [OpenAPI operations](../openapi.yaml) were exercised. Bruno passed 24 checks across 22 requests with the catalog. With no catalog, 14 checks passed and 10 fixture requests were skipped.
- The pending-payment browser flow, printable QR codes and admission tests belong to M5C. Refund execution and cancellation tests belong to M5D. This report covers the M5B backend portion of T07.
