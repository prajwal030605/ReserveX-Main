# M8A · Run and observe ReserveX locally

A fresh checkout can start a seeded site with its own database. The [acceptance audit](m8a-acceptance.md) separates the evidence for each of the 16 product scenarios. Deployment remains pending.

## Repeat the demo

Use the [prerequisites and startup command](../../README.md#try-a-clean-demo) in the repository root. Allow time on the first run to download dependencies and container images. Free ports 4180 and, for monitoring, 3300 are required. On the tested Apple Silicon setup, Colima runs the dedicated ReserveX VM with host mounts disabled.

1. Start `./scripts/demo.sh --monitor` and wait for both local URLs. The script checks the built page, catalog, Grafana login requirement, live scrape and all dashboard queries. Each password file stays inside a private temporary directory. Keep this terminal open.
2. Open [the site](http://127.0.0.1:4180/) in two separate browser profiles. Use `customer.one@demo.reservex.test` and `customer.two@demo.reservex.test` with this run’s demo password. Choose Midnight Frequencies and the same performance in each browser. Hold A6 in one. The other should show it held. Release and watch both screens update.
3. Open [local operations](http://127.0.0.1:3300/d/reservex-local/) as `admin` using the Grafana password file. Allow two five-second samples for rates. A successful first hold increments the win count once. A second browser that sees the live update may avoid submitting a conflicting request entirely.
4. Press **Ctrl+C** in the demo terminal. The launcher removes this run’s Compose project, volumes, private files and Mac tunnel. The regular development database and preview are independent. Omit `--monitor` for the three-container app.

The [launcher](../../scripts/demo.sh) builds the JAR and browser assets in a temporary directory. It copies them into stopped [containers](../../infra/demo/compose.yaml) pinned by digest. That works without a Docker build plugin or VM bind mounts. This costs a fresh build on every launch. For frequent edits, use the [persistent development setup](../../README.md#run-the-backend).

## What stays private

Nginx serves the built app and forwards API requests and seat WebSockets on one origin. A separate session cookie keeps logout independent of the development preview. Only the site and authenticated Grafana publish loopback ports. PostgreSQL, the Java port, Prometheus and the management port have no host mappings. Demo passwords are generated per run. The API receives the migration and runtime credentials through Spring’s configuration tree. Only PostgreSQL receives its bootstrap administrator password.

The default API exposes no Actuator endpoints. In the [monitoring profile](../../api/src/main/resources/application-monitoring.properties), only the Prometheus endpoint is available on the API container’s loopback listener. Prometheus shares that network namespace. Grafana queries Prometheus over the Compose network. Treat local Docker access as privileged.

## Reading the dashboard

![Local Grafana after one hold and one conflict](../screenshots/local-monitoring.png)

This [dashboard](../../infra/monitoring/grafana/dashboards/reservex.json) shows a short functional test. Use the [controlled trials](m7a.md) for performance comparisons.

| Signal | Interpretation |
| --- | --- |
| API scrape | A successful scrape means Prometheus reached the listener. Database readiness has its own check. Failed scrapes make dependent cards unknown. |
| Holds, seat conflicts and expirations | A committed reservation outcome counts once. Requests replayed with the same key still contribute to HTTP traffic. Counts reset on process restart. |
| Reconciliations | Count of payment jobs reopened automatically or by an admin. Completion still depends on the worker. |
| API and SQL p95 | Estimated from one minute of histogram buckets. The seat query includes execution and lock waits. Quiet intervals can have no estimate. A 409 is separate from a 5xx fault. |
| Oldest outstanding work | Age of a claimable payment, refund, booking notification or show cancellation job, including reclaimable leases. Hold history and future retries are excluded. The refund series includes unresolved failures. The lock series samples current application-role waits, so short waits can fall between samples. |
| Connections | HikariCP shows active, maximum and waiting connections. The gauge sampler runs once every five seconds. A failed database sample leaves a gap. Scraping itself runs no SQL. |

The [request filter](../../api/src/main/java/com/reservex/http/RequestMetrics.java) returns a generated `X-Request-Id`. Match it to an error body and the server log. Module, outcome and status are bounded metric labels. Request IDs, user data, raw routes and ticket contents stay out of labels.

## Verification

| Local check | Observed result |
| --- | --- |
| Java 21 and PostgreSQL | 155 standard tests and 92 integration tests passed. The local 100-buyer test passed. Development and test snapshots matched. The clean demo applied all eight SQL migrations through V7. |
| Browser and API | Chromium passed 56 seeded cases, one delayed phone-entry flow and 20 empty-catalog cases. The empty run skipped 36 fixture-specific cases. Bruno passed 30 seeded checks and 15 empty-catalog checks. |
| Live boundary | The 257th socket was refused after 256 local subscriptions. A released slot was reusable. Two browser sessions observed the hold and release, kept login through a deep-link reload and received 403 on a write without CSRF. Logout preserved a separate local cookie. |
| Monitoring | All 16 queries across 10 panels ran. Retrying one 201 and one 409 left exactly one win and one conflict. Pausing the API showed scrape failure and unknown counters. Resuming restored the values. Anonymous dashboard access returned 401. Management requests through the web app returned 404. |
| Regression tools | 18 offline load-driver tests and the local k6 smoke check passed. The isolated benchmark owns Hikari’s single metrics tracker. Normal monitoring uses Micrometer. |

## Automated checks

The [workflow](../../.github/workflows/ci.yml) runs on pushes and pull requests to main. It builds from the npm lockfile, checks demo configuration, runs offline driver tests, starts disposable PostgreSQL, checks the Java suite and compares successful Flyway history with every versioned SQL file. It runs 91 integration cases and the seeded Chromium suite. The 100-buyer burst and k6 remain local. CI uses generated credentials and has read-only repository access. See the [run history](https://github.com/prajwal030605/ReserveX-Main/actions/workflows/ci.yml) for the outcome of each revision.
