# M7C · Does Valkey make the Delhi catalog faster?

**Keep PostgreSQL alone for this catalog.** Across three matched pairs on 30 December 2026, the median listing p95 increased from **9.57 ms to 13.61 ms** with Valkey. Every pair favored the control. The cache answered 99.55% of key lookups, but the API still had to query PostgreSQL for current availability. The extra network call and decoding work bought no measurable benefit at this size.

[Reproduce the experiment](../../tests/load/README.md#compare-valkey-with-the-normal-catalog) · [Full measurements](m7c.json) · [Query plans](m7c-plan.txt) · [Original baseline](m7a.md) · [Live seats and recovery](m7b.md)

## What changed

The [default query](../../api/src/main/java/com/reservex/catalog/Discovery.java) returns public event text and the latest show information together. The [experimental reader](../../tests/load/ValkeyDiscovery.java) asks the same query for the event version in place of four text fields. Both paths use the same SQL for filtering, page boundaries, publication, sales windows, prices, availability and accessibility. The seat map bypasses the cache.

The experiment reads the page's public event texts in one `MGET`. Keys contain a public event ID and version. Values contain that identity, title, slug, category and description. They expire after 60 seconds. On a miss, one query fetches missing approved entries and the client writes them with a TTL. Publication changes the version, and PostgreSQL chooses the visible events on every read. A cancelled show can disappear while its text remains in memory. A connection failure, invalid JSON or concurrent version change falls back to a fresh complete database read.

Jedis 8.0.2 is included only by the `valkey-benchmark` Maven profile. The driver compiles the experimental reader separately. The normal API needs neither the client nor the server. No migration or HTTP contract change was required.

## Six local trials

Each trial used one cold listing and 30 warm listings, followed by a 30-second ramp and 120 seconds with 50 browsing users. They cycled through listing, detail and seat map with one second between responses and the next request. Cold excludes JVM startup. Each row reports milliseconds except counts and throughput. The table groups pairs for comparison. The middle pair ran with Valkey first.

| Pair and cache | Cold | Warm p95 | Listing p50 | Listing p95 | Listing p99 | Detail p95 | Seats p95 | Steady reads | Reads/s |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 off | 49.34 | 3.79 | 4.46 | 9.57 | 12.21 | 8.29 | 9.68 | 5969 | 49.74 |
| 1 on | 59.91 | 5.81 | 7.04 | 13.40 | 16.06 | 11.03 | 11.95 | 5950 | 49.58 |
| 2 off | 54.80 | 3.31 | 5.14 | 9.42 | 12.78 | 7.68 | 9.74 | 5956 | 49.63 |
| 2 on | 61.57 | 5.06 | 6.86 | 14.96 | 23.26 | 13.60 | 12.84 | 5938 | 49.48 |
| 3 off | 57.24 | 3.69 | 5.19 | 10.09 | 11.98 | 8.12 | 9.98 | 5964 | 49.70 |
| 3 on | 61.23 | 4.34 | 7.03 | 13.61 | 16.48 | 11.60 | 12.24 | 5959 | 49.66 |

Across ramp and sustained traffic the control served 20,154 requests and the experiment served 20,112. All 40,266 passed the [status and response checks](../../tests/load/browse.js). Each trial met the local targets of listing p95 below 500 ms and unexpected responses below 1%. There were zero conflicts, HTTP 5xx responses or unexpected results in browsing. Database counts matched before and after each trial, with zero orders, allocations and financial effects.

The headline uses the middle of three trial p95s per mode. The median detail p95 rose from 8.12 to 11.60 ms. Seat requests also slowed, even though they bypass the cache. Shared resources and run-to-run noise can affect all three routes. Median throughput was 49.70 and 49.58 reads/s respectively. One-second pauses constrain this workload to about 50 reads/s, so it cannot establish maximum capacity.

## Resource cost

[PoolProbe](../../tests/load/PoolProbe.java) measured Hikari acquisition times in milliseconds across probes, ramp, sustained traffic and scheduled work. A zero can mean the connection was acquired in the same clock tick. API CPU is process time during the browsing test. RSS is resident memory sampled at the end of each run, in MiB.

| Pair and cache | Acquisitions | p50 | p95 | p99 | Max | Timeouts | API CPU seconds | End RSS |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 off | 7530 | 0 | 3 | 6 | 15 | 0 | 17.49 | 182.55 |
| 1 on | 7539 | 0 | 5 | 8 | 15 | 0 | 19.44 | 204.72 |
| 2 off | 7517 | 0 | 3 | 6 | 13 | 0 | 18.21 | 188.17 |
| 2 on | 7513 | 0 | 7 | 12 | 199 | 0 | 18.65 | 183.83 |
| 3 off | 7525 | 0 | 4 | 7 | 37 | 0 | 17.67 | 200.33 |
| 3 on | 7548 | 0 | 5 | 8 | 13 | 0 | 19.67 | 200.97 |

Median API CPU rose from 17.67 to 19.44 seconds. The largest individual pool wait was 199 ms in the second enabled run. No trial reached the two-second acquisition timeout. The measurements cannot isolate a cause for that single wait.

| Pair | Hits | Misses | Hit rate | Expired | Evicted | Valkey CPU seconds | Peak allocated MiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 on | 13583 | 77 | 99.44% | 10 | 0 | 0.61 | 1.12 |
| 2 on | 13579 | 35 | 99.74% | 10 | 0 | 0.61 | 1.10 |
| 3 on | 13594 | 71 | 99.48% | 10 | 0 | 0.62 | 1.12 |

Valkey INFO reported 40,756 hits and 183 misses. These count keys, including probes and ramp traffic. Concurrent requests can miss the same expired key before its replacement arrives. Memory is Valkey's allocator peak. CPU is the change in Valkey user and system CPU across the trial. These figures exclude the SSH tunnel and VM overhead.

## Conditions and limits

- Apple M2, eight CPU cores, 8 GiB RAM, macOS 27.2 ARM64. The ReserveX Colima VM runs PostgreSQL 17.12 Alpine and Docker 29.5.2. The usual preview stayed up on separate ports and a separate database.
- Temurin 21.0.13, Spring Boot 4.2.1, local profile, default workers, 384 MiB Java heap limit, Hikari minimum one and maximum four. Each trial used a new JVM and a new database through V7. The normal and experimental builds share the same application sources.
- Five demo accounts, six venues, 160 physical seats, six events with five approved, seven shows with six published, 220 offers with two blocked. All data was fictional.
- k6 2.4.0, Python 3.10.2 and the same public routes and pacing as M7A. The original M7A build predates live seats, so both modes were measured again on the same benchmark JAR. [The results file](m7c.json) identifies the parent revision, JARs and separately compiled adapter. The trial runner used the parent's password generation inside startup. The recovery drill later moved that generation to construction so it could reuse the same demo accounts across a restart.
- Valkey 8.1.13 ran only in the enabled trials, in a new container with 16 MiB of key space, a 64 MiB memory limit, persistence disabled and a temporary loopback SSH forward. That extra hop is part of these timings. This experiment measures this setup and catalog. It cannot predict a larger catalog, a different network or a colocated cache.

## Correctness under failure

The [recovery drill](../../tests/load/recovery.py) compared the same catalog before and after enabling the cache. Cold and warm listing and detail responses matched apart from the advancing database clock. Every key had the expected public fields and a positive TTL of at most 60 seconds. Corrupt JSON and a deleted key both produced the correct response. A revised event remained hidden until approval. The visible count rose from five to six on approval and fell back to five on show cancellation.

With the cache warm, holding A5 immediately changed both counts from 59 to 58. We stopped Valkey and the forward, retried the hold with its original key, and paid with the simulator. The same order and expiry survived. On restart Valkey had zero keys. Reading the catalog refilled five, and A5 was booked. SQL showed one confirmed order, one live allocation, one applied payment, one successful charge, one valid ticket and zero refunds.

### Query plans

The [two PostgreSQL plans](m7c-plan.txt) came from an untimed, read-only session with the application role on a separate fresh catalog. Both queried Delhi, page one, with no price, search, category or date restriction. Both returned five rows, used `ix_public_shows` and checked `uq_live_allocation`. The estimated row width fell from 368 to 248 bytes. Both queries still performed the inventory work. The single execution times of 0.497 and 0.347 ms exclude the Valkey round trip and have different warm-up conditions. Use the six HTTP trials to judge the end-to-end result.

### Race for A5

The [separate HTTP race](../../tests/load/contend.py) ran on the ordinary application package. We registered and authenticated 100 fictional buyers across two login windows, then released them at one barrier. There was **one winning hold and 99 matching HTTP 409 conflicts**. No busy responses, HTTP 5xx, transport failures or other unexpected outcomes occurred. [SQL](../../tests/load/invariants.sql) confirmed one unreleased A5 allocation, 99 recorded conflicts and zero duplicate owners, charges, tickets or admissions.

| Measure | p50 | p95 | p99 |
| --- | ---: | ---: | ---: |
| HTTP attempt in ms | 144.65 | 216.13 | 221.07 |
| Connection acquisition in ms | 53 | 129 | 149 |

The burst finished in 225.54 ms, or 443.39 attempts/s including conflicts. The pool recorded 200 acquisitions and zero timeouts. The race covers 100 buyers. Sustained sales throughput and larger bursts were outside this check.

## Full local recheck through M7

| Area | Evidence from this run |
| --- | --- |
| Setup, migrations and ordinary API | Clean Java 21 verification passed all 149 tests. The five browser and Bruno databases each applied all eight migrations through V7. Development and test snapshots matched before and after verification. |
| Reservations, payments, entry, refunds, operations, reporting, live updates | All 92 tests across 14 Testcontainers classes passed with PostgreSQL. No skips. The dedicated test forward on 15433 kept the normal preview available. |
| Discovery, account access, moderation and booking journeys | TypeScript and Vite production builds passed. All 56 [Playwright scenarios](../../tests/e2e/) passed on the standard catalog. The separate phone entry test passed with delayed payment, manual admission, duplicate handling and camera replay. |
| Empty catalog and HTTP examples | 20 browser checks passed and 36 required seeded fixtures. [Bruno](../../tests/bruno/) passed 30 checks over 28 demo requests. On the empty catalog it passed 15 checks and skipped 15 demo requests. |
| Live seat resilience | Real push, stale replies, lost messages and polling passed. The API accepted 256 local subscriptions, returned 429 on the next upgrade and reused a freed slot. |
| Performance and failure handling | 18 offline driver tests, both smoke modes, six full trials, a separate HTTP race and the cache-loss drill passed. No duplicate seat owners were found in the five regression databases. |

**T12 with both dependencies unavailable.** We repeated the [checkout restart drill](m7b.md#t12--restart-during-checkout) with no Valkey server, WebSockets disabled in both browsers and delayed simulated success. A guest selected A5 and A6. After the buyer held A5, polling marked A5 held and preserved A6. We stopped the Java process and reloaded checkout. The page offered a retry without a payment action or success message. After restarting the API and signing back in, the same order and exact deadline returned. Checkout went from pending to confirmed and the guest saw A5 booked. There was one hold POST and one payment POST. SQL confirmed a single charge, allocation and valid ticket, with no refund or duplicate owner.

The tests used Chromium, fictional accounts, local databases and simulated payments. Hosted routing, multi-instance push, deployment and T16 remain outside this local milestone.
