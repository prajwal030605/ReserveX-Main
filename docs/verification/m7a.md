# ReserveX M7A · Local performance baseline

30 December 2026 · [Application revision 528383d](https://github.com/prajwal030605/ReserveX-Main/commit/528383d89d9fc2100b4d2ba64d3b84c0f33a768b) · [Run the tests](../../tests/load/README.md) · [Machine-readable results](m7a.json)

**All three runs met the local targets.** With 50 virtual users, the Delhi listing p95 ranged from 7.76 to 9.41 ms. There were zero unexpected responses across 20,155 ramp and steady requests. The targets were a listing p95 below 500 ms and an unexpected response rate below 1%.

## Browsing

During the three sustained windows, k6 completed 17,891 reads at 49.67–49.76 requests per second. All measured steady requests started with 50 active users. Each row below describes its own trial. Latencies are in milliseconds.

| Run | Cold listing | Warm listing p50 | Warm listing p95 | Steady reads | Reads/s | All reads p50 | p95 | p99 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 51.525 | 1.66 | 4.30 | 5971 | 49.76 | 4.30 | 8.93 | 11.90 |
| 2 | 51.525 | 1.63 | 3.18 | 5960 | 49.67 | 4.21 | 7.63 | 9.86 |
| 3 | 54.282 | 2.45 | 4.54 | 5960 | 49.67 | 4.08 | 8.08 | 12.13 |

### Steady reads by route

| Route | Run | Reads | p50 | p95 | p99 |
| --- | ---: | ---: | ---: | ---: | ---: |
| Delhi listing | 1 | 1991 | 4.57 | 9.41 | 11.85 |
| Delhi listing | 2 | 1990 | 4.60 | 7.76 | 10.07 |
| Delhi listing | 3 | 1990 | 4.32 | 8.13 | 11.48 |
| Event detail | 1 | 1990 | 3.81 | 7.67 | 10.60 |
| Event detail | 2 | 1980 | 3.82 | 6.46 | 8.32 |
| Event detail | 3 | 1981 | 3.72 | 6.99 | 10.57 |
| Seat map | 1 | 1990 | 4.57 | 9.21 | 12.11 |
| Seat map | 2 | 1990 | 4.45 | 8.15 | 10.43 |
| Seat map | 3 | 1989 | 4.25 | 8.72 | 15.25 |

### Connection acquisition

| Run | Acquisitions | p50 | p95 | p99 | Max | Timeouts |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 7527 | 0 | 4 | 7 | 16 | 0 |
| 2 | 7520 | 0 | 3 | 5 | 12 | 0 |
| 3 | 7520 | 0 | 3 | 5 | 18 | 0 |

## Test conditions

| Setting | Value |
| --- | --- |
| Host | Apple M2, 8 CPU cores, 8 GiB RAM, macOS 27.2 on ARM64 |
| Database | PostgreSQL 17.12 Alpine, Docker 29.5.2 in the project Colima VM with 2 CPUs and 2 GiB configured |
| Application | OpenJDK 21.0.13.1, Spring Boot 4.2.1, local profile, 384 MiB heap limit, default background workers, Flyway V7, no Valkey or live push |
| Connection pool | HikariCP 7.1.0, 1 minimum idle, 4 maximum, 2,000 ms acquisition timeout |
| Clients | k6 2.4.0 for public reads, Python 3.10.2 standard library for the synchronized hold attempts |
| Fixture | 5 demo accounts, 6 venues, 160 physical seats, 6 events (5 approved), 7 shows (6 published), 220 seat offers (2 blocked) |

The [driver](../../tests/load/run.py) started a fresh JVM and a new database for each trial. Load went directly to the API on IPv4 loopback port 8081. The ordinary preview stayed on separate ports with a separate database on the same machine. Timing includes shared host and VM activity. All events and accounts were fictional.

### How to read the numbers

- **Cold** is the first listing request after the API seeded the catalog. It excludes application startup. We did not flush the operating system or PostgreSQL caches. **Warm** is the following 30 sequential listing requests before the ramp.
- [k6](../../tests/load/browse.js) added users over 30 seconds and sustained 50 for 120 seconds. Each user cycled through the Delhi listing, Midnight Frequencies details and the first show's seats, waiting one second after each response. This is a paced API workload. Browser rendering, public internet latency and maximum capacity remain unmeasured.
- The steady tables group requests by start time. Throughput divides all steady requests by 120 seconds. k6 durations cover sending, waiting for and receiving a response. The error check includes the ramp and steady period. An unexpected status, transport error or incorrect response body counts as a failure. A bad initial probe stops setup.
- [PoolProbe](../../tests/load/PoolProbe.java) uses the HikariCP callback to time acquiring a database connection. The browsing window includes probes, ramp, steady requests and scheduled work. The race window begins after buyer registration and login. Hikari uses a millisecond clock on this Mac. A zero can mean the acquisition completed in the same millisecond. The pool percentiles use nearest rank and have a different denominator from HTTP percentiles.

## Race for A5

[One hundred new customers](../../tests/load/contend.py) signed in across two login windows, keeping the normal IP limit. Each session obtained its own CSRF token and request key. All waited at one barrier, then attempted exactly one hold for A5 on the first night. The pool recorded 200 acquisitions during this measurement. No buyer retried.

| Measure | Result |
| --- | ---: |
| Created holds | 1 |
| HTTP 409 with SEAT_CONFLICT for A5 | 99 (99%) |
| Busy responses / other unexpected outcomes | 0 / 0 |
| HTTP 5xx / transport errors | 0 / 0 |
| HTTP p50 / p95 / p99 | 157.71 / 234.86 / 241.67 ms |
| Pool acquisition p50 / p95 / p99 | 58 / 112 / 155 ms |
| Max acquisition / pool timeouts | 170 ms / 0 |
| First to last request start | 24.88 ms |
| First request start to last reply | 244.91 ms |
| Burst throughput, including conflicts | 408.32 attempts/s |

These timings include each client's connection, request and decoding work. The single burst provides no estimate of sustained sales per second. One buyer obtained a five-minute hold. No sale occurred.

### Independent database checks

The [read-only SQL checks](../../tests/load/invariants.sql) used the first night's inventory row, the exact amount and the saved response for each buyer. The race ended with 105 accounts, 100 distinct buyer requests, one active A5 allocation at ₹4,999, one hold event and 99 recorded conflicts. There were zero duplicate owners, releases, payments, payment events, simulator operations, refunds, tickets or admissions. Every browsing trial preserved the initial counts and created zero orders.

## Query plan and checks

On a separate seeded catalog we ran `EXPLAIN (ANALYZE, BUFFERS)` as the application role on the [listing query](../../api/src/main/java/com/reservex/catalog/Discovery.java). The inputs were Delhi, page one, empty search and category, no date or price filter, and a limit of 21 including the extra pagination row.

The [captured PostgreSQL plan](m7a-plan.txt) returned five rows. It scanned six events, used `ix_public_shows` for published performances and checked `uq_live_allocation` for occupants. The branch using `ix_active_show_orders` never ran because the fixture contained no allocations. Planning took 2.286 ms and execution took 0.381 ms for this one query. This small sample cannot predict the plan on a large catalog with many historical orders.

Eight offline tests covered lost responses, incorrect conflicts, interrupted runs, failure reporting and cleanup safety. Live negative checks rejected the wrong seat before registration, rejected mismatched IDs during k6 setup and failed the race SQL against an untouched catalog. The last check retained the counts and returned the expected nonzero exit. The Java verification suite passed 149 tests. All 220 packaged entries under `BOOT-INF/` matched a clean rebuild of the measured revision.

## What to take forward

The normal browsing workload met its targets at this size. The synchronized race had higher connection acquisition times, with no timeouts. A public catalog cache would leave the seat ownership transaction in PostgreSQL. Keep this workload and its cold and warm results for the later cache comparison. No cache, real-time transport or hosting change was made. The contention result covers 100 buyers only. Larger bursts and production traffic remain unmeasured.
