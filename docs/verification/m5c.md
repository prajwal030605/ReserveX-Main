# M5C · Checkout, tickets and admission

Verified locally on 30 December 2026 with Java 21, PostgreSQL 17.12, Node 24.22.1 and Chromium. The [two-browser walkthrough](../../README.md#buy-and-check-in) uses fictional accounts and simulated payments.

[Payment](../screenshots/payment-phone.png) · [History](../screenshots/bookings-desktop.png) · [Scanner](../screenshots/check-in-phone.png)

## Results

| Check | Observed result |
| --- | --- |
| `./mvnw -o -B -ntp clean verify` in `api/` | 148 passed, zero failures, errors or skips. |
| `scripts/toolchain.sh test-holds` with Compose stopped | 58 passed, including [six booking and entry tests](../../api/src/test/java/com/reservex/reservation/AdmissionIT.java). For 100 concurrent buyers the database gave one winner, 99 conflicts and zero duplicate owners. |
| [Playwright](../../tests/e2e/tickets.spec.ts) | 43 passed with the standard local catalog and one more with Soundcheck Live and delayed success. The empty catalog ran 20 and skipped 23 fixture-dependent tests. |
| [Bruno](../../tests/bruno/) | 26 checks passed across 24 requests. With no demo catalog, 14 checks passed and 12 requests were skipped. |
| [OpenAPI 1.10.0](../openapi.yaml) | A separate local HTTP run exercised all 35 operations across 182 responses, including validation, authentication, conflicts and cache checks. |
| Database isolation | V1 through V6.1 matched across the two disposable databases and the original pair. Counts and data checksums for the original tables stayed unchanged. |

## Payment recovery

The [payment screen](../../web/src/booking/Payment.tsx) reads the order after submission. Its key combines the order ID with the last failed attempt ID or a first-attempt marker. A definitive failure permits another attempt within the same deadline. An uncertain result retains the key.

- The keyboard purchase held C3 and C4, reloaded, went offline, reconnected and lost the reply after the API accepted the payment. Exactly one POST reached the simulator flow. The owner read confirmed the booking. Each ticket had its own QR and the print page contained only the chosen seat.
- A second test interrupted the request before the server received it. A manual retry after reload used the original key. Controlled browser responses exercised decline, retry, pending, expiry and a queued refund.
- The phone bought A5 and A6 with `DELAYED_SUCCESS`. Both the original checkout link and a reload resumed the pending order. The browser submitted one payment and opened the confirmed receipt.
- A separate `LATE_SUCCESS` run started with a synthetic hold with 13 seconds left. After expiry, the checkout link opened refund progress. SQL showed an expired order, one successful unapplied charge, one queued refund, zero tickets and zero active allocations. Ticket access returned 404. The [recovery tests](../../api/src/test/java/com/reservex/payment/PaymentRecoveryIT.java) also cover interrupted dispatch and capture.

## T10 · Two readers at the door

[Admissions](../../api/src/main/java/com/reservex/ticket/Admissions.java) scopes a scan to the current organizer. The request claim precedes the shared show lock. The command locks the order, inventory row and ticket before reading the database clock. The ticket transition, admission timestamp, actor, audit record and safe retry result commit together.

1. Two authenticated sessions sent the same credential with distinct keys. The test held the inventory lock until PostgreSQL showed both waiting. After release one response was 200 and the other was 409 `ALREADY_USED`. Replaying the winning key returned the saved timestamp with `replayed=true`. There was one audit event.
2. Tests rejected an unauthenticated history read, a foreign order or print link, a different organizer, a customer attempting entry, missing CSRF, a reference alone, a mismatched reference, wrong performance, early and ended shows and a void ticket. Reusing a key for another payload failed. Used, void, expired and cancelled-show tickets exposed no usable code.
3. The phone test denied camera permission, verified focus on manual entry and disabled submission offline. Manual A5 entry succeeded once. It then fed the real A6 QR into the browser through a synthetic video stream. The scanner stopped the track. Losing the successful response and checking the same scan produced **Previous entry**. Neither ticket could be printed after refresh.
4. A separate run in a single rate-limit window returned 404 for 120 invalid codes and 429 for attempt 121. The organizer could still read the show. This in-memory limit applies per API process.

To check the database without displaying admission secrets, run this read-only query in the demo database. Each used ticket should have one matching admission event. The final entry run had three used tickets and three matching events. The query returned no rows.

```sql
SELECT t.id, count(a.id) AS matching_events
FROM reservex.tickets t
LEFT JOIN reservex.audit_log a
  ON a.entity_id = t.id AND a.action = 'CHECK_IN'
 AND a.actor_id = t.used_by AND a.created_at = t.used_at
WHERE t.status = 'USED'
GROUP BY t.id
HAVING count(a.id) <> 1;
```

## T13 · Access and layout

The keyboard path checked Tab order, visible focus, grid arrows, Space, Enter, accessible names, a refreshed hold and purchase at 200% CSS zoom. The [reservation suite](../../tests/e2e/reservations.spec.ts) verified one live-region announcement each at 60 seconds, 15 seconds and expiry. Layout checks covered 1440, 390 and 320 CSS pixels. Browser checks used Chromium touch emulation, a synthetic camera and print media. Physical phone optics, a hardware printer and spoken screen-reader output remain unverified.

## Findings fixed during the run

- Saved hold receipts can predate the optional pending flag. A nullable field keeps those retries readable. The browser takes customers to payment progress while a payment is pending. The API retains its tested release behavior for an undispatched attempt.
- Concurrent simulator submissions could conflict on either the operation key or the unique provider reference. [The ledger](../../api/src/main/java/com/reservex/payment/SimulatorLedger.java) now checks the saved operation after either conflict and rejects a mismatched key, reference, type, amount or currency.
- Reopening a hold after expiry can return 410 while a charge still needs reconciliation. Checkout now reads the order before deciding whether to offer new seats.

Full cancellation and refund execution belong to M5D. This stage only shows the queued refund.
