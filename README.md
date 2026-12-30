# ReserveX

ReserveX is an event booking project about a race between two buyers. Both can select A6. When they ask to hold it, only one should get the seat. If the other buyer requested A6 and A7 together, that buyer should get neither seat and a clear way to try again.

**[Try ReserveX in Delhi](https://reservex-theta.vercel.app/events?city=Delhi)** · [Service status](https://reservex-theta.vercel.app/status) · [Live verification](docs/verification/m8c.md#public-preview)

Pick a show and choose seats. To hold them, create a fictional customer with a unique address ending in `@example.test` and a new demo-only password. Payment and refund are simulated. No card or email access is needed. After inactivity, allow about a minute for the API to wake and select **Try again**. The current listings have fixed dates. The last sale closes on 13 January 2027 at 18:55 IST.

**M8C · Public customer preview** — Customers can [find a show](#find-an-event-without-signing-in), [watch seats change](#try-the-two-browser-demo), [buy and print tickets](#buy-and-check-in) and [cancel a whole booking](#cancel-a-booking). Use the [local demo](#try-a-clean-demo) for staff roles. Organizers can admit each seat once, [check sales](#read-a-show-report) and export attendees. Admins can [trace orders and recover failed jobs](#run-operations).

[Live seat map](docs/screenshots/live-seats-desktop.png) · [A5 held and A6 still selected on a phone](docs/screenshots/live-seats-phone.png) · [How recovery works](docs/verification/m7b.md)

[Valkey comparison](docs/verification/m7c.md) · The normal app keeps PostgreSQL alone. With 50 local browsing users, median listing p95 was 9.57 ms on PostgreSQL and 13.61 ms with Valkey. All six trials passed the correctness checks. [Run the experiment](tests/load/README.md#compare-valkey-with-the-normal-catalog).

[Earlier M7A baseline](docs/verification/m7a.md) · Three trials with 50 browsing users measured a listing p95 of 7.76–9.41 ms. A separate race for A5 produced one hold and 99 expected conflicts across 100 buyers. [Run it locally](tests/load/README.md).

[Organizer report](docs/screenshots/analytics-desktop.png) · [Admin overview](docs/screenshots/admin-overview.png) · [Payments on phone](docs/screenshots/admin-payments-phone.png) · [M6 verification](docs/verification/m6.md)

[Watch a purchase and cancellation](docs/verification/m5-demo.webm) · [Cancellation on phone](docs/screenshots/cancellation-phone.png) · [Refund receipt](docs/screenshots/refund-desktop.png) · [Verification through M5](docs/verification/m5.md)

[Payment on phone](docs/screenshots/payment-phone.png) · [Booking history](docs/screenshots/bookings-desktop.png) · [Check-in on phone](docs/screenshots/check-in-phone.png) · [M5C verification](docs/verification/m5c.md)

[Seat map](docs/screenshots/seats-desktop.png) · [Phone conflict](docs/screenshots/seat-conflict-phone.png) · [Active hold](docs/screenshots/hold-phone.png) · [Expired hold](docs/screenshots/hold-expired-phone.png) · [Verification through M4](docs/verification/m4.md)

[Discovery on desktop](docs/screenshots/discovery-desktop.png) · [Discovery on phone](docs/screenshots/discovery-phone.png) · [Filters](docs/screenshots/filters-phone.png) · [Show picker](docs/screenshots/event-detail-desktop.png) · [Phone details](docs/screenshots/event-detail-phone.png)

[Organizer preview](docs/screenshots/organizer-desktop.png) · [Admin review](docs/screenshots/admin-review-desktop.png) · [Phone review](docs/screenshots/admin-review-phone.png)

[Sign in](docs/screenshots/sign-in-desktop.png) · [Registration](docs/screenshots/register-phone.png) · [Workspace switcher](docs/screenshots/workspaces-phone.png) · [Database outage](docs/screenshots/database-outage-phone.png)

### Try a clean demo

From the Git root, use JDK 21, Node.js 24.22.1 with npm, Git, curl, OpenSSL and Docker Compose. On the tested Apple Silicon setup, [start ReserveX’s dedicated Colima VM](#1-start-postgresql) with `scripts/toolchain.sh start`. Then run one command.

```sh
./scripts/demo.sh --monitor
```

Open [ReserveX](http://127.0.0.1:4180/) and sign in as `customer.one@demo.reservex.test`. Use the private password file named in the terminal. [Grafana](http://127.0.0.1:3300/d/reservex-local/) uses `admin` and a separate password file. For just the app, omit `--monitor`. **Ctrl+C discards this demo**, including the database and credentials.

[See the dashboard](docs/screenshots/local-monitoring.png) · [Startup and test results](docs/verification/m8a.md) · [T01–T16 audit](docs/verification/m8a-acceptance.md) · [GitHub checks](https://github.com/prajwal030605/ReserveX-Main/actions/workflows/ci.yml)

The public preview uses Vercel for the frontend, Render for the Spring API and Supabase for PostgreSQL. Seat availability refreshes about every five seconds while the page is visible and online. The local demo uses WebSockets. Both versions check availability in PostgreSQL when the customer requests a hold.

For development with persistent data, [start the backend](#run-the-backend) with the [optional local demo](#optional-staff-demo) for example listings. Then [start the web app](#run-the-web-app).

## Run the backend

### 1. Start PostgreSQL

The tested setup is an Apple Silicon Mac with Git, JDK 21, Colima, the Docker CLI, Docker Compose and OpenSSL. Start in the ReserveX Git root. The first run downloads a Linux VM image and PostgreSQL 17.12. No Supabase account or hosted database is needed.

```sh
scripts/toolchain.sh start
scripts/toolchain.sh db-up
```

The [Compose service](infra/compose.yaml) listens on `127.0.0.1:15432`. The [bootstrap script](infra/bootstrap.sql) sets up database logins and a separate test database. The setup generates private password files under `~/.reservex/`. Keep them with the local installation and out of Git. If upgrading from M1A, compare the VM’s existing port rules with [the new rules](infra/lima-override.yaml) before replacing any custom settings.

Run `scripts/toolchain.sh db-up` when upgrading from M5A too. It generates a private ticket signing key once in `~/.reservex/db/reservex.tickets.signing-key`. Keep this file with the database backup and outside Git. Restore the same key for existing tickets. The setup refuses to replace a missing key when the local development database contains issued tickets.

### 2. Build, test and run

The [Maven Wrapper](api/.mvn/wrapper/maven-wrapper.properties) downloads Maven 3.10.3 on first use. These commands select Java 21 without changing the default JDK.

```sh
cd api
JAVA_HOME="$(/usr/libexec/java_home -F -v 21)" ./mvnw clean verify
/usr/libexec/java_home -F -v 21 --exec java -jar target/reservex-api-0.0.1-SNAPSHOT.jar
```

If your terminal already uses JDK 21, the two commands inside `api/` are `./mvnw clean verify` and `java -jar target/reservex-api-0.0.1-SNAPSHOT.jar`.

Check for 177 tests with zero failures, errors or skips and `BUILD SUCCESS`. These Java tests use `reservex_test`. Schema checks roll back. HTTP and concurrency tests remove their own committed fixtures. The JAR uses `reservex`. The [92 reservation, payment, entry, refund, reporting, operations and live seat integration tests](#run-the-reservation-integration-tests) run separately with Compose stopped.

Flyway runs [V1 · identity](api/src/main/resources/db/migration/V1__users_and_roles.sql), [V2 · venues and catalog](api/src/main/resources/db/migration/V2__venues_and_catalog.sql), [V3 · shows and inventory](api/src/main/resources/db/migration/V3__shows_and_inventory.sql), [V4 · orders and allocations](api/src/main/resources/db/migration/V4__orders_and_allocations.sql), [V5 · retries, queued work, notices and audit](api/src/main/resources/db/migration/V5__idempotency_outbox_notifications_and_audit.sql), [V6 · payments, simulator, refunds and tickets](api/src/main/resources/db/migration/V6__payments_simulator_refunds_and_tickets.sql), [V6.1 · decision time permissions](api/src/main/resources/db/migration/V6_1__booking_decision_timestamps.sql), [V7 · reporting indexes](api/src/main/resources/db/migration/V7__show_reporting_indexes.sql) and [V8 · trigger search paths](api/src/main/resources/db/migration/V8__pin_trigger_search_paths.sql) in order. It skips versions already installed.

V3 uses the PostgreSQL [btree_gist extension](https://www.postgresql.org/docs/17/btree-gist.html) for the venue schedule constraint. The local PostgreSQL image includes it. The migration login installs it automatically. The runtime login stays restricted.

### 3. Check database readiness

After `Started ReserveXApplication`, open a second terminal at the repository root.

```sh
scripts/toolchain.sh db-history
curl -i --max-time 10 http://127.0.0.1:8080/api/v1/health
```

Expect nine successful SQL migrations, versions 1 through 6, 6.1, 7 and 8. The [health endpoint](api/src/main/java/com/reservex/health/HealthController.java) runs `SELECT 1` through the application's connection pool. A successful query returns HTTP 200 with `{"status":"UP","database":"UP"}`. Both success and failure responses set `Cache-Control: no-store` so clients get a fresh result. The root path `/` still returns 404.

You can also open [tests/bruno](tests/bruno/) as a collection in Bruno and send **Check database readiness**. It checks the healthy response and the cache policy on port 8080.

## Run the web app

Leave the JAR running on **8080**. In a second terminal at the repository root, use Node.js 24.22.1. With NVM installed, `nvm use` reads [.nvmrc](.nvmrc). Skip that command if the selected Node version already matches. The root npm workspace installs the frontend and test tools from one lockfile.

```sh
nvm use
npm ci
npm run dev
```

Open [ReserveX on port 5173](http://127.0.0.1:5173/). The home page starts in Delhi. A new default database has no events. Visit [System status](http://127.0.0.1:5173/status) for **All systems ready** and **Check again**. The [Vite proxy](web/vite.config.ts) forwards `/api` and WebSocket upgrades for `/ws/seats` to Spring Boot. PostgreSQL credentials stay on the server.

## Find an event without signing in

1. With the [local demo](#optional-staff-demo) on a fresh catalog, open [the Delhi guide](http://127.0.0.1:5173/). Find **Midnight Frequencies** and four other events. Only approved events with future published performances are public. An existing M3A or M3B draft stays private until [reviewed](#review-an-event-in-two-browsers).
2. Enter **Riverlight** in the search box and press Enter. **Filters** accepts city, category, show date and a price range in rupees. Try ₹1,000–₹2,500. The card starts at ₹2,499 because there is a real ticket in that range. A gap such as ₹1,200–₹1,500 returns no match. **Clear filters** opens [all cities](http://127.0.0.1:5173/events).
3. Open the event. Compare the two nights. Each has 59 unblocked seats including two wheelchair spaces. Use the arrow keys to change nights, reload or share the link. **Back to events** preserves the search. The venue clock determines the calendar day, even when the browser is in another time zone.
4. Try **Rooftop Sessions** before its sales window or try an unknown event URL. Closed and unavailable choices cannot be selected. Active holds reduce the available count. Expiry and release return seats to the public view. Playwright also exercises a controlled sold-out response.

Try the same public API directly while the JAR runs.

```sh
curl -fsS 'http://127.0.0.1:8080/api/v1/events?city=Delhi&q=Riverlight&category=CONCERT&minPaise=100000&maxPaise=250000'
```

Follow `GET /api/v1/events/{id}` with the returned event ID. The [OpenAPI file](docs/openapi.yaml) documents the filters and fields. Each card uses the next matching show with sales still open or opening later. Price bounds apply to one available seat in that show. Results sort by start and event ID. Keep the same search when passing `nextCursor` as `cursor` for the next page. Details also show closed sales until the performance starts. The browser uses five local [photos](web/public/events/) from the approved ReserveX Stitch designs.

## Try accounts and permissions

1. Open [My account](http://127.0.0.1:5173/account) while signed out. The page asks you to sign in. Select **Create account**. Choose a fictional name, a unique address ending in `@example.test` and a disposable 15–128 character password.
2. Sign in with that password. Your account has only the **Customer** workspace. Reload to check the session survives a page refresh.
3. Visit the [organizer workspace](http://127.0.0.1:5173/account?workspace=ORGANIZER). The API returns **403** because the signed-in customer lacks that role. Return to your account and sign out. A new request to [the profile endpoint](http://127.0.0.1:5173/api/v1/me) now returns **401** because there is no signed-in session.

The session expires after 30 minutes of inactivity or an API restart. Accounts persist in PostgreSQL. The login limit is five attempts per email in one minute, reset on success, plus 60 requests per source address per minute. The local proxy shares an address. These counters live in one Java process.

### Optional staff demo

The default profile disables the reserved demo logins. To enable them locally, stop the JAR and run the following in **zsh** from `api/`. Enter a private demo-only password of 15–128 characters at the hidden prompt. Keep it for later runs. Seeding creates missing accounts and leaves existing passwords and roles intact.

```sh
read -rs 'demo_password?Local demo password ' && echo
RESERVEX_DEMO_PASSWORD="$demo_password" /usr/libexec/java_home -F -v 21 --exec java -jar target/reservex-api-0.0.1-SNAPSHOT.jar --spring.profiles.active=local
unset demo_password
```

| Local sign-in | Workspaces |
| --- | --- |
| `customer.one@demo.reservex.test`, `customer.two@demo.reservex.test` | Customer |
| `organizer.one@demo.reservex.test`, `organizer.two@demo.reservex.test` | Customer and Organizer |
| `admin@demo.reservex.test` | Admin |

Open **My account** and select **Organizer** or **Admin**. Each workspace checks the session's current permissions. The local profile seeds the first organizer only when their catalog is empty and sample slugs are unused. It submits five new sample events for approval by the demo admin and returns a sixth for revision. Subsequent starts preserve existing data and dates. Restarting in the default profile disables demo logins. Previously approved public events stay visible. Keep the local profile and password off hosted systems.

## Review an event in two browsers

Use the [optional staff demo](#optional-staff-demo) and keep the Vite app running. Use a separate browser profile or private window for the administrator so the two accounts have independent sessions.

1. Sign in as `organizer.one@demo.reservex.test`. In [Events](http://127.0.0.1:5173/organizer), choose **New event**. Give it a unique title and description, save a draft and add a show at an unused future time. Choose a sales window that includes today. [Venues](http://127.0.0.1:5173/organizer/venues) also lets you build a hall, preview seat labels and mark wheelchair spaces.
2. Check the venue-local times, section prices and blocked seats. Select **Submit for review**. The listing and shows are locked for editing.
3. In the second browser, sign in as `admin@demo.reservex.test`. In the [review queue](http://127.0.0.1:5173/admin/events), open the event. Enter a reason such as “Please add the running time.” Choose **Request changes** and **Confirm rejection**.
4. Reload the event in the organizer browser. Choose **Revise draft**, update the description and **Save draft**. Adjust any shows before choosing **Resubmit for review**.
5. Refresh the admin queue. Check the revised description, enter a reason and choose **Approve**, then **Confirm publication**. Reload the organizer page to see **Shows published**. A stale decision requires reloading the latest version.
6. Open [the public list](http://127.0.0.1:5173/events) in a signed-out browser and search for the venue. The listing now appears with its published price and date. An earlier draft, pending submission or rejected version returns 404 on the public detail route.

An administrator cannot review their own submission. If another event wins the same venue slot, the entire submission stays in review. Request changes so the organizer can reschedule. Each event stores its latest decision, reason, reviewer and time. A later decision replaces those fields. Historical audit records are planned separately.

These actions persist locally. To repeat the exercise after publication, create a new draft and choose an unused slot. The automated Java tests use their own fixtures and leave your catalog alone.

## Inspect a venue and two shows

Use the [optional staff demo](#optional-staff-demo) with the web app running. The default profile creates no demo accounts or events.

1. Sign in as `organizer.one@demo.reservex.test`. In the same browser, open [my venues](http://127.0.0.1:5173/api/v1/organizer/venues) and [my events](http://127.0.0.1:5173/api/v1/organizer/events). These links return JSON. Append `/` followed by the item's `id` to each URL to read its details.
2. **Riverlight Hall, Delhi** has 60 seats. Rows A–B cost ₹4,999, C–D ₹2,499 and E–F ₹999 in both performances. A5 and A6 straddle the aisle. C3 and C4 are together. F1 and F2 are wheelchair spaces. F10 is blocked.
3. **Midnight Frequencies** has two shows seven and eight days after seeding, both at 7:30 PM local time. Compare A5 in each show's `seats` array. Its physical `seatId` matches, while each performance has its own inventory `id`. Prices use integer paise, so ₹4,999 appears as `499900`.
4. Copy the event detail URL. Sign out, sign in as `organizer.two@demo.reservex.test` and open it again. Expect 404. A customer gets 403 on the organizer list and a signed-out visitor gets 401.

The [OpenAPI file](docs/openapi.yaml) describes all 52 API operations, including organizer workflows and guarded admin actions. Send the session cookie, current CSRF token and allowed origin on writes. Use the latest event `version` for edits, show configuration, submissions and decisions. A stale version returns 409. Send UTC timestamps ending in `Z` and one positive price per section. Close sales at least five minutes before the show. A failed change rolls back the whole transaction.

To keep seat references stable, replace a layout only before configuring shows. For a revised layout, create another venue and move the draft show to it with its new section prices and blocked seat IDs. To repeat the tests without resetting your own catalog, run the following from `api/` on Java 21. The tests create and clean up isolated fixtures.

```sh
./mvnw -o -B -ntp -Dtest=CatalogSchemaTests,CatalogHttpTests,DemoCatalogTests,ModerationHttpTests,DiscoveryHttpTests test
```

## Test the seat ownership rule

Two customers request A5 for the same performance. The [race test](api/src/test/java/com/reservex/reservation/AllocationRaceTests.java) waits until PostgreSQL reports that the second insert is blocked by the first. If the first buyer commits, the second transaction rolls back. If the first buyer rolls back, the waiting buyer can commit. An explicit release frees A5 and keeps the first buyer's original price and seat label.

With PostgreSQL running and Java 21 selected, run the 62 reservation checks from `api/` after the initial build.

```sh
./mvnw -o -B -ntp -Dtest=OrderSchemaTests,AllocationRaceTests,OperationsSchemaTests test
```

[See the M4A verification record](docs/verification/m4a.md) for the two migration paths, recovery check and SQL query for duplicate owners.

## Try the two-browser demo

1. Start the [local demo](#optional-staff-demo) and [web app](#run-the-web-app). Open the Delhi guide in two separate profiles, for example a regular window and a private window. Two tabs sharing cookies represent one customer.
2. In each window open **Midnight Frequencies**, select the same night and choose **Choose seats**. Use **Sign in to hold seats** with the two different demo customers. After sign-in the app checks the latest availability. A customer with an existing hold for this show returns to checkout.
3. Select A5 and A6 in both windows before submitting either. The total is ₹9,998 and the two seats sit across the aisle. Use the map with arrow keys and Space or switch to the list and choose a section and row. Only the map pans. For adjacent seats try C3 and C4.
4. Keep both windows visible. With **Live updates** showing, press **Hold 2 seats** in the first window. The first customer sees a fixed deadline. The second sees A5 and A6 change to **Held** automatically. If both submit before the update arrives, only one gets the pair. The other sees a conflict.
5. Reload checkout or follow **My account** → **Resume hold**. The original expiry stays fixed. Choose **Release seats**. Both become available again. Repeat with only A5 in the first window and both seats selected in the second. The second customer keeps A6 selected and can add another available seat.
6. Leave a hold open for five minutes. At expiry choose **Choose seats again**. Opening a fresh expired receipt link returns to events because the expired response omits the previous receipt. Use [the database checks](docs/verification/m4.md#check-ownership-during-the-demo) to inspect ownership.

The initial list uses the same seat records as the map. Switching views or rows preserves choices. The command sends only seat and show IDs, the request key and normal session protections. A timed-out write triggers a read. If a hold exists the browser opens it. Otherwise an explicit retry of the unchanged selection on that screen reuses the original key.

A WebSocket message tells the browser to read the map again. PostgreSQL decides each hold. If the connection drops, the page marks the map stale and pauses submission until a fresh read succeeds. It then checks about every five seconds while visible. Reconnecting triggers another full read. See the [protocol and restart drill](docs/verification/m7b.md).

## Hold and release seats

Use the [local demo](#optional-staff-demo) with a disposable catalog. Run [Bruno](tests/bruno/) in order with cookies enabled. The account requests register a synthetic customer. [Find the demo](tests/bruno/accounts/07-find-demo.bru) starts the reservation example. It finds Riverlight Hall, reads the public seating plan, holds A5 and A6 for ₹9,998, retries them in reverse order, checks a key conflict, simulates a payment and verifies that the confirmed booking cannot be released as a hold. The collection then cancels the booking, retries the same request and checks the refund status. Allow both seats to become available before repeating.

| Request under `/api/v1` | What to look for |
| --- | --- |
| `GET /shows/{id}/seats` | Use the performance-specific IDs from this response. It includes the public event, venue, time zone and cancellation cutoff for direct links. States are AVAILABLE, BLOCKED, HELD or BOOKED. The API hides the occupant. |
| `POST /reservations` | Send only `showId` and `showSeatIds` with a new `Idempotency-Key`. One to six distinct seats succeed together. A 201 response gives the price in paise, original deadline and a Location link. |
| `GET /me/holds` and `GET /reservations/{id}` | Resume an open hold or follow the Location link for current status. Use the server time for the countdown. |
| `DELETE /reservations/{id}` | Release every seat in the owned hold. Repeating the release returns 204 and leaves a later buyer untouched. |

Every write needs the expected Origin and current session CSRF token. Retry a timeout with the same key. On `SEAT_CONFLICT` use `conflictingSeatIds` to identify the disputed seats. A changed selection needs a new key. Reads exclude active holds and confirmed seats from availability.

### When the five minutes end

Refresh, signing back in and replaying the same request preserve the original deadline. A replay returns the original receipt. Follow its Location link for the current state. Once the PostgreSQL clock reaches the deadline, the hold disappears from `GET /me/holds`. Its owner's GET or DELETE returns 410 `HOLD_EXPIRED`.

A new hold request can reclaim the customer's elapsed hold for that show and any expired groups occupying its requested seats. For example, a request for A6/A7 can expire a previous A5/A6 hold. Both old allocations are released, so A5 is available to others. Each expired order keeps its history and records one `HOLD_EXPIRED` event.

The [scheduled worker](api/src/main/java/com/reservex/reservation/HoldExpiryWorker.java) checks up to 25 candidates at a time, waiting five seconds between batches by default. Set `--reservex.expiry.enabled=false` on the JAR to test recovery without it. Omit that flag when restarting normally. The worker interval is independent of the five-minute customer deadline.

## Buy and check in

For the shortest local walkthrough, start the [staff demo](#optional-staff-demo) on an empty demo catalog. Add `--reservex.demo.entry=true --reservex.simulator.scenario=DELAYED_SUCCESS` to the JAR command. The local seed adds **Soundcheck Live** at Riverlight Hall, starting 50 minutes after setup. Sales close after 45 minutes. Existing catalogs retain their original shows and times. You can also schedule and approve a new performance through the [organizer and admin workspaces](#review-an-event-in-two-browsers).

1. Find **Soundcheck Live** as the first demo customer. Hold A5 and A6 for ₹9,998. Reload checkout to verify the original deadline and read the cancellation cutoff. Choose **Continue to payment**, then **Simulate payment**. No card details or money are involved.
2. Refresh while payment is pending. **Check payment status** reads the same order. You can also return through **My account** → **My bookings**. A booking reference appears only after the server confirms the purchase. A late capture appears under **Payments** with its refund status and no tickets.
3. Open **View tickets**. Each seat has its own QR, ticket reference and private manual code. Open **Print seat A5** and use the browser’s print command for a single ticket. Never share a real admission code, QR, screenshot or printout publicly.
4. In a separate browser session, sign in as the first organizer. Open **Organizer** → **Soundcheck Live** → **Check in**. Scan one QR or paste the corresponding **Manual entry code** without giving camera permission. The optional ticket reference must match and cannot admit anyone by itself.
5. Choose **Next ticket** and repeat the scan. Expect **Already used** and the original entry time. A lost response offers **Check same scan**. A replay displays **Previous entry** and never authorizes a second admission. Refresh the customer’s tickets. The used seat no longer offers a code or print link. The other seat still works.

Entry requires a live server from one hour before the start until the show ends. The browser decodes camera frames locally. The [verification record](docs/verification/m5c.md) covers concurrent scans, printer output, payment recovery and the limits of the browser checks.

## Simulate a payment

With the local demo running in its default success mode, run the [Bruno collection](tests/bruno/). Requests 12–19 demonstrate the payment flow. No funds move. Never supply payment details.

1. [Start](tests/bruno/accounts/12-payment.bru) with `POST /api/v1/payments`, the customer session, Origin, CSRF token and an `Idempotency-Key`. Send only `orderId` from the hold. The server checks ownership, the group price and the remaining time. A5 and A6 cost 999800 paise together.
2. The 202 receipt says `PENDING`. [Repeat the same command](tests/bruno/accounts/13-retry-payment.bru) to get the same ID and receipt. Changing the order under that key returns 409 `KEY_REUSED`.
3. Follow the response’s Location with [GET](tests/bruno/accounts/15-payment-status.bru). A simulated capture has status `SUCCEEDED`. A `bookingRef` means the order was confirmed. A late or extra capture starts a separate refund. Follow `refundStatus` on that payment. If the status is `PENDING`, poll this same payment. Only a definitive `FAILED` permits a fresh attempt before expiry.
4. Try [releasing the hold](tests/bruno/accounts/16-release.bru). A confirmed order returns 409 `NOT_A_HOLD`. [Read the order](tests/bruno/accounts/17-booking.bru) to verify its original seats and `CONFIRMED` status. Open [history](tests/bruno/accounts/18-history.bru) and [the booking receipt](tests/bruno/accounts/19-receipt.bru) to compare the order and payment states. The collection never fetches admission codes.

To try repeated callbacks, append `--reservex.simulator.scenario=DUPLICATE_SUCCESS` to the JAR command in the [local demo](#optional-staff-demo). See [M5B verification](docs/verification/m5b.md) for timeouts, crash recovery and the SQL checks. The booking transaction issues ticket records and queues a notice. The worker delivers the in-app notice.

## Cancel a booking

Use **Midnight Frequencies** with a published show at least 24 hours away. Soundcheck Live is already inside the cutoff.

1. Buy A5 and A6. Open **Booking details** → **Cancel booking**. Check both seat labels and ₹9,998. **Keep booking** or Escape leaves both tickets valid.
2. **Confirm cancellation** releases both seats and voids both tickets together. Reopen **My bookings** → **Cancelled** to check the refund. The purchase stays recorded as successful even after the full refund completes. No admission or print code remains available.
3. Try the [cancellation request](tests/bruno/accounts/20-cancel.bru) in Bruno. The owner sends `POST /api/v1/bookings/{id}/cancel` with the session, Origin, CSRF token, an `Idempotency-Key` and `{"confirm":true}`. [Repeat the request](tests/bruno/accounts/21-retry-cancel.bru) with the same key to recover the original queued receipt. [Read the booking](tests/bruno/accounts/22-refund-status.bru) for current progress.

To interrupt the first refund reply locally, append `--reservex.simulator.refund-scenario=TIMEOUT` to the JAR command. The worker looks up the existing operation before retrying. Use `FAIL_ONCE` for a refusal followed by a successful retry. A confirmed refusal permits a new operation key. After five failed deliveries automatic retries stop. An unknown outcome shows **Refund needs review**. A definitive refusal shows **Refund failed**. Neither outcome reopens the booking. See [refund recovery checks](docs/verification/m5.md).

## Run the reservation integration tests

After the first local setup, leave the ReserveX VM running, stop the JAR and finish other database work. The dedicated VM forwards only one loopback port. The test command refuses to start while that port is occupied.

```sh
scripts/toolchain.sh db-down
scripts/toolchain.sh test-holds
scripts/toolchain.sh db-up
```

Testcontainers starts isolated PostgreSQL 17.12 databases, applies V1–V8 and removes the containers on normal completion. The suite runs 24 reservation, [17 payment](api/src/test/java/com/reservex/payment/PaymentIT.java), [11 recovery](api/src/test/java/com/reservex/payment/PaymentRecoveryIT.java), [six booking and admission checks](api/src/test/java/com/reservex/reservation/AdmissionIT.java), [six cancellations](api/src/test/java/com/reservex/reservation/CancellationIT.java), [four refund recovery tests](api/src/test/java/com/reservex/payment/RefundRecoveryIT.java) and [one scheduled retry](api/src/test/java/com/reservex/payment/RefundWorkerIT.java). It also runs [four reporting checks](api/src/test/java/com/reservex/reservation/ReportingIT.java), [five account, attendee and notice checks](api/src/test/java/com/reservex/reservation/OperationsIT.java), [four show cancellation checks](api/src/test/java/com/reservex/reservation/ShowCancellationIT.java) and [four recovery checks for admins](api/src/test/java/com/reservex/payment/AdminRecoveryIT.java). [Six live seat checks](api/src/test/java/com/reservex/reservation/LiveSeatsIT.java) cover subscription rules and delivery after commit. The saved Compose volume is separate. Run `scripts/toolchain.sh db-up` to restore the development service even if a test fails. See [M4B](docs/verification/m4b.md) for T01–T03 and the duplicate-owner query, and [M4C](docs/verification/m4c.md) for T04, a real five-minute run and scheduled cleanup.

## Run the browser and API tests

Keep the backend and database running. From the repository root with the same Node version, install Playwright's Chromium headless shell once, then run the tests.

```sh
npx playwright install chromium --only-shell --no-remove
npm run test:e2e
```

The test command type-checks and bundles the app, starts a local preview on **4173**, then stops that preview. The real API must be available. Without the demo password, 20 checks run and 36 require local fixtures. The live seat, ticket, cancellation, reporting and operations suites disable screenshots, traces and video. Other failure screenshots stay in `tests/e2e/test-results/`.

For **56 browser tests**, run the API with the local profile, a fresh standard demo catalog, the default success scenario and no optional entry show. The three seeded discovery tests expect both Riverlight nights to be on sale, with Rooftop Sessions still upcoming. The four staff tests publish a fictional event in an isolated venue. The 13 [reservation checks](tests/e2e/reservations.spec.ts) use the demo customers. The [five live seat tests](tests/e2e/live.spec.ts) cover changes from a second session, disconnects, old responses, bursts and lost messages. The [purchase tests](tests/e2e/tickets.spec.ts) book C3, C4 and B8. The [two cancellation tests](tests/e2e/z-cancellation.spec.ts) include a purchase and release of A8 and A9 on the second night. The [analytics checks](tests/e2e/analytics.spec.ts) read one owner's show and the [operations checks](tests/e2e/zz-operations.spec.ts) exercise account recovery, export and a separate purchase and release of A1 and A2 on the second night. Keep the default single worker so discovery counts and holds do not interfere. Run on a disposable local database with no active demo holds. Supply the same private password in a second zsh terminal.

```sh
read -rs 'demo_password?Local demo password ' && echo
RESERVEX_DEMO_PASSWORD="$demo_password" npm run test:e2e
unset demo_password
```

Run the **57th test** separately against a fresh [entry demo](#buy-and-check-in) using both flags shown there. Before unsetting the password, run `RESERVEX_ENTRY_DEMO=1 RESERVEX_DEMO_PASSWORD="$demo_password" npm run test:e2e -- tickets.spec.ts --grep "Live entry"`. This phone test buys and redeems A5 and A6 at Soundcheck Live.

The [staff tests](tests/e2e/moderation.spec.ts) exercise submission, revision, approval and guest discovery in separate sessions. The [discovery tests](tests/e2e/discovery.spec.ts) include keyboard navigation, date and price matching, slow and failed reads, stale links and sales deadline refresh. The interruption, sold-out and deadline scenarios use controlled browser responses.

Run [the Bruno collection](tests/bruno/) in order with cookies enabled. With the demo pair available it runs 30 checks across 28 requests. An empty catalog runs 15 checks and skips 15 demo requests. The [accounts folder](tests/bruno/accounts/) uses a random fictional customer with a temporary password in memory. Browser and Bruno tests create data in the database used by the running API. They never delete existing accounts. See the [M3 verification record](docs/verification/m3.md) for earlier local checks.

## Verify recovery

**API outage.** With [System status](http://127.0.0.1:5173/status) open, stop the JAR with **Ctrl+C**. Select **Check again**. The API shows **Unavailable** and PostgreSQL shows **Unknown**. Restart the JAR from step 2, wait for startup and select **Try again**. Both rows should return to **Up**.

**Database outage.** Leave the API running. This interrupts both local ReserveX databases, so finish any tests first. Run the commands from the repository root. Select **Check again** after stopping the database and **Try again** after restarting it.

```sh
scripts/toolchain.sh db-down
curl -i --max-time 10 http://127.0.0.1:8080/api/v1/health
scripts/toolchain.sh db-up
curl -i --max-time 10 http://127.0.0.1:8080/api/v1/health
```

The first request should return HTTP 503 with `Retry-After: 5`. The API is reachable, so the page identifies the database problem. The `application/problem+json` response includes the code `DATABASE_UNAVAILABLE` and a `requestId` you can find in the API log. The second request should return 200 without restarting Java. PostgreSQL must be available when the API first starts so Flyway can validate the schema.

## Stop without losing data

Press **Ctrl+C** in the Vite and Java terminals. The local web app expects the API on port 8080. If a required port is busy, check which app owns it before stopping anything.

From the repository root, remove the running container and stop the VM. The named volume keeps PostgreSQL data between runs.

```sh
scripts/toolchain.sh db-down
scripts/toolchain.sh stop
```

If a later build cannot connect, repeat step 1. Keep applied migration files unchanged and add a new version for schema changes.

## Where to look

| Path | Purpose |
| --- | --- |
| [api/src/main/](api/src/main/) | [Spring Boot entry point](api/src/main/java/com/reservex/ReserveXApplication.java) and [local settings](api/src/main/resources/application.properties). |
| [api/src/test/](api/src/test/) | [PostgreSQL constraints and privileges](api/src/test/java/com/reservex/IdentitySchemaTests.java) and [HTTP tests](api/src/test/java/com/reservex/ReserveXApplicationTests.java). |
| [api/src/main/java/com/reservex/reservation/](api/src/main/java/com/reservex/reservation/) | Availability, holds, replay, release, expiry and bounded retries. |
| [api/src/test/java/com/reservex/reservation/](api/src/test/java/com/reservex/reservation/) | Database rules and [authenticated reservation races](api/src/test/java/com/reservex/reservation/ReservationIT.java). |
| [api/src/main/java/com/reservex/account/](api/src/main/java/com/reservex/account/) | Session security, registration, profile permissions and [account tests](api/src/test/java/com/reservex/account/AccountHttpTests.java). |
| [api/src/main/java/com/reservex/catalog/](api/src/main/java/com/reservex/catalog/) | Venues, performances, inventory, moderation, [public search](api/src/main/java/com/reservex/catalog/Discovery.java) and [tests](api/src/test/java/com/reservex/catalog/). |
| [api/src/main/java/com/reservex/payment/](api/src/main/java/com/reservex/payment/) | Payment polling, simulator ledger, booking confirmation, cancellation, refund processing and delivery worker. |
| [api/src/main/java/com/reservex/live/](api/src/main/java/com/reservex/live/) | Public WebSocket subscriptions for one show and seat change notices after commit. |
| [api/src/main/java/com/reservex/ticket/](api/src/main/java/com/reservex/ticket/) | Booking history, private QR rendering, printing, credential digests and online admission. |
| [api/src/main/java/com/reservex/db/](api/src/main/java/com/reservex/db/) | Short transactions with bounded retries for holds, payments and simulator operations. |
| [api/src/main/java/com/reservex/http/](api/src/main/java/com/reservex/http/) | Shared API error responses. |
| [web/src/account/](web/src/account/) | Sign-in, registration, workspace selection, API requests and return links. |
| [web/src/discovery/](web/src/discovery/) | Guest search, filtering, show selection, data validation and responsive layout. |
| [web/src/reservation/](web/src/reservation/) | Map and list, local selection, hold recovery, timer, receipt and release. |
| [web/src/booking/](web/src/booking/) | Payment progress, booking receipts, filters and individual tickets. |
| [web/src/staff/Scanner.tsx](web/src/staff/Scanner.tsx) | Organizer camera, manual entry, offline handling and retry outcomes. |
| [web/src/staff/](web/src/staff/) | Organizer and admin workflows for inventory, reports, attendee export, moderation and operations. |
| [api/src/main/java/com/reservex/reporting/](api/src/main/java/com/reservex/reporting/) | Owner-scoped sales, refunds and attendance. |
| [api/src/main/java/com/reservex/operations/](api/src/main/java/com/reservex/operations/) | Notice inbox, attendee lists and guarded account access. |
| [web/src/status/](web/src/status/) | [Request and response checks](web/src/status/readiness.ts) and [React status page](web/src/status/StatusPage.tsx). |
| [tests/e2e/](tests/e2e/) | Playwright checks for readiness, accounts, moderation, discovery, reservations, checkout, entry, cancellations, analytics and operations against the built frontend. |
| [tests/load/](tests/load/README.md) | Local k6 browsing trials, an optional Valkey experiment with a cache loss drill, a synchronized 100-buyer race and SQL checks for the resulting seat ownership. |
| [docs/openapi.yaml](docs/openapi.yaml) | Current HTTP response contract for the local API. |
| [docs/design/](docs/design/) | Follow the customer journey from [discovery](docs/design/01-discovery-desktop.png) to a [seat conflict](docs/design/05-conflict-phone.png) or [checkout](docs/design/06-checkout-desktop.png). |
| [docs/architecture/](docs/architecture/README.md) | Trace the proposed system, reservation sequence and data model. |
| [scripts/toolchain.sh](scripts/toolchain.sh) | Start, test and stop the project’s local Docker environment. |
| [infra/](infra/) | Local PostgreSQL, database provisioning and VM port rules. |
| [.nvmrc](.nvmrc) | Specify the Node.js version used for the project. |
| [scripts/vercel.mjs](scripts/vercel.mjs) | Build the public frontend, check the upload contents and generate the API proxy and page routes. See the [release procedure](docs/verification/m8c.md#release-procedure). |

## Read a show report

From **Organizer** open **Midnight Frequencies** and choose **Analytics** for one date. The [desktop report](docs/screenshots/analytics-desktop.png) and [phone report](docs/screenshots/analytics-phone.png) use the server's refresh time. Held seats are separate from sales. A checked-in seat remains booked. Occupancy is unavailable for zero capacity.

**Payment dates** includes both days in the venue's time zone. Gross uses capture settlement time. Net subtracts refunds completed in that period, so a refund on a later day can produce a negative daily net. Outstanding refunds and occupancy always describe the current snapshot. Open the [report query](api/src/main/java/com/reservex/reporting/ShowReports.java) to see why each charge counts once even on a multi-seat order.

## Check the local setup on macOS

This optional check covers Java, Node and Docker. Run it separately with the backend stopped.

Tested on Apple Silicon with Git, Temurin OpenJDK 21, Node.js 24.22.1 with npm, Colima 0.10.3, Docker CLI 29.10.2 and the Homebrew `docker-compose` plugin 5.8.1. The script looks for Node in NVM first, then on the current command path. It selects Java 21 inside the script.

Run these commands from the ReserveX Git root. The first run needs internet access to download the Linux VM image and BusyBox.

```sh
scripts/toolchain.sh start
scripts/toolchain.sh check
scripts/toolchain.sh stop
```

1. **Start** creates or resumes a dedicated Colima VM under `~/.reservex/colima`. It uses two virtual CPUs and 2 GiB of memory. It leaves the Mac home folder unmounted and uses a project-specific [port rule](infra/lima-override.yaml).
2. **Check** compiles and runs a Java 21 class, verifies Node and npm, connects to the Docker engine and runs a disposable container through Compose. Look for `PASS` and confirmation that the container was removed.
3. **Stop** releases the VM’s memory. Its disk and cached image remain for the next run. Use this command after a failed check too.

If the check reports `ReserveX Docker is unavailable`, run the start command and retry. A working Docker command alone only proves the client is installed. The container test also exercises the engine. Run the script directly so the settings stay inside its process.

## Run operations

Use the [local staff demo](#optional-staff-demo) on a disposable database. Use fictional names and keep private details out of reasons and exported files.

1. **Customer** — Open **My account** → **Notifications**. Mark a confirmation as read. Refresh and open the linked booking. Completed refunds and show cancellations also generate notices.
2. **Organizer** — Choose **Attendees** on your own show. Search the ticket reference or filter by entry state. **Export CSV** includes the filtered ticket references, seat labels and admission states across pages. A reference alone cannot admit anyone.
3. **Admin** — Open [Operations](docs/screenshots/admin-overview.png). Use **Bookings** or **Payments** to look up a booking reference and open **View timeline**. **Needs review** lists eligible recoveries. Enter a short reason, confirm once and refresh to see settlement. Reconciliation checks a recorded simulator result. Refund retry resumes the original request when its outcome is unknown. Only a verified refusal permits a new numbered attempt.
4. Under **Users**, suspend and restore a separate fictional account. Self-changes are blocked. Use **Audit history** to find the action, actor and reason. **Health** shows job counts, including expired leases and work overdue by more than one minute.
5. Under **Shows**, cancel a published performance before it ends if nobody has checked in. Use a disposable show you can lose. New sales and entry close immediately. The worker releases holds, voids sold tickets, queues refunds and posts notices in batches. Refresh to see remaining orders and refunds. Cancellation is irreversible.

Use [the recovery drill](docs/verification/m6.md) for local failure scenarios. Stop the API and restart without the simulator flags to resume normal processing. Preserve the local data volume and signing key. For a clean repeat, point the app at another disposable database with the same roles and grants. Never reverse a cancellation by editing ticket or payment records.

## Measure local performance

Follow the [M7A instructions](tests/load/README.md) to run a short smoke check, three k6 browsing trials and a separate race for A5. The driver uses the packaged API on port 8081 and creates an isolated PostgreSQL database per trial. The regular preview can stay open. See the [measurements and limits](docs/verification/m7a.md) and [JSON results](docs/verification/m7a.json).

M7C compared the same workload with and without a short-lived cache for public event text. [See the measurements and M7 recheck](docs/verification/m7c.md) or [run both modes locally](tests/load/README.md#compare-valkey-with-the-normal-catalog). The normal application requires no Valkey server. M8 starts with delivery preparation.
