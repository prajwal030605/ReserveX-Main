# ReserveX | Phase 0 product and engineering brief

**Version 1.0 · 29 December 2026 · PJ’s independent portfolio project · Specification only**

> **The demo that matters**  
> Open the same show in two browsers. Both customers select A5 and A6. Only one gets a five-minute hold. Repeat a successful payment notification, advance the local demo time into the entry window, then scan the same ticket twice. The database must show exactly one confirmed order, one successful payment applied to that order, two distinct tickets and one admission for the scanned ticket. Every refusal should explain what the person can do next.

## 1. How Codex should use this document

Read the entire file before planning changes. This document describes the intended product. No implementation, infrastructure, accounts, measurements or deployment are implied. If the user asks for design review, stay in Phase 0. Start implementation only when instructed. Use a fresh, dedicated ReserveX repository. Never edit previous projects or a parent directory. Check the repository root explicitly before staging anything.

**First authorized build task** — Once PJ explicitly starts M1, read `RESERVEX.md`, summarize the user journey and key invariants, then implement milestone M1 only. Show the proposed files, commands, test evidence, decisions and open issues. Stop before M2. Never initiate paid resources, publish externally or apply changes to hosted data without authorization. No real charges, real credentials or real attendee data.

**Working agreement**

- Keep Java and SQL understandable to a fourth-year CSE student. Use feature modules, small methods and explicit transaction boundaries. Explain each dependency with the problem it solves and one alternative. Prefer a tested simple solution when two approaches satisfy the same requirement.
- Start locally with fixtures. Keep application credentials outside Git. Keep schema ownership in Flyway. Use an isolated local database for all contention, fault and performance tests.
- After each milestone update `LEARNING.md` with a request walkthrough, failure mode and debugging exercise. Add three questions with answers to `INTERVIEW.md`, a 30-second explanation, and one small exercise PJ can do without AI. Mark what has only been designed, what has actually run, and what remains unverified.
- Record any changed product rule with rationale, affected endpoints, migrations and tests. Never silently change a booking invariant to make a test pass. No generated claims of throughput or uptime.
- Suggested future monorepo layout — `web/`, `api/`, `infra/`, `tests/e2e/`, `tests/load/`, `docs/decisions/` and `docs/design/`. Keep this file in the project root. Do not assume an empty parent folder is the repository.

**Jump to** — [PRD](#2-product-requirements) · [UI and Stitch prompts](#3-experience-design) · [Architecture](#4-system-architecture) · [Booking rules](#5-business-rules-and-transaction-design) · [Database](#6-postgresql-schema-specification) · [API](#7-http-and-live-update-contract) · [Operations](#8-safety-privacy-and-operations) · [Tests](#9-acceptance-tests-and-evidence) · [Build order](#10-implementation-sequence-for-codex) · [Tools](#11-tool-recommendations-and-primary-references)

## 2. Product requirements

### 2.1 Problem, audience and goals

ReserveX sells simulated tickets for numbered seats at Indian concerts, comedy performances, sports, college festivals, workshops and theatre shows. A customer needs a reliable answer to “Are these seats mine?” An organizer needs trustworthy admissions and sales counts. An administrator needs to explain what happened to an order without editing rows by hand.

The hard problem is preserving ownership across abandoned checkouts, competing buyers, duplicate messages, late success and restarts. The second goal is a working teaching project in which the owner can explain one customer action from the UI down to the database.

| Person | Main task | What success looks like |
|---|---|---|
| Guest | Find a suitable event in a city | Sees price, time, venue and available performances before sign-in |
| Customer | Secure adjacent seats, pay and enter | Understands the hold, obtains one usable QR per seat and can track a refund |
| Organizer | Publish and operate their own show | Can reconcile attendance and sales with actual bookings |
| Admin | Moderate events and investigate problems | Can trace a failure and safely retry eligible operations with an audit record |

### 2.2 Release boundaries and proposed defaults

The agreed constraints are a new codebase, Java/Spring Boot, React, Supabase PostgreSQL, Vercel frontend, a no-spend portfolio target and explainable design. The rules below are **proposed product defaults**, configurable where indicated.

| Decision | Default and rationale |
|---|---|
| Locale | English UI, INR, integer paise, Indian digit grouping, venue-local date and time. Seed Asia/Kolkata, store all instants as UTC-aware timestamps. |
| Event vs show | Event is the listing. Each show has its own start, venue layout, pricing and inventory. A physical seat can sell once per show. |
| Purchase | One show, 1–6 distinct seats, one open hold per customer per show. No hidden fees, taxes, coupons, ticket transfer, resale or partial cancellation in v1. |
| Timing | A five-minute non-renewable hold begins on the database clock. Display the exact expiry. Never extend on refresh or payment retry. Close new sales five minutes before show start by default. |
| Price | Positive INR amount per show seat. Snapshot the amount on hold. Publish price and availability only from server data. No price changes after sales open. |
| Cancellation | Full refund if requested at or before show start minus 24 hours. No customer cancellation after the cutoff or any check-in. Display the exact cutoff before payment, including when already past it. |
| Entry | One online admission per ticket, from 60 minutes before start through show end, subject to event ownership and validity. Manual code entry is always available. |
| Test economy | Clearly label every checkout and ticket as a demo. No card numbers, UPI details, real reservations, outgoing email service or payment credentials. In-app notifications only. |
| Availability | Personal non-commercial demo. Local mode supports the full demonstration. Free cloud services may sleep or pause. No uptime promise. |

### 2.3 Feature register and acceptance conditions

**P0** is the first complete working release. **P1** completes the portfolio demo. **P2** is an optional experiment, allowed only after its benefit is measurable. All P0/P1 work belongs to the plan, not the first coding task.

| ID | Priority | Capability | Observable acceptance |
|---|---|---|---|
| F01 | P0 | Accounts and roles | Public registration creates a customer. Login returns the user to a safe local destination. Logout ends access. Privileged demo users are seeded locally. |
| F02 | P0 | Discovery | Search by title or venue, filter city, category, local date and price. Shareable URLs preserve filters. Default ordering is next eligible show then ID. Empty results can be reset. |
| F03 | P0 | Event page | Show local date, accessible seating information, price range, venue, duration, policies, remaining availability and alternative shows. Unapproved drafts stay private. |
| F04 | P0 | Seat map and list | Select 1–6 valid seats with keyboard, touch or pointer. Update subtotal. Selecting on screen confers no ownership. Restore the server’s current hold on refresh. |
| F05 | P0 | Group reservation | Acquire all requested seats or none. On conflict identify affected seats and preserve still-valid local choices. A countdown starts only after server confirmation. |
| F06 | P0 | Simulated checkout | Display amount, deadline and cancellation policy. Simulate success, failure, delayed completion and retries. Prevent duplicate submissions server-side. |
| F07 | P0 | Booking and entry | One paid order yields one booking reference and one QR per seat. Open printable tickets from history. Duplicate scans show prior entry without admitting again. |
| F08 | P0 | Cancellation and refund | Show eligibility, exact refund amount and confirmation. Invalidate all tickets atomically and persist a separate refund with retry history. |
| F09 | P0 | Organizer tools | Create owned venues, sections, rows, gaps and seats. Preview for label collisions. Create event and shows, set prices and sales window, submit for review. |
| F10 | P0 | Moderation | Approve or reject with reason. Reject conflicts in venue schedule. Organizer can edit rejected drafts and resubmit. No self-approval. |
| F11 | P0 | Recovery | User can revisit an unknown payment. Admin can see ordered history and reconcile from a stored simulator outcome without manually forcing success. |
| F12 | P1 | Live seats | Committed seat changes trigger refresh. Losing live connectivity displays a reconnecting message, then polling and a full snapshot on reconnect. |
| F13 | P1 | Reporting | Organizer sees capacity, booked seats, entry count, gross paid, pending refunds and net collected per owned show. Exclude held seats from sold count. |
| F14 | P1 | Operations | Admin can suspend and reactivate accounts, cancel shows before entry, inspect audit records and retry failed refunds. Require a reason for impactful actions. |
| F15 | P1 | Notices and exports | Show durable in-app notices, printable ticket collection and organizer attendee export with minimal data. Export respects organizer ownership. |
| F16 | P1 | Performance evidence | Publish reproducible local tests, before/after caching results, query plans and a restart drill. Clearly distinguish contention refusals from faults. |
| F17 | P2 | Adjacent seat suggestion | Identify contiguous seats in the same row and price limit. Respect aisles and rank by centre distance, then row and stable seat ID. Never reserve silently. |
| F18 | P2 | Background messaging | Compare a database outbox with Kafka for separate consumers. Measure work saved and extra failure modes before retaining the broker. |

**Outside scope** — real money, external marketing, government ID collection, secondary markets, general admission, offline ticket redemption, Kubernetes, AWS, mandatory paid APIs and separate microservices. Access to third-party design tools is optional.

### 2.4 Repeatable demo data

Use owned artwork and fictional venues. Generate dates relative to the seed clock. Seed “Midnight Frequencies” at “Riverlight Hall, Delhi”, two shows seven and eight days ahead at 19:30 IST, a second comedy listing, one sold-out show, a rejected draft and a show in the entry window. Standard hall has rows A–F, ten seats each, aisle after column five, A–B ₹4,999, C–D ₹2,499, E–F ₹999. Keep A5/A6 free initially for the concurrency demo, even though they straddle the aisle. Use C3/C4 for an adjacent pair. Include wheelchair spaces, a blocked seat and a second organizer. Seed two customers, two organizers and an admin. Local demo logins must be separate from any hosted credentials.

## 3. Experience design

### Art direction and components

ReserveX should feel like an independent Indian events guide when browsing and a clearly printed admission ticket when buying. Keep the background light, the typography bold, and the inventory status unmistakable.

| Element | Design decision |
|---|---|
| Palette | Paper `#FAF8F3`, surfaces `#FFFFFF`, ink `#171923`, secondary text `#505665`, primary indigo `#3B36BD` with white text, errors `#A1232D`, success `#116348`. Reserve amber `#FFC766` with ink text for time warnings. |
| Type | Self-hosted variable sans or system sans. Desktop/mobile heading 48/32 px, section title 24 px, body 16 px, metadata 14 px. Tabular numbers for prices, clock and seat IDs. |
| Geometry | 4 px spacing unit. 12-column desktop grid up to 1,248 px with 24 px gaps. Eight columns on tablet, four on phone with 16 px gutters. 12 px card corners, 8 px controls, crisp dividers. |
| Image treatment | One wide concert photograph on discovery, 4:5 event posters below. Use original or licensed images. Put prices and names in live text outside photos. A perforated divider on receipts echoes ticket stock. |
| Controls | One dominant action per step. Use labelled fields, visible focus rings, and plain-language validation. Reuse the event card, show picker, seat grid, countdown, price summary, status panel, ticket, filter drawer and confirmation dialog. |

Customer header contains ReserveX, city, search, My bookings and account. Operations use a compact left rail with role and active show. At widths below 768 px, collapse navigation, move filters to a sheet, and keep the total and primary action above the bottom safe area. Never obscure focused fields.

### Screen inventory

Routes below are browser paths. Each detail screen can be reloaded directly. Return signed-out users to their intended screen after login and recheck availability. Keep private data out of URLs.

| Customer path | Action and critical state |
|---|---|
| `/` | Choose city, see featured events and change city if empty. |
| `/login`, `/register` | Sign in or create a customer account. Preserve the intended destination on error. |
| `/events` | Filter by date, category, city and price. Retain filters in the URL and offer Clear filters. |
| `/events/:eventId` | Compare dates, venue, price and accessibility. Label sold-out and upcoming shows. |
| `/shows/:showId/seats` | Select 1–6 seats for one show. Request a single hold. Resolve conflicts inline. |
| `/checkout/:holdId` | Show server price, seats, remaining time and cancellation deadline. Allow release. |
| `/checkout/:holdId/pay` | Confirm simulated payment. Disable duplicate submissions and recover pending attempts after refresh. |
| `/bookings/:bookingId/confirmed` | Show reference, seat count and View tickets after server confirmation. |
| `/bookings` | Find upcoming, past and cancelled bookings. Empty view links to events. |
| `/bookings/:bookingId` | Inspect payment and refund status. Confirm full cancellation in a dialog when eligible. |
| `/bookings/:bookingId/tickets` | Show one QR per seat, seat label and accessible ticket reference. Hide invalidated codes. |
| `/account` | Review account details, switch permitted workspaces and sign out. |

| Organizer path | Action and critical state |
|---|---|
| `/organizer` | Review owned events, approval outcomes and next shows. |
| `/organizer/events/new` | Save draft, preview and submit after required fields pass. |
| `/organizer/venues` | Manage owned venues, sections and numbered seat layouts. Preserve published inventory. |
| `/organizer/events/:id/shows` | Set date, venue, on-sale time and section prices. Flag schedule conflicts. |
| `/organizer/events/:id` | Edit eligible drafts, read rejection reasons and resubmit. |
| `/organizer/shows/:id/analytics` | Review occupancy, sales and refunds with date range and last refresh. |
| `/organizer/shows/:id/attendees` | Search ticket references and filter by check-in status. |
| `/organizer/shows/:id/scan` | Scan or enter a reference manually. Distinguish admitted, already used, wrong show and invalid. |

| Administrator path | Action and critical state |
|---|---|
| `/admin` | Prioritize pending approvals and unresolved payment issues. |
| `/admin/users` | Inspect roles and confirm permitted access changes with a reason. |
| `/admin/events` | Preview a submission, approve or return it with a reason. |
| `/admin/bookings` | Look up a booking and inspect its reservation, payment and ticket timeline. |
| `/admin/payments` | Trace attempts, failed refunds and reconciliation outcomes. Mask identifiers where appropriate. |
| `/admin/audit` | Filter read-only activity by actor, action and date. |
| `/admin/health` | Inspect service status, errors and stale data. Display unavailable metrics as unknown. |

### Two critical wireframes

Desktop · 1440 px · seat selection before a hold

```text
ReserveX      Delhi      Search events                      My bookings   PJ
‹ Change show     Midnight Frequencies · Sat 20 Mar 2027 · 7:30 PM IST
────────────────────────────────────────────────────────────────────────────
Choose seats                          List view    −  +     Your selection
                  ─── STAGE ───                             Platinum
Platinum · ₹4,999                                           A5  ×   A6  ×
 A    [1] [2] [×] [4]  [✓5] [✓6] [7] [8]                    2 × ₹4,999
 B    [1] [2] [3] [4]  [5]  [6]  [–] [8]                    Total ₹9,998
Gold · ₹2,499                                               [ Hold 2 seats ]
 C    [1] [2] [3] [4]  [5]  [6]  [7] [8]                    5 minutes to pay
[ ] Available   [✓] Selected   [–] Held   [×] Booked          after confirmation
```

Phone · 390 px · active checkout

```text
‹   Checkout                  04:12 left
────────────────────────────────────────
Midnight Frequencies
Sat 20 Mar 2027 · 7:30 PM IST
Delhi · Platinum · A5, A6
────────────────────────────────────────
2 tickets × ₹4,999              ₹9,998
Total                           ₹9,998

Full cancellation until
19 Mar 2027, 7:30 PM IST

Demo payment · No money will move
Release seats
────────────────────────────────────────
₹9,998               [ Simulate payment ]
```

### Interaction and accessibility rules

- Selection is local. Start the five-minute clock only on a successful hold. If A6 is lost, retain other available selections and explain “A6 was just taken. Choose another seat.” No partial hold.
- Offer a section and row list alongside the map. Use arrow keys within the grid, Space to select and Enter on the hold button. Give each seat a name such as “Platinum A5, ₹4,999, available.” Use 44 px touch targets and allow panning inside the map only.
- Recompute time from server timestamps after refresh or tab resume. Announce 60 seconds, 15 seconds and expiry once. If unpaid, disable payment at expiry and offer Choose seats again. If payment is pending, show Check payment status and suppress repeat payment.
- On disconnect, label seat information stale and refresh the snapshot before enabling submission. Respect reduced motion, test contrast, keyboard order and 200% zoom. On error, keep entered values and offer a specific recovery action.

### Google Stitch prompts

Use these sequentially in one design project. Reuse the same show and components across frames.

**01 · Discovery**

> Create 1440 px desktop and 390 px mobile discovery screens for ReserveX, an independent Delhi events guide. Paper #FAF8F3, ink #171923, indigo #3B36BD, bold sans titles. Place one cropped live-concert photo beside Midnight Frequencies, 20 Mar 2027, Delhi, from ₹999. Add city, search, category filters and four portrait event posters with original fictional names. On mobile stack the feature and show two posters per row.

**02 · Selection and checkout**

> Continue the same show. Design desktop seat selection with stage, section prices, numbered seat buttons, symbol legend, zoom, list toggle and right summary. Select Platinum A5 and A6 at ₹4,999 each. Show ₹9,998 total and Hold 2 seats. Add phone frames for successful hold at 04:12, seat conflict, pending simulated payment and expiry. Keep one primary action per frame.

**03 · Operations**

> Reuse ReserveX typography and colors for a desktop organizer show report with occupancy, gross sales, refunds and attendee search. Make a phone check-in view with manual entry and separate admitted and already-used states. Add a distinct admin review screen showing event details, organizer, seat totals, approval action and required rejection reason. Use realistic fictional data and no customer secrets.

### Design handoff and edge states

The fixed date in the wireframes is illustrative. Drive the app from the relative seed clock. The map is cropped in the sketch. A5/A6 sit across the aisle, so warn “These seats are separated by an aisle” and allow a change. Use C3/C4 to demonstrate adjacent seating. A layout gap must be a real gap in list grouping too.

| Situation | UI response |
|---|---|
| First request after idle | Show a skeleton, then “Waking up the demo server”. Allow read retry. Do not automatically replay a write with a new key. |
| Offline during checkout | Keep summary visible. Show last known status, re-fetch before enabling payment, and preserve the original deadline. |
| Failed payment before expiry | Explain that the attempt failed. Offer another attempt only after server confirmation that no other attempt is pending. |
| Late successful charge | “Your seats were released. A simulated refund is in progress.” Link to refund detail without showing any ticket. |
| Ticket scanner lacks camera access | Open manual entry with focus in the code field. Never copy raw QR tokens into logs. |
| No data vs failed metrics | Empty means no activity. An unavailable connection shows “Data unavailable” with retry and timestamp. |

Target WCAG 2.2 AA. Before selecting seats, explain the five-minute limit and provide time to sign in and review terms. Never rely on color or animate the timer every second for assistive readers. Test the reservation deadline against the WCAG timing guidance and document any essential-time-limit rationale before claiming conformance. Review at 390, 768 and 1440 px. Accept each screen only after loading, empty, success, validation, stale and permission-denied states are addressed where applicable.

## 4. System architecture

### 4.1 One deployable backend, separate responsibilities

```mermaid
flowchart TB
  U[Customer or staff browser] --> W[React on Vercel]
  W -->|Same origin /api rewrite| API[Spring Boot on Render]
  U -. Optional public seat invalidations .-> WS[Spring WebSocket endpoint]
  WS --> API
  API --> S[Spring Security and request validation]
  S --> C[Catalog and moderation]
  S --> B[Orders and seat allocation]
  S --> T[Tickets and admissions]
  S --> R[Reporting]
  B --> P[Payment and refund coordinator]
  P --> G[Local payment simulator]
  C --> DB[(PostgreSQL)]
  B --> DB
  P --> DB
  T --> DB
  R --> DB
  G --> DB
  DB --> O[Outbox worker inside Spring Boot]
  O --> N[In-app notifications and seat updates]
  O --> G
  N --> WS
  C -. Optional cache .-> V[(Valkey)]
  API -. Local metrics .-> M[Prometheus and Grafana]
```

Boxes inside Spring identify modules in a single Java process. PostgreSQL is authoritative. The simulator maintains an independent ledger in the same database with separate transactions so a crash between payment and booking can be demonstrated. No network calls inside inventory transactions.

| Layer | Choice and responsibility | Why here |
|---|---|---|
| Browser | React, TypeScript, Vite, Tailwind CSS, React Router, TanStack Query | Compose accessible controls and share typed API data. Keep seat selection local. Query results are snapshots. Use a server refresh before committing. |
| Charts and icons | Recharts and Lucide when reporting starts | Small set of consistent charts, icons and text equivalents. Every chart also has a readable table. |
| HTTP | Java 21 OpenJDK, Maven wrapper, Spring Boot MVC, validation, OpenAPI | One understandable request path from controller through service to repository. Pin a supported compatible release at build time. |
| Identity | Spring Security, authenticated server session, CSRF protection | First-party browser app. No second authentication system. Start with one instance. Persist sessions via Spring Session JDBC if continuity across restarts is needed. |
| Data access | Spring Data JPA, Hibernate, HikariCP, explicit SQL for locks and reports | Use object mapping for routine reads, inspect generated SQL, keep critical lock order visible. Avoid fetching whole entity graphs into the API. |
| Database | Local PostgreSQL, hosted Supabase PostgreSQL, Flyway, JDBC | Constraints, partial indexes and transactions. Schema history is reproducible. Use Hibernate validation only. |
| Background | Scheduled database workers, transactional outbox | Write durable work in the same commit as business state. No separate broker needed for v1. |
| Live UI | Conditional polling first, Spring WebSocket invalidations later | Push only public inventory changes. On reconnect the client fetches a fresh authoritative snapshot. |
| Optimization | Local Valkey for public metadata only, Kafka as an experiment | Add after baseline evidence. Cache failure cannot change ownership. Outbox stays authoritative until delivery is recorded. |
| Test and operations | JUnit, Mockito, Testcontainers, Playwright, k6, Docker Compose, GitHub Actions | Test business rules, database races, browser recovery and load separately. Run large benchmarks locally. |
| Observability | Actuator, Micrometer, Prometheus, Grafana OSS | Record latency, contention, outbox age and recovery. Keep full dashboards local. |

### 4.2 Boundaries and deployment

- **Local profile** — Vite proxies requests to Spring Boot. Docker Compose runs PostgreSQL. Optional profiles add Valkey, monitoring or Kafka individually. Colima and Docker CLI are an open-source option on Mac. Mock notifications are in-app. Everything essential runs without any external account.
- **Portfolio profile** — Vercel serves the React build. Route `/api/*` to a fixed Render HTTPS origin before the SPA fallback. Keep cookies host-only at the browser origin. Explicitly test Set-Cookie forwarding, CSRF token acquisition, logout and deep-link refresh in a preview. Never cache authenticated paths at the CDN. If the proxy breaks sessions, serve the compiled SPA and API from Spring on Render for that demo. Do not relax browser protections.
- **Live connection** — Do not depend on WebSocket forwarding by the frontend host. Optional direct secure connection to Render for public, approved show IDs only, with an exact allowed Origin and bounded subscriptions. No account data. On disconnect use a jittered five-second poll while the seat page is visible. On multi-instance deployments add shared event delivery before claiming full fan-out.
- **Supabase** — A dedicated development project only. PostgreSQL via JDBC with verified TLS. Use a direct connection when reachable, otherwise the IPv4 session pooler. Start with a small bounded pool, e.g. four connections for one demo instance, and check the project's limits. Use a private application schema outside exposed Data API schemas. No frontend DB credentials. Separate migration and restricted runtime roles.
- **No-spend policy** — Vercel Hobby for a personal demo and Render Free only within the plans’ limits. Check available Supabase project slots without modifying existing projects. When no free slot is available, use local PostgreSQL. Avoid paid compute, domains, real payment APIs and paid monitoring. Never keep a service awake artificially. The hosted demo can be cold. Test heavy traffic only against isolated local services.

### 4.3 A request worth tracing

```mermaid
sequenceDiagram
  actor A as Customer A
  actor B as Customer B
  participant S as Spring API
  participant D as PostgreSQL
  participant P as Payment simulator
  A->>S: Hold A5 and A6 with key A
  S->>D: Lock rows in order, verify, insert order and allocations
  B->>S: Hold A6 with key B
  S->>D: Wait for A6 within lock budget
  D-->>S: A commits, B sees active allocation
  S-->>A: 201 with order ID and deadline
  S-->>B: 409 SEAT_CONFLICT, refresh map
  A->>S: Pay this order with key C
  S->>D: Commit pending attempt and durable command
  S-->>A: 202, payment status location
  S->>P: Dispatch using stable attempt reference
  P-->>S: Recorded outcome, callback may repeat
  S->>D: Lock, validate time and amount, apply once
  alt Owns both seats before deadline
    S->>D: Commit booking, two tickets and event
  else Hold lost or expired
    S->>D: Record capture and enqueue refund once
  end
  A->>S: Refresh order
  S-->>A: Confirmed tickets or refund progress
```

## 5. Business rules and transaction design

### 5.1 Model a hold and booking as one order

The earlier sketch used separate reservation and booking tables. One order with status and a single set of seat allocations removes a risky handoff. The API exposes reservation and booking views. The URL variables `holdId` and `bookingId` refer to the same underlying order UUID. The customer-facing booking reference appears only after successful confirmation. Payment and admission have independent lifecycles.

| Entity | Allowed transitions | Guard |
|---|---|---|
| Event | DRAFT → REVIEW → APPROVED or REJECTED. REJECTED → DRAFT. APPROVED → ARCHIVED | Admin decides reviews. Archive only after all shows have ended or been cancelled. |
| Show | DRAFT → PUBLISHED → CANCELLED or ENDED | Publish on approval. Derive upcoming, on sale, sold out and closed from times and inventory. Stop sales immediately on cancellation. |
| Order | HELD → CONFIRMED, EXPIRED or RELEASED. CONFIRMED → CANCELLED | Confirmation requires intact active allocations and valid payment. Pending payment never extends the hold. Terminal states never revert. |
| Allocation | Unreleased → released once | An unreleased row belongs to a hold or confirmed order. Release on expiry, abandonment or cancellation. Preserve history. |
| Payment | PENDING → SUCCEEDED or FAILED | Timeout stays PENDING until reconciliation. A capture is applied to at most one order. A late success may require a refund. |
| Refund | QUEUED → PROCESSING → SUCCEEDED or FAILED. FAILED → QUEUED | Retry the same refund identity. Never exceed the captured amount. |
| Ticket | VALID → USED or VOID | One ticket per confirmed allocation. A used ticket prevents cancellation. A void ticket cannot admit. |

### 5.2 How to make concurrent writes safe

1. Validate identities, payload, limit and duplicate seats. For retryable operations acquire the idempotency record first. Use short READ COMMITTED transactions. Lock the show in shared mode for normal writes and exclusively for cancellation or mutable schedule changes. Then lock the relevant order, its inventory rows in ascending seat ID order, payment/refund rows and tickets in a consistent order. Newly created orders have no pre-existing order lock.
2. For a hold, lock **every requested inventory row** with `SELECT ... FOR UPDATE`, verify count, show, block flags, price and sales window. Determine current ownership in a fresh query after acquiring the locks. Never acquire another customer's order while holding its inventory. Unique constraints handle concurrent holds by the same account. Map a uniqueness race to a conflict or a replay, never a raw SQL error.
3. If an expired hold still occupies a seat, roll back the current attempt, expire the old order in its own transaction using the same lock order, release its entire group and retry the original request within a bounded budget. Reclaim the customer's own stale hold too. Workers use short batches and recheck each candidate. The read model treats elapsed holds as expired even when the worker slept.
4. Sample `clock_timestamp()` from PostgreSQL **after waiting for locks**. The decision point for confirmation is the guarded update while the locks are held. At `now >= expires_at` expiry wins. Store one timestamp per decision and use it for every affected row. Never rely on a browser clock or transaction start time for a contested deadline.
5. If any seat cannot be taken, roll back all changes. Otherwise write one order, immutable seat prices and allocation rows, record the outbox event, and commit. Only then inform the browser. Transaction locks last milliseconds under light load. The five-minute hold is persisted data. No open database connection waits for user payment.
6. Handle lock timeouts and deadlocks using bounded retries with jitter for the whole transaction, e.g. two retries. On exhaustion return a retryable busy response. The partial unique index on unreleased allocations is the last line of defense. Never use a time-dependent predicate in an index.

### 5.3 Payments, cancellations and recovery

- **Idempotency** — Scope a client key to actor and operation. Store a canonical request fingerprint, resource ID, status and safe original response in the same transaction. A matching repeat returns that outcome and the current resource link. A changed payload under the same key returns 409. Simultaneous retries wait on the same unique key or return a retryable pending response. Retain for at least 24 hours. Permanent business constraints still apply after key expiry.
- **Payment** — One pending attempt per order. Create the attempt and dispatch event atomically. The simulator records one immutable outcome per provider operation key in its own transaction. The callback is internal. Never accept a browser assertion of success. A definitive failure allows a new attempt with a new key before expiry. Unknown outcomes must reconcile before retry.
- **Confirmation** — Deduplicate provider event IDs and check the provider reference, amount and currency under the locks above. Record each new financial fact once. Matching timely success changes the order, creates all tickets and queues notice in one transaction. A second event for the same applied capture is harmless. Different successful captures for an already paid order must be refunded separately. Quarantine mismatched or contradictory events for admin review. Never silently overwrite a successful payment with a later failure.
- **Late capture** — Expire the old order if needed. Release only rows still owned by it. Persist one refund per unapplied successful payment. A later purchase of those seats is untouched. The payment view stays accessible even when no booking was ever confirmed.
- **Cancellation** — Check ownership, cutoff, show state and unused tickets under locks. Atomically void tickets, release allocations, change order status, enqueue refund and record audit. If the refund fails, seats remain released, tickets remain void and the refund can be retried.
- **Show cancellation** — Admin only before admission begins. Reject if any entry exists. Exclusively mark the show cancelled first. Block further entry, payments and holds immediately. Reconcile affected holds and confirmed orders in idempotent batches, bypassing customer cutoff. Expose progress and outstanding refunds. Do not lock every order in one transaction.
- **Check-in** — Verify organizer ownership and show opening window, then atomically mark one VALID ticket USED. A concurrent check-in sees ALREADY_USED. No admission on invalid, wrong-show, cancelled or offline checks. A scan cannot reopen a sale.
- **Crash handling** — Workers claim due events with a lease and short transactions, perform side effects after commit and acknowledge success. Reclaim abandoned leases. Use stable provider keys on retry. Exponential backoff capped at five minutes, then manual review after five failures. Reconcile pending attempts at startup and periodically while running. In demo mode allow an authorized admin to request reconciliation. Payment status polling must remain safe even after a restart.

## 6. PostgreSQL schema specification

This is a logical schema and migration contract for Codex. No SQL has been applied. Use schema `reservex`, plural snake_case names and migration-managed keys. Every table has `id uuid PK` and `created_at timestamptz` unless a different primary key is specified. Mutable tables also have `updated_at timestamptz`. Columns are required unless marked `?`. Reference fields are UUID foreign keys unless explicitly typed. Use `timestamptz` for times, `date` only for genuine calendar days, bigint for money in paise, checked text for lifecycle values, integers for counts, and text for human names. Use UTC serialization and server-generated UUIDs. Index the referencing side of frequent joins. Restrict deletes on historical and financial records. Archive or void instead.

### 6.1 Entity relationships

```mermaid
erDiagram
  USERS ||--o{ USER_ROLES : has
  USERS ||--o{ VENUES : manages
  USERS ||--o{ EVENTS : lists
  VENUES ||--o{ SECTIONS : contains
  SECTIONS ||--o{ SEATS : contains
  EVENTS ||--o{ SHOWS : schedules
  VENUES ||--o{ SHOWS : hosts
  SHOWS ||--o{ SHOW_SEATS : offers
  SEATS ||--o{ SHOW_SEATS : appears
  USERS ||--o{ ORDERS : places
  SHOWS ||--o{ ORDERS : receives
  ORDERS ||--|{ ORDER_SEATS : includes
  SHOW_SEATS ||--o{ ORDER_SEATS : history
  ORDERS ||--o{ PAYMENTS : attempts
  PAYMENTS ||--o{ PAYMENT_EVENTS : receives
  PAYMENTS ||--o| REFUNDS : reverses
  ORDER_SEATS ||--o| TICKETS : admits
  USERS ||--o{ NOTIFICATIONS : receives
  USERS ||--o{ AUDIT_LOG : acts
```

Each line to ORDER_SEATS describes historical allocations. At most one may currently own any show seat. Operational tables in section 6.5 sit outside the sales graph.

### 6.2 Accounts, venues and catalog

| Table | Columns beyond common fields | Integrity and notes |
|---|---|---|
| `users` | email, display_name, password_hash, status, last_login_at? | Unique normalized lower-case email. ACTIVE or SUSPENDED. Never log hashes. |
| `user_roles` | user_id → users, role | Composite PK (user_id, role), no surrogate ID. CUSTOMER, ORGANIZER, ADMIN. No public elevation. |
| `venues` | owner_id → users, name, address, city, timezone, archived_at? | IANA time zone. Freeze layout after publishing. Clone to revise. |
| `sections` | venue_id → venues, name, display_order | Unique (venue_id, name) and (id, venue_id). |
| `seats` | section_id, venue_id, row_label, seat_no int, label, x int, y int, segment int, accessible bool | FK (section_id, venue_id) → sections(id, venue_id). Unique (venue_id, label), (section_id, x, y) and (id, venue_id). Use segment for aisles. |
| `events` | organizer_id → users, title, slug, category, description, image_path?, status, review_note?, reviewed_by? → users, reviewed_at?, version bigint | Unique slug. Constrain category and state. Rejection reason required. Organizer edits use optimistic version checks. |
| `shows` | event_id → events, venue_id → venues, starts_at, ends_at, sales_open_at, sales_close_at, status, cancelled_at?, cancel_reason? | Unique (id, venue_id). Require sales_open_at < sales_close_at ≤ starts_at − 5 min and starts_at < ends_at. Serialize publication by locking the venue and rejecting overlapping published intervals [start,end). |
| `show_seats` | show_id, venue_id, seat_id, price_paise, blocked bool | FK (show_id, venue_id) → shows(id, venue_id) and (seat_id, venue_id) → seats(id, venue_id). Unique (show_id, seat_id) and (id, show_id). Positive price. No writable availability counter. |

Generate the show inventory as a single operation when the show is configured. On approval verify ownership, all prices, seat count and venue schedule, then publish all approved performances atomically. Lock multiple venues in ascending ID order and check conflicts among the submitted performances too. Limit v1 to one layout per venue record. After review submission lock editing until rejection. For a change to an already published listing, create a new draft rather than rewriting a sold show.

### 6.3 Inventory and orders

| Table | Columns beyond common fields | Integrity and notes |
|---|---|---|
| `orders` | customer_id → users, show_id → shows, status, expires_at, total_paise, currency, booking_ref?, confirmed_at?, closed_at?, close_reason? | Unique (id, show_id), unique non-null booking_ref. Positive total. Currency INR. Deadline fixed. CONFIRMED and CANCELLED require a reference and confirmation time. |
| `order_seats` | order_id, show_id, show_seat_id, price_paise, seat_label, section_name, released_at? | FK (order_id, show_id) → orders(id, show_id), (show_seat_id, show_id) → show_seats(id, show_id). Unique (order_id, show_seat_id). Preserve price and labels for receipts. |
| `tickets` | order_seat_id → order_seats, ticket_ref, token_digest, token_version int, status, used_at?, used_by? → users, voided_at? | Unique allocation, unique reference, unique token digest. USED requires actor and time. VOID requires voided_at. Keep raw QR credentials out of logs and storage. |

**Critical indexes** — Flyway must create these named rules. Treat filters below as PostgreSQL partial-index predicates.

| Rule | Keys | Predicate |
|---|---|---|
| `uq_live_allocation` | UNIQUE order_seats(show_seat_id) | released_at IS NULL |
| `uq_one_hold` | UNIQUE orders(customer_id, show_id) | status = 'HELD' |
| `ix_expiry` | orders(expires_at, id) | status = 'HELD' |
| `uq_pending_payment` | UNIQUE payments(order_id) | status = 'PENDING' |
| `uq_applied_payment` | UNIQUE payments(order_id) | applied_at IS NOT NULL |
| `ix_outbox_due` | outbox_events(available_at, id) | status = 'READY' |
| `ix_reclaim` | outbox_events(lease_until) | status = 'RUNNING' |

**Derived state of one seat** — BLOCKED if the published inventory row is blocked, otherwise BOOKED for an unreleased allocation on a confirmed order, HELD for an unreleased unexpired held order, AVAILABLE otherwise. An unavailable show disables all new purchases. Selected is strictly local UI state. Expose “your hold” through the authenticated order response only. Never reveal the occupant. A checked-in ticket leaves its seat booked.

**Multi-row checks** — In the order transaction require 1–6 unique allocations, a single show, identical snapshot and inventory prices, and total equal to the sum of snapshots. Before confirmation ensure every allocation still belongs to that order. Reconcile daily or on demand for mismatches, duplicate effects, expired live holds and confirmed orders missing tickets. A normal SQL row CHECK cannot enforce cross-table totals.

### 6.4 Payment and refund records

| Table | Columns beyond common fields | Integrity and notes |
|---|---|---|
| `payments` | order_id → orders, provider, provider_ref, amount_paise, currency, status, applied_at?, settled_at?, failure_code?, next_check_at? | Unique (provider, provider_ref). Stable attempt reference generated before dispatch. Positive amount. applied_at implies SUCCEEDED and persists after refund. |
| `payment_events` | payment_id → payments, provider, external_event_id, event_type, observed_amount_paise, observed_currency, disposition, received_at, processed_at? | Unique (provider, external_event_id). Append only sanitized fields. Disposition RECEIVED, APPLIED, DUPLICATE_EFFECT, REFUND_DUE or REVIEW. |
| `refunds` | payment_id → payments, reason, amount_paise, currency, status, operation_key, provider_ref?, attempts int, last_error?, completed_at? | Unique payment_id and operation_key. Full refund only for successful capture. Valid reasons include CANCELLED, SHOW_CANCELLED, LATE_CAPTURE, EXTRA_CAPTURE. |
| `simulator_operations` | operation_key, operation_type, amount_paise, currency, outcome, final_at?, scenario, external_ref | Unique operation_key and external_ref. CHARGE or REFUND. Independent record with PENDING, SUCCEEDED or FAILED result. Drop or delay notification without losing this record. |

A timed-out dispatch reuses the original key to learn the outcome. A definitive provider failure may require a new provider attempt. In that case keep the same logical refund row, create a versioned attempt key only after reconciling the previous attempt as definitively unsuccessful, and record that history in the simulator and audit log. Never generate a new key when success is uncertain.

### 6.5 Operational records

| Table | Columns beyond common fields | Integrity and notes |
|---|---|---|
| `idempotency_keys` | user_id → users, operation, client_key, request_fingerprint, resource_id?, response_code?, safe_result jsonb?, retain_until | Unique (user_id, operation, client_key). No secrets or ticket tokens. |
| `outbox_events` | topic, aggregate_id, dedupe_key, payload jsonb, status, attempts int, available_at, lease_until?, lease_owner?, processed_at?, last_error? | Unique dedupe_key. READY, RUNNING, DONE, DEAD. Include IDs and schema version only. A manual retry is audited. |
| `notifications` | recipient_id → users, source_event_id → outbox_events, kind, order_id? → orders, message, read_at? | Unique (recipient_id, source_event_id, kind). One notice per effect. |
| `audit_log` | actor_id? → users, action, entity_type, entity_id, request_id, reason?, safe_details jsonb | Append-only. System actor may be null. Exclude credentials, full payment payloads and QR data. |

Additional indexes for user history (customer_id, created_at DESC, id), venue schedule (venue_id, starts_at), public shows (status, starts_at), owned events (organizer_id, status), pending attempts (status, next_check_at), and audit search (entity_type, entity_id, created_at). Start with explainable SQL queries and add search indexing only after examining query plans.

**Migration sequence** — V1 identity and roles, V2 venues and catalog, V3 shows and inventory, V4 orders and allocation uniqueness, V5 outbox, idempotency, notices and audit, V6 payments, payment indexes, simulator, refunds and tickets, V7 report indexes. Deliver each before the milestone that uses it. Use separate local-only fixtures. Do not edit applied migrations. Test migration from empty storage and a previous snapshot. Keep managed Supabase schemas outside Flyway’s ownership.

### 6.6 Reporting semantics

- Capacity is unblocked show seats. Occupancy is confirmed allocation count divided by capacity, including used tickets. Display “N/A” for zero capacity. Held seats do not count as sold.
- Gross captured is the sum of unique successful payments, including late captures. Net collected subtracts completed refunds only. Show outstanding refund obligations separately. Booked value is a separate measure of current confirmed ticket face values.
- Entry count uses tickets in USED state. For organizer reports, resolve each record through the owned event. Aggregate payments and seats separately before joining to prevent counting one payment once per seat.
- Use half-open venue-local date ranges converted to UTC. Payment flow reports use settlement times and refund completion times. Inventory and occupancy panels show a labelled current snapshot. Test a ₹9,998 two-ticket sale, cancellation and completed refund. Gross stays ₹9,998, net becomes ₹0 and both seats are available if sales remain open.

## 7. HTTP and live-update contract

All routes in this section are relative to `/api/v1`. Browser pages in section 3 are separate. JSON uses camelCase, UUID strings, integer paise, ISO 8601 UTC timestamps and explicit venue time zones. All writes require a CSRF token for browser sessions. Send `Idempotency-Key` for hold, payment, cancellation, show cancellation, check-in and operational retry commands. Do not issue a new key on timeout. Each logical new action gets a new key.

| Access | Endpoint | Contract |
|---|---|---|
| Public | GET /auth/csrf, POST /auth/register, POST /auth/login | Fetch CSRF token, submit email/displayName/password for registration or email/password for login. Never accept roles. Refresh CSRF after authentication changes. |
| Session | GET /me, POST /auth/logout | User profile and permitted workspaces. Invalidate session at logout. |
| Public | GET /events, GET /events/{id} | Filters q, city, category, date, minPaise, maxPaise, cursor, limit. Detail includes eligible shows, policies and venue. |
| Public | GET /shows/{id}/seats | Public seat ID, label, geometry, segment, category, accessibility, price, state, serverNow and sales window. No customer IDs. |
| Customer | GET /me/holds, POST /reservations | Resume open holds. Create with showId and showSeatIds. Return 201 with persisted order and expiry. |
| Owner | GET /reservations/{id}, DELETE /reservations/{id} | Review or release the whole hold, idempotently. Confirmed orders must use cancellation. |
| Owner | POST /payments, GET /payments/{id} | Submit orderId, no client price. Return 202 and attempt URL. Poll for final disposition. Advanced failure scenarios are available only in a local test profile. |
| Owner | GET /bookings, GET /bookings/{id} | List orders and related issues including late-payment refunds. Detail includes cutoff, receipt, ticket links and payment/refund progress. |
| Owner | POST /bookings/{id}/cancel | Confirm full cancellation. Return new order state and refund reference. |
| Owner | GET /bookings/{id}/tickets, GET /tickets/{id}/print | Owner-only admission credentials and a printable view. Suppress invalid codes. Cache-Control no-store. |
| Owner | GET /notifications, PATCH /notifications/{id} | Paginated in-app notices and mark-read action. Surface in the account menu. |
| Organizer | GET, POST /organizer/venues and GET, PATCH /organizer/venues/{id} | Own venue, nested sections and seat layout. Validate geometry, labels, access and immutable published layouts. |
| Organizer | GET, POST /organizer/events and GET, PATCH /organizer/events/{id} | Draft creation and edits with version number. Stale updates require reload. |
| Organizer | POST /organizer/events/{id}/shows, PATCH /organizer/shows/{id} | Venue, startsAt, endsAt, salesOpenAt, salesCloseAt, section prices and blocked seat IDs. Draft only. |
| Organizer | POST /organizer/events/{id}/submit | Validate all draft parts and enter review. |
| Organizer | GET /organizer/shows/{id}/analytics, GET /organizer/shows/{id}/attendees | Owned aggregates and searchable entry list. Optional format=csv on attendees. |
| Organizer | POST /organizer/shows/{id}/check-ins | Ticket credential in body. Return admission result and seat. Repeated scans with a fresh key report 409 ALREADY_USED. A replay with the same key is labelled a replay. |
| Admin | GET /admin/events, GET /admin/events/{id}, POST /admin/events/{id}/review | Decision and reason. Review before approval. Include owner and venue conflicts. |
| Admin | GET /admin/users, PATCH /admin/users/{id}/status | Activate or suspend with reason. Protect last admin. Invalidate access on next request. |
| Admin | POST /admin/shows/{id}/cancel | Require reason and explicit confirmation. Return 202 with job status. |
| Admin | GET /admin/bookings, GET /admin/payments, GET /admin/bookings/{id} | Filter by reference, state and date. Show redacted correlated timeline. |
| Admin | POST /admin/payments/{id}/reconcile, POST /admin/refunds/{id}/retry | Check stored provider truth before retry. Require reason. Return 202 or 409 if ineligible. |
| Admin | GET /admin/dashboard, GET /admin/health, GET /admin/audit | Sanitized health, stale work, moderation queue, traceable operations. No raw configuration. |

**Example exchange** — POST /reservations with a new idempotency key. The two IDs below refer to A5 and A6 for the selected show. All values are fictional.

```json
{
  "showId": "10000000-0000-4000-8000-000000000001",
  "showSeatIds": ["20000000-0000-4000-8000-000000000005", "20000000-0000-4000-8000-000000000006"]
}
```

```json
{
  "orderId": "30000000-0000-4000-8000-000000000001",
  "status": "HELD",
  "seatLabels": ["A5", "A6"],
  "totalPaise": 999800,
  "currency": "INR",
  "serverNow": "2027-03-15T12:00:00Z",
  "expiresAt": "2027-03-15T12:05:00Z"
}
```

**Errors** — Use HTTP problem details with stable code, title, status, detail, requestId and safe optional fieldErrors/conflictingSeatIds. Return 400 invalid syntax, 401 sign-in required, 403 missing role or CSRF failure, 404 nonexistent or foreign private object, 409 seat conflict, key reuse, stale state or duplicate entry, 410 expired hold, 422 invalid policy choice, 429 limited and 503 temporarily busy. Include Retry-After on throttling or temporary unavailability. Paginate lists with opaque cursors, default 20, maximum 100. Stable tie-break by ID.

**Live** — A public `/ws/seats` subscription accepts one approved show ID. Emit only showId, type, eventId and affected seat IDs after commit. Treat messages as invalidations. Coalesce bursts and refetch. Never apply an out-of-order message directly as ownership. A dropped push may delay display. The transaction still decides the winner.

## 8. Safety, privacy and operations

1. **Session and permissions** — Use a Spring Security adaptive password encoder, rotate session ID at login, use secure HttpOnly host-only cookies in HTTPS deployments and SameSite=Lax for same-origin routes. Validate CSRF and expected origins for mutations. Reject external return URLs. Recheck active user and object ownership on every private request. Rate-limit login, hold and check-in independently. Disable privileged demo credentials and failure injection on public profiles.
2. **Admission credentials** — Use an established library to issue a server-authenticated, opaque ticket credential from random ticket identity and version. Keep the signing key in backend secrets. Reproduce the credential for authorized ticket views. Store only its digest and version. Scanner accepts the credential through authenticated POST. A manual ticket reference locates a record and requires the matching credential or a separate protected staff verification step with an audited reason. A reference alone cannot admit.
3. **Data minimization** — Use synthetic identities. Do not collect payment details, government IDs or unnecessary personal information. Redact logs and admin views. Never commit .env files. Validate poster sources and restrict uploads to pre-approved assets in v1. Avoid untrusted HTML. Escape spreadsheet formula prefixes in exported CSV. Restrict organizers to own-show references, seats and admission state.
4. **Observability** — Structured logs with request ID, module, outcome and elapsed time. No raw QR, passwords, cookies, secrets or full payment payloads. Separate seat conflicts from application faults. Record holds won, expired, payment reconciliation count, outstanding refund age, outbox lag, lock wait, pool saturation, API duration and 5xx rate. No user or order IDs in metric labels. Restrict detailed Actuator and dashboards.
5. **Resilience** — Authoritative DB unavailable means fail closed on reservations and entry. Never issue a ticket optimistically. Cache public listings briefly, e.g. 60 seconds with invalidation on publication. Bypass cache on failure. A deployment that loses its session asks the owner to sign back in and resumes the persisted order. Preserve the deadline.
6. **Recovery runbook** — Correlate by request and order IDs. Check order, allocation and simulator truth, then outbox lease and retry count. Reconcile through guarded commands, verify one effect, add audit note. Keep a local dump and demonstrate restoration into a disposable database. Never reset hosted storage to troubleshoot a failed test.

## 9. Acceptance tests and evidence

All figures are proposed gates or test sizes. No performance run has occurred. Simulate charge outcomes only. Use explicit concurrency barriers, separate DB connections, real PostgreSQL and controllable fixtures. A test that merely sends simultaneous-looking browser clicks is insufficient evidence for a database race.

| ID | Setup and action | Passing evidence |
|---|---|---|
| T01 | Two customers request [A5,A6] and [A7,A6] simultaneously, with reversed input ordering | One complete group wins, no partial orphan, no unbounded wait. Query unreleased allocations after both transactions. |
| T02 | 100 distinct authenticated users contend for A5, then scale toward 500 and 1,000 only if local resources allow | One winning hold, no oversale. Report every conflict, busy response and unexpected error separately. |
| T03 | Reject zero seats, duplicates, 7 seats, mixed shows, blocked seats and client-supplied prices | No change in orders or inventory. The same A5 in another show remains independently bookable. |
| T04 | Disable expiry worker, wait beyond hold, request seat again | New holder succeeds after lazy cleanup. Old hold cannot confirm. Reopening checkout did not reset time. |
| T05 | Block a callback until the exact deadline or later, resell and replay late success | No old ticket, one refund, new owner unchanged. Verify actual time sampled after lock wait. |
| T06 | Repeat payment submissions with same key, alter payload under same key, replay one callback under different event IDs | One applied capture, exactly one ticket per paid seat, changed payload rejected. |
| T07 | Stop API after simulator records success but before callback, then restart | Reconcile once. If expired, refund. If still valid, confirm. Pending UI never asks for a second charge. |
| T08 | Stop worker after refund accepted but before acknowledgement | Lease expiry and stable provider key give exactly one refund effect. |
| T09 | Check cancellation immediately before, at and after cutoff. Cancel a whole order and repeat the request | Eligible request returns the original outcome once. No active tickets or allocations. One refund. Late request rejected. |
| T10 | Scan one code simultaneously on two devices. Try wrong organizer, wrong show and void ticket | Exactly one admission, no cross-organizer access and no private data leakage. |
| T11 | Organizer attempts self-approval, conflicting venue time and cross-owner update. Suspended user revisits private endpoints | All rejected. Valid resubmission succeeds with actor and reason. |
| T12 | Disable Valkey and live link. Simulate API cold start during checkout | Correct DB verdict, fallback refresh and no duplicate writes. No success screen until confirmed. |
| T13 | Complete keyboard-only and phone purchase, refresh mid-hold, test screen reader names and zoom | All actions reachable. No hidden focus. Timer warnings spoken once. Text explains each state. |
| T14 | Two-ticket A5/A6 order, cancel and settle refund, then inspect aggregates | 999800 paise gross, 0 net, 0 occupied by this order. No double count. |
| T15 | Cancel show with active holds and a confirmed sale, restart while refund batches run | No new admissions or holds, all affected orders terminate, all eligible captures refunded once. |
| T16 | Test preview login, cookie forwarding, CSRF denial, private response caching and nested route refresh | Session works through chosen host. No cached private response. If proxy fails, use the single-origin fallback. |

**Performance protocol** — Record commit, hardware, runtime, connection pool, fixtures, tools and active profiles. Establish a cold and warm baseline, ramp over 30 seconds, sustain 50 local browsing users for two minutes, repeat three times. Initial goals are p95 public listing under 500 ms and unexpected errors below 1% on the documented setup. Test reservation contention separately. Report p50/p95/p99, throughput, conflict rate, pool wait and final DB counts. Compare caching on/off under identical conditions. Stop on resource exhaustion. No hosted load tests. A timing miss warrants investigation. Any duplicate sale, financial effect or admission blocks release.

**Test layers** — JUnit and Mockito for policy branches, Testcontainers for constraints and concurrent transactions, Playwright with two isolated browser contexts for checkout and admission, Bruno for repeatable HTTP examples, k6 for local traffic. Save anonymized summaries, failure traces, screenshots and SQL invariant checks with run dates. Do not invent benchmark numbers.

## 10. Implementation sequence for Codex

**First vertical slice** — A customer finds the seeded event, chooses seats and secures an expiring hold that another customer cannot take. Finish this through M4 before adding a payment workflow. A local end-to-end purchase is ready at M5. The public demo requires its own acceptance checks.

| Milestone | Deliverable and dependency | Exit evidence and interview question |
|---|---|---|
| M0 · This document | Review defaults, choose initial Stitch frames, inspect diagrams. No code. | PJ can explain why selection differs from a hold. |
| M1 · Foundation | Fresh local repository, Java/Maven and React/TypeScript skeletons, local Postgres, Flyway V1, health probe, one browser-to-API status read, README and test commands. No cloud. | Fresh start, migration and smoke test work. Explain what the browser calls and where secrets live. |
| M2 · Accounts | F01, Spring Security, CSRF, session, role fixtures and ownership tests. | Show anonymous, logged-in and forbidden cases. Explain authentication vs authorization. |
| M3 · Catalog | F02–03, F09–10, V2–V3, original discovery design and moderation. | Organizer submits, admin approves, customer discovers. T11. Explain event vs show. |
| M4 · Reservation engine | F04–05, V4–V5, map and list, conflict and expiry handling. | T01–04, T13 for selection. Draw the lock order and explain why a five-minute transaction would be harmful. |
| M5 · Payment and tickets | F06–08, F11, V6, simulator, worker, reconciliation, scan and refund. | T05–10, T13 end to end. Explain how an uncertain payment differs from failure. |
| M6 · Operations | F13–15, V7, admin recovery, ownership, sales reports, cancellation batches. | T11, T14–15. Explain why sold seats and money collected differ. |
| M7 · Real time and performance | F12, F16. Measure polling, add WebSockets, benchmark Valkey against the baseline. | T02, T12. Explain which data can be stale. Keep evidence even if a cache adds no benefit. |
| M8 · Delivery | CI, reproducible containers, monitoring, accessible UI review, free-tier preview only when authorized. | T01–16 with outcomes recorded. Explain hosting limits and demo recovery. |
| M9 · Optional | F17 and F18 independently. Add only after a demonstrated need. | Compare complexity and metrics to M8. Retain the simpler option if it wins. |

**Definition of done for each milestone**

- [ ] Relevant acceptance conditions and negative cases pass or are explicitly recorded as blocked.
- [ ] README includes clean setup, sample accounts for local mode, configuration, commands and rollback or reset instructions for disposable data.
- [ ] OpenAPI and database migration history match implementation. Add a brief decision record for changed assumptions.
- [ ] No personal data, secrets, real payment details, unrelated repository edits or paid resources.
- [ ] UI is usable on phone and desktop with keyboard and readable error messages.
- [ ] PJ can describe one failure, trace the request and make one small change without AI.
- [ ] Handoff lists files changed, actual commands and results, known limitations and the next milestone. Wait for the next instruction.

**Prompt for a new Codex session after design approval**

> Read RESERVEX.md completely. Work only inside a fresh, dedicated ReserveX folder. Implement M1 only. First check the local toolchain and repository boundaries. Make the smallest runnable React → Spring Boot → local PostgreSQL path with a health read, Flyway V1, tests and startup documentation. Do not connect to any existing Supabase project, use cloud credentials, deploy, push or start later milestones. Explain why each dependency exists and demonstrate the verification commands you actually ran. Finish with a two-minute interview walkthrough and one debugging exercise.

## 11. Tool recommendations and primary references

These are optional aids. No connection or installation is assumed. Use local tools with synthetic fixtures. Free hosted tiers have separate terms and limits from the underlying open-source software.

| When | Tool | ReserveX task and limit |
|---|---|---|
| Design review | [Google Stitch Skills](https://github.com/google-labs-code/stitch-skills) | Use the three prompts in section 3. Export selected references to the design folder when authorized. Consolidate consistent tokens into DESIGN.md. Treat generated UI as a visual reference and verify accessibility and state behaviour independently. |
| Design review | [Mermaid](https://github.com/mermaid-js/mermaid) | Preview the topology, sequence and ER diagrams in a Markdown renderer with Mermaid support. No design subscription needed. |
| First APIs | [Bruno](https://github.com/usebruno/bruno) | Save a local collection for login, hold, conflict and payment retries. Store secrets outside version control. The open-source core is sufficient. |
| First working seat screen | [Microsoft Playwright MCP](https://github.com/microsoft/playwright-mcp) | Explore keyboard and screen-reader labels with a coding assistant. Use two isolated Playwright test contexts for the repeatable contention test. An MCP session is optional. |
| Hosted development DB | [Supabase MCP](https://supabase.com/docs/guides/ai-tools/mcp) | If connected, scope to the ReserveX development project and select read-only access. Inspect indexes and migration results. Do not authorize broad access to unrelated projects. Use Flyway to change schema. |
| Later delivery | GitHub Actions and native hosting integrations | Run checks on changes. Keep public deployment separate from the build. Skip optional tools if they require spending. |

### References for engineering decisions

- [PostgreSQL row locks](https://www.postgresql.org/docs/current/explicit-locking.html), [Read Committed behavior](https://www.postgresql.org/docs/current/transaction-iso.html), [partial unique indexes](https://www.postgresql.org/docs/current/indexes-partial.html) and [time functions](https://www.postgresql.org/docs/current/functions-datetime.html) explain the concurrency and expiry primitives.
- [Spring Security CSRF](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html) and [Spring Boot Testcontainers](https://docs.spring.io/spring-boot/reference/testing/testcontainers.html) guide browser protection and integration setup.
- [Supabase database connections](https://supabase.com/docs/guides/database/connecting-to-postgres), [Data API exposure](https://supabase.com/docs/guides/api/securing-your-api) and [plan limits](https://supabase.com/pricing) apply before connecting a hosted project.
- [Vercel external rewrites](https://vercel.com/docs/rewrites), [Hobby plan](https://vercel.com/docs/plans/hobby) and [Render free services](https://render.com/docs/free) inform the proposed demo topology. Recheck quotas and compatibility before deployment.
- [W3C timing guidance](https://www.w3.org/WAI/WCAG22/Understanding/timing-adjustable.html) describes time-limited ticket purchases. [k6 metrics](https://grafana.com/docs/k6/latest/using-k6/metrics/reference/) explains how to interpret test outputs.

**Phase 0 boundary** — This is a product and technical design. There are no generated application files, mock payment records, hosted resources, measured results or approved visual assets in this deliverable.
