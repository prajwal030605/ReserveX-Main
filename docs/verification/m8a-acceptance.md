# M8A · Acceptance audit

Of the [16 acceptance scenarios](../../RESERVEX.md#9-acceptance-tests-and-evidence), **14 passed locally, one has partial evidence and one needs a hosted preview**. These are results recorded through M7. The milestone reports describe the runs, including manual restarts. The source links show which parts have automated checks. All money movements used the local simulator.

## Seat selection and expiry

| ID | Prior result | What happened | Evidence and test source |
| --- | --- | --- | --- |
| T01 | Passed | PostgreSQL showed both writers waiting for A6. One buyer got their full pair, either A5/A6 or A7/A6. The other got a 409 naming only A6. No partial group or duplicate owner remained. | [M4B](m4b.md) · [Group race](../../api/src/test/java/com/reservex/reservation/ReservationIT.java) |
| T02 | Passed | At 100, 500 and 1,000 buyers, each run had one winner and 99, 499 and 999 conflicts respectively. All three had zero busy responses, unexpected errors and duplicate owners. The fixture raised the login limit. A separate 100-buyer HTTP run with ordinary limits repeated the 1/99 split. | [M4B](m4b.md) · [Integration test](../../api/src/test/java/com/reservex/reservation/ReservationIT.java) · [M7C](m7c.md) · [HTTP race](../../tests/load/contend.py) · [SQL checks](../../tests/load/invariants.sql) |
| T03 | Passed | Empty, duplicate, seven-seat, mixed-show and blocked selections returned 422. A client price returned 400. No orders or inventory changed. A5 could be held independently on two nights. | [M4B](m4b.md) · [Validation](../../api/src/test/java/com/reservex/reservation/ReservationIT.java) |
| T04 | Passed | With cleanup stopped, checkout kept its deadline across restart. After five minutes the old hold returned 410 and could no longer confirm. Requesting A6/A7 released the expired pair and left A5 free. | [M4C restart](m4c.md) · [Expiry](../../api/src/test/java/com/reservex/reservation/HoldExpiryIT.java) |

## Payment, recovery and entry

| ID | Prior result | What happened | Evidence and test source |
| --- | --- | --- | --- |
| T05 | Passed | The callback waited on a lock until the deadline had been reached. The original buyer got no tickets and one full refund request. Replaying two late notifications left the new owner’s seats intact. T08 checks refund settlement separately. | [M5B](m5b.md) · [Lock wait and replay](../../api/src/test/java/com/reservex/payment/PaymentRecoveryIT.java) |
| T06 | Passed | Retrying the payment with the same key returned the original receipt. Changing the order returned 409. Concurrent callbacks and distinct event IDs yielded one applied capture, two tickets for the pair and one notice. | [M5B](m5b.md) · [Requests](../../api/src/test/java/com/reservex/payment/PaymentIT.java) · [Callbacks](../../api/src/test/java/com/reservex/payment/PaymentRecoveryIT.java) |
| T07 | Passed | The API stopped after two successful charges lost their replies. Restart confirmed the valid pair and queued a refund for the expired seat without issuing a ticket. A second restart changed neither outcome. Pending checkout offered no second charge. | [M5B restart](m5b.md) · [M5C](m5c.md) · [Reconciliation](../../api/src/test/java/com/reservex/payment/PaymentRecoveryIT.java) · [Checkout](../../tests/e2e/tickets.spec.ts) |
| T08 | Passed | The worker stopped after the simulator paid out but before acknowledgement. After the lease expired, retrying with the original provider key left one payout and one acknowledgement. | [M5 restart](m5.md) · [Refund recovery](../../api/src/test/java/com/reservex/payment/RefundRecoveryIT.java) |
| T09 | Passed | Cancellation was allowed one microsecond before and exactly at the cutoff. A later decision failed, including after a lock wait. Retrying whole-order cancellation left one refund, no valid tickets and no active allocations. | [M5](m5.md) · [Cutoff](../../api/src/test/java/com/reservex/payment/CancellationCutoffTests.java) · [Cancellation](../../api/src/test/java/com/reservex/reservation/CancellationIT.java) |
| T10 | Passed | Two simulated scanners submitted one code concurrently. One admitted the guest and the other reported prior use. A different organizer, wrong show and void ticket all failed without revealing customer details. | [M5C](m5c.md) · [Admission](../../api/src/test/java/com/reservex/reservation/AdmissionIT.java) |

## Operations, accessibility and delivery

| ID | Prior result | What happened | Evidence and test source |
| --- | --- | --- | --- |
| T11 | Passed | Self-review, conflicting schedules, another organizer’s edits and suspended access failed. A corrected submission passed review with the reviewer and decision reason recorded. | [M3](m3.md) · [M6](m6.md) · [Moderation](../../api/src/test/java/com/reservex/catalog/ModerationHttpTests.java) · [Ownership](../../api/src/test/java/com/reservex/catalog/CatalogHttpTests.java) · [Suspension](../../api/src/test/java/com/reservex/reservation/OperationsIT.java) |
| T12 | Passed | With Valkey and WebSockets unavailable, polling showed A5 held and later booked. After the API restarted, signing in recovered the same deadline. Checkout waited for confirmation. SQL showed one charge, one allocation and one valid ticket. | [M7C combined drill](m7c.md) · [Polling](../../tests/e2e/live.spec.ts) · [Separate cache outage](../../tests/load/recovery.py) |
| T13 | **Partial** | Chromium covered keyboard purchase, focus, names, refresh during a hold, phone emulation and 200% CSS zoom. The live region changed once at 60 seconds, 15 seconds and expiry. Actual speech and physical phone use remain unverified. | [M5C](m5c.md) · [Timer](../../tests/e2e/reservations.spec.ts) · [Purchase](../../tests/e2e/tickets.spec.ts) |
| T14 | Passed | After the A5/A6 refund settled, the pair contributed 999,800 paise gross, zero net and zero occupied seats. | [M6](m6.md) · [Reporting](../../api/src/test/java/com/reservex/reservation/ReportingIT.java) |
| T15 | Passed | Closing the show stopped holds and admissions. The API restarted with three refunds in progress, including an earlier customer cancellation. All affected orders closed. Three refunds settled once each, with no valid tickets, active allocations or unresolved jobs left. | [M6 restart](m6.md) · [Show cancellation](../../api/src/test/java/com/reservex/reservation/ShowCancellationIT.java) |
| T16 | **Hosted check pending** | Local account and browser tests cover sessions, CSRF protection and private responses. They cannot establish how the preview host forwards cookies, caches responses or handles nested routes. | [M6 limits](m6.md) · [Account API](../../api/src/test/java/com/reservex/account/AccountHttpTests.java) · [Browser](../../tests/e2e/accounts.spec.ts) |

## Remaining checks

- **Accessibility** — Complete a purchase on a physical phone. With a screen reader enabled, verify each control’s name, focus after refresh, spoken seat states and a single audible warning at each timer threshold. Record the device, browser and screen reader.
- **Hosted preview** — Once authorized, sign in through the preview, hard-refresh a nested private route and confirm the session survives. Verify that a write without a CSRF token fails, private responses carry `Cache-Control: no-store`, and logout invalidates the original session. If the proxy breaks cookie forwarding, repeat on the single-origin fallback.
