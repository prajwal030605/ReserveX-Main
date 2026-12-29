# ReserveX

ReserveX is an event booking project about a race between two buyers. Both can select A6. When they ask to hold it, only one should get the seat. If the other buyer requested A6 and A7 together, that buyer should get neither seat and a clear way to try again.

**Current stage · M1 complete** — The React page checks Spring Boot and local PostgreSQL with one request. It distinguishes an unreachable API from a database problem and lets you retry without reloading. Flyway creates the users and roles tables. Accounts and event booking are still planned.

[Desktop status screen](docs/screenshots/status-desktop.png) · [Phone during a database outage](docs/screenshots/database-outage-phone.png)

To run the complete local demo, [start the backend](#run-the-backend), then [start the web app](#run-the-web-app) in another terminal. No cloud service or account is required.

## Run the backend

### 1. Start PostgreSQL

The tested setup is an Apple Silicon Mac with Git, JDK 21, Colima, the Docker CLI, Docker Compose and OpenSSL. Start in the ReserveX Git root. The first run downloads a Linux VM image and PostgreSQL 17.12. No Supabase account or hosted database is needed.

```sh
scripts/toolchain.sh start
scripts/toolchain.sh db-up
```

The [Compose service](infra/compose.yaml) listens on `127.0.0.1:15432`. The [bootstrap script](infra/bootstrap.sql) sets up database logins and a separate test database. The setup generates private password files under `~/.reservex/`. Keep them with the local installation and out of Git. If upgrading from M1A, compare the VM’s existing port rules with [the new rules](infra/lima-override.yaml) before replacing any custom settings.

### 2. Build, test and run

The [Maven Wrapper](api/.mvn/wrapper/maven-wrapper.properties) downloads Maven 3.10.3 on first use. These commands select Java 21 without changing the default JDK.

```sh
cd api
JAVA_HOME="$(/usr/libexec/java_home -F -v 21)" ./mvnw clean verify
/usr/libexec/java_home -F -v 21 --exec java -jar target/reservex-api-0.0.1-SNAPSHOT.jar
```

If your terminal already uses JDK 21, the two commands inside `api/` are `./mvnw clean verify` and `java -jar target/reservex-api-0.0.1-SNAPSHOT.jar`.

Check for 19 tests with zero failures, errors or skips and `BUILD SUCCESS`. The tests use `reservex_test` and roll back their fixtures. The JAR uses `reservex`. On first startup in each database, Flyway applies [V1](api/src/main/resources/db/migration/V1__users_and_roles.sql). Later starts validate the existing migration.

### 3. Check database readiness

After `Started ReserveXApplication`, open a second terminal at the repository root.

```sh
scripts/toolchain.sh db-history
curl -i --max-time 10 http://127.0.0.1:8080/api/v1/health
```

Expect one successful SQL migration, version 1, labelled `users and roles`. The [health endpoint](api/src/main/java/com/reservex/health/HealthController.java) runs `SELECT 1` through the application's connection pool. A successful query returns HTTP 200 with `{"status":"UP","database":"UP"}`. Both success and failure responses set `Cache-Control: no-store` so clients get a fresh result. The root path `/` still returns 404.

You can also open [tests/bruno](tests/bruno/) as a collection in Bruno and send **Check database readiness**. It checks the healthy response and the cache policy on port 8080.

## Run the web app

Leave the JAR running on **8080**. In a second terminal at the repository root, use Node.js 24.22.1. With NVM installed, `nvm use` reads [.nvmrc](.nvmrc). Skip that command if the selected Node version already matches. The root npm workspace installs the frontend and test tools from one lockfile.

```sh
nvm use
npm ci
npm run dev
```

Open [ReserveX on port 5173](http://127.0.0.1:5173/). Expect **All systems ready**, with **Up** for both services. The page checks on load and on **Check again**. The time shows the last completed check. The [Vite proxy](web/vite.config.ts) forwards `/api/v1/health` to Spring Boot. PostgreSQL credentials stay on the server.

### Run the browser tests

Keep the backend and database running. From the repository root with the same Node version, install Playwright's Chromium headless shell once, then run the tests.

```sh
npx playwright install chromium --only-shell --no-remove
npm run test:e2e
```

The test command runs `npm run build` to type-check and bundle the app, starts a local preview on **4173**, then stops that preview after seven tests. The real API must be available. Separate tests simulate network failure, error responses, malformed data and a stalled request. Failure screenshots stay in `tests/e2e/test-results/`.

## Verify recovery

**API outage.** With the page open, stop the JAR with **Ctrl+C**. Select **Check again**. The API shows **Unavailable** and PostgreSQL shows **Unknown**. Restart the JAR from step 2, wait for startup and select **Try again**. Both rows should return to **Up**.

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
| [web/src/status/](web/src/status/) | [Request and response checks](web/src/status/readiness.ts) and [React status page](web/src/status/StatusPage.tsx). |
| [tests/e2e/](tests/e2e/) | [Playwright tests](tests/e2e/readiness.spec.ts) against the built frontend. |
| [docs/openapi.yaml](docs/openapi.yaml) | Current HTTP response contract for the local API. |
| [docs/design/](docs/design/) | Follow the customer journey from [discovery](docs/design/01-discovery-desktop.png) to a [seat conflict](docs/design/05-conflict-phone.png) or [checkout](docs/design/06-checkout-desktop.png). |
| [docs/architecture/](docs/architecture/README.md) | Trace the proposed system, reservation sequence and data model. |
| [scripts/toolchain.sh](scripts/toolchain.sh) | Start, test and stop the project’s local Docker environment. |
| [infra/](infra/) | Local PostgreSQL, database provisioning and VM port rules. |
| [.nvmrc](.nvmrc) | Specify the Node.js version used for the project. |

The local project notes include `STATUS.md` for progress, `LEARNING.md` for walkthroughs and `INTERVIEW.md` for practice. The original Stitch prototypes live separately under `.stitch/`.

Next, M2 adds customer registration, sign-in, session security and role checks. Load testing comes later in `tests/load/`.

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
