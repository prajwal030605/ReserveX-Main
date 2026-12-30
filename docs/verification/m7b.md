# M7B · Live seats and recovery

Two people can both select A5. When the first hold commits, the second browser reads the seat map again, marks A5 held and keeps A6 selected. Only the reservation transaction can give someone a seat. A delayed map or a missing update cannot bypass that transaction.

[Run the two-browser demo](../../README.md#try-the-two-browser-demo) · [Desktop before the hold](../screenshots/live-seats-desktop.png) · [Phone after the hold](../screenshots/live-seats-phone.png)

## What travels over the wire

1. On the seat page, Vite proxies a WebSocket upgrade on `/ws/seats?showId=<uuid>` to Spring Boot. The [handshake](../../api/src/main/java/com/reservex/live/SeatSocketConfig.java) requires one exact allowed Origin and one lowercase, hyphenated show UUID. The show must be published, in the future, attached to an approved event and in an active venue. Missing or disallowed origins get 403, malformed queries get 400 and unavailable shows get 404.
2. The subscription stays on that show. It is public and accepts no commands. A client text message closes it with code 1008. At 256 connections the server refuses further upgrades with HTTP 429. A second check closes a racing upgrade with code 1013 if the last slot was taken.
3. A hold, release, expiry, settlement or cancellation publishes a [small event](../../api/src/main/java/com/reservex/live/SeatChanges.java) inside the transaction. The [listener](../../api/src/main/java/com/reservex/live/SeatSocket.java) queues delivery only after commit. A rollback sends nothing.
4. Each text frame contains only `showId`, `type`, `eventId` and `seatIds`. The event ID is a unique notification ID used for duplicate detection. It carries no ordering guarantee. `SEATS_CHANGED` lists affected show seat IDs. `SHOW_CANCELLED` uses an empty list for the whole performance and closes the subscription. Neither message carries account, order, payment or ticket data.
5. The [React hook](../../web/src/reservation/liveSeats.ts) validates the frame, remembers 64 recent IDs and groups changes arriving within 120 ms. It asks `GET /api/v1/shows/{id}/seats` for current availability. Routine public reads omit cookies. A stale response cannot replace a newer read. During an update burst, one read may overtake a slow one. Further messages share a follow-up read.

## When the link fails

A dropped socket immediately marks the map stale and locks submission until a fresh read succeeds. While visible and disconnected, the page checks again 4.5–5.5 seconds after each read. The small random delay spreads requests across clients. Socket retries wait 1, 2, 4, 8, 16 and then 30 seconds. An upgrade has a six-second timeout.

On reconnect or tab return the client checks account and active hold state before showing a refreshed map or resuming checkout. Hiding the page pauses the subscription and polling. A visible, connected tab also makes a safety read after 30 seconds of quiet. None of these actions sends a hold or a payment.

Two delivery threads share a queue of 128 tasks. A full queue can drop a notice. A slow browser can delay others, so keep the independent HTTP refresh. This version targets one API process. Multiple replicas would need shared delivery for immediate updates across replicas. A host without WebSocket forwarding will rely on polling. Hosted routing and multi-instance delivery were outside this local test.

## T12 · Restart during checkout

Ran with PostgreSQL, no Valkey, a fresh local demo and `--reservex.simulator.scenario=DELAYED_SUCCESS`. Use a disposable database and leave enough time on the five-minute hold to sign in again.

1. Open the same night in two browser profiles. Keep a phone-sized guest window on A5 and A6. In the customer window hold A5. The guest saw A5 held and retained A6.
2. Stop the Java process at checkout, leaving Vite and PostgreSQL running. Reload the checkout link. The page offered recovery, with no payment action and no success screen.
3. Restart the API on the same database. Sign back in and resume the order. The original checkout and deadline survived. The guest connection recovered.
4. Submit once. The page showed a pending payment and waited for confirmation. The guest then saw A5 booked. Network inspection counted one hold submission and one payment submission.
5. In this otherwise empty order history the database contained one confirmed order, one active allocation, one applied successful payment, one successful simulated charge, one valid ticket and zero refunds. The [duplicate-owner query](m4.md#check-ownership-during-the-demo) found no duplicate owners across any of the six test databases.

## Checks run locally

| Check | Result |
| --- | --- |
| Java 21 clean Maven verification | 149 passed. Development and test database snapshots matched before and after. |
| [Reservation integration suite](../../README.md#run-the-reservation-integration-tests) | 92 passed on PostgreSQL 17.12, including the 100-buyer race and [six WebSocket tests](../../api/src/test/java/com/reservex/reservation/LiveSeatsIT.java). |
| [Playwright](../../README.md#run-the-browser-and-api-tests) | 56 passed on a fresh demo, one separate live-entry test passed and 20 passed on an empty catalog with 36 fixture-dependent skips. |
| Bruno | 30 checks passed over 28 demo requests. On an empty catalog 15 checks passed and 15 requests were skipped. |
| Connection limit | Opened 256 local subscriptions. The next handshake received 429. Releasing one slot allowed another subscription. |
| Responsive review | Checked 320, 390, 768 and 1440 px. The phone list and desktop map agreed on availability. |

The [five live browser tests](../../tests/e2e/live.spec.ts) include a real hold and release from a separate session. Controlled socket and HTTP responses cover a lost connection, a hidden tab, duplicates, reversed delivery, a late HTTP response and a missing message. In the slow-read test, the first implementation launched seven reads while replies were blocked. The corrected version held at two and made one follow-up read. [Two conflict tests](../../tests/e2e/reservations.spec.ts) deliberately withhold pushes so a stale buyer still reaches the real HTTP 409 path.

The tests used an isolated API on port 8081 with `RESERVEX_ISOLATED_API=1` for Vite, a separate loopback forward on 15433 for Testcontainers and a temporary Bruno collection pointed at the isolated API. The regular [local instructions](../../README.md#run-the-browser-and-api-tests) use port 8080. No migration, cache or hosted service was required.
