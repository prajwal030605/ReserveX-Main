# ReserveX

ReserveX is an event booking project about a race between two buyers. Both can select A6. When they ask to hold it, only one should get the seat. If the other buyer requested A6 and A7 together, that buyer should get neither seat and a clear way to try again.

**Current stage · M1B.2** — Spring Boot now connects to local PostgreSQL. Flyway creates the users and roles tables. The build runs 15 database checks and two HTTP tests. Database readiness, React and booking features come later.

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

Check for 17 tests with zero failures, errors or skips and `BUILD SUCCESS`. The tests use `reservex_test` and roll back their fixtures. The JAR uses `reservex`. On first startup in each database, Flyway applies [V1](api/src/main/resources/db/migration/V1__users_and_roles.sql). Later starts validate the existing migration.

### 3. Check the results

After `Started ReserveXApplication`, open a second terminal at the repository root.

```sh
scripts/toolchain.sh db-history
curl -i -H 'Accept: application/json' http://127.0.0.1:8080/
```

Expect one successful SQL migration, version 1, labelled `users and roles`. Restart the JAR and run `db-history` again. The row and its installation time should be unchanged.

**HTTP 404 at `/` is expected.** Tomcat is listening and there is no handler for that path. A dedicated database readiness endpoint is planned for M1B.3.

### 4. Stop without losing data

Press **Ctrl+C** in the server terminal to stop it. If port 8080 is busy, append `--server.port=8081` to the Java command and change the request URL to port 8081.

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
| [docs/design/](docs/design/) | Follow the customer journey from [discovery](docs/design/01-discovery-desktop.png) to a [seat conflict](docs/design/05-conflict-phone.png) or [checkout](docs/design/06-checkout-desktop.png). |
| [docs/architecture/](docs/architecture/README.md) | Trace the proposed system, reservation sequence and data model. |
| [scripts/toolchain.sh](scripts/toolchain.sh) | Start, test and stop the project’s local Docker environment. |
| [infra/](infra/) | Local PostgreSQL, database provisioning and VM port rules. |
| [.nvmrc](.nvmrc) | Specify the Node.js version used for the project. |

The local project notes include `STATUS.md` for progress, `LEARNING.md` for walkthroughs and `INTERVIEW.md` for practice. The original Stitch prototypes live separately under `.stitch/`.

Next, the API will report whether PostgreSQL can actually answer a query. Then `web/` will hold React and TypeScript. Browser and load tests will go in `tests/e2e/` and `tests/load/` when those workflows exist.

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
