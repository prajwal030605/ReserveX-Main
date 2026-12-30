# Run the local performance tests

The [published measurements](../../docs/verification/m7a.md) cover two different questions. How long do reads take while 50 people browse? What happens when 100 signed-in customers try to hold **one** seat together?

## Prerequisites

Use the [ReserveX local setup](../../README.md#run-the-backend) on Apple Silicon, with JDK 21, Python 3.10 or newer, unzip and the project’s Colima profile. The runner uses that profile's Unix socket and the Compose database on loopback. Keep port 8081 free. The regular preview may stay on 8080 and 5173.

Use `k6` on your PATH. To reproduce the tested version in a private directory for this terminal only, use the [Grafana k6 2.4.0 release](https://github.com/grafana/k6/releases/tag/v2.4.0). The commands below are for macOS ARM64. Verify the archive before running it.

```sh
tools_dir="$(mktemp -d)"
asset=k6-v2.4.0-macos-arm64.zip
curl -fLsS "https://github.com/grafana/k6/releases/download/v2.4.0/$asset" -o "$tools_dir/$asset"
expected=5715745adf4e5ebc92965b26b7785e54e685a370466448cb587b383330a24f20
printf '%s  %s\n' "$expected" "$tools_dir/$asset" | shasum -a 256 -c - &&
  unzip -jp "$tools_dir/$asset" '*/k6' > "$tools_dir/k6" &&
  chmod 700 "$tools_dir/k6" &&
  export PATH="$tools_dir:$PATH"
k6 version
```

From the repository root, start the local VM and database if needed. Package the revision you want to measure. The runner reads the existing JAR, so rebuild after changes.

```sh
export JAVA_HOME="$(/usr/libexec/java_home -F -v 21)"
export PATH="$JAVA_HOME/bin:$PATH"
scripts/toolchain.sh start
scripts/toolchain.sh db-up
(cd api && ./mvnw -B -ntp package -DskipTests)
git rev-parse HEAD
```

## Run in order

```sh
python3 -B -m unittest discover -s tests/load -v
python3 -B tests/load/run.py smoke
python3 -B tests/load/run.py baseline
python3 -B tests/load/run.py race
```

- **Smoke** checks response contents and a short 2-second ramp followed by 6 seconds at three users. It exercises the same output and validation as a full run.
- **Baseline** starts a fresh API and database three times. Each trial makes one cold listing request, repeats it 30 times, ramps up for 30 seconds and holds 50 virtual users for 120 seconds. They cycle through listing, detail and seat reads with one second between requests. Allow about eight minutes. Each trial checks listing p95 below 500 ms and an unexpected response rate below 1%.
- **Race** uses the normal HTTP signup and login paths. It prepares two groups of 50 across separate login windows to respect the default limit. Allow over a minute for setup. All buyers wait at one barrier before requesting A5. Setup is excluded from the race timings. The strict pass condition is one valid hold, 99 matching seat conflicts and no other outcomes.

Progress and diagnostics go to standard error. Standard output contains one JSON object per completed trial. Redirect it to a private file outside the repository to compare runs. Keep the same commit, hardware, workload, JDK, pool and fixture for repeat measurements. Record the exact change being compared. Never aim these scripts at a hosted site.

## How it works

[run.py](run.py) creates a new random database for each trial. It uses the normal local profile, the default workers and a generated demo password in memory. [PoolProbe.java](PoolProbe.java) starts the packaged application with a HikariCP timing callback on a temporary classpath. There is no production metrics endpoint. The driver checks the database identity again before removing its own fixture. It leaves the development, test and preview databases alone.

[browse.js](browse.js) uses the event and show IDs read from the new database. [contend.py](contend.py) checks that the server has the same show and seat IDs before it registers anyone. Both use a fixed loopback address, direct connections and zero redirects. k6 usage reporting is disabled. [invariants.sql](invariants.sql) checks both the catalog and the effects of the requests. HTTP success alone cannot prove ownership.

Stop with **Ctrl+C** if memory or disk runs low, the machine becomes unresponsive or the API fails. An incomplete trial cannot serve as a baseline. Check a nonzero exit before interpreting any output. A forced process kill may leave an isolated database behind. Do not reset the Compose volume to clear a test.

## Compare Valkey with the normal catalog

The [M7C comparison](../../docs/verification/m7c.md) uses this same k6 workload on a single build. The experiment runs only through [compare.py](compare.py). The normal build has no Jedis dependency or cache service. Keep the standard application and your data separate from this experiment.

1. Follow the prerequisites above. Keep loopback ports 8081 and 16379 free. Use a separate checkout for the experiment if a Java process is already running from `api/target`.
2. Pull the pinned Valkey image into the **ReserveX VM**. Package the benchmark JAR with Spring Boot's managed Jedis client. [ValkeyDiscovery.java](ValkeyDiscovery.java) stays outside the application JAR. The driver compiles that class into its own temporary classpath.
3. Run the offline checks, short pair, full comparison and recovery drill from the repository root. Stop if a command fails. Let the timed trials run alone on the machine.

```sh
docker -H "unix://$HOME/.reservex/colima/reservex/docker.sock" pull \
  valkey/valkey@sha256:082126f460d612af52b7266ca1b20e870a2f03487c680fabd1d6c053f6d2d6b1
(cd api && ./mvnw -B -ntp -Pvalkey-benchmark -DskipTests package)
python3 -B -m unittest discover -s tests/load
python3 -B tests/load/compare.py smoke
python3 -B tests/load/compare.py baseline
python3 -B tests/load/compare.py recovery
```

**Comparison.** Allow about 16 minutes for six trials. Each trial uses a new API, empty database and freshly seeded catalog. The order is off/on, on/off, off/on. The driver prints the JAR digest and progress on standard error and writes one JSON record per completed trial on standard output. Only a successful exit counts. Record the revision with `git rev-parse HEAD`. The script checks sustained users, request failures, pool timeouts, unchanged data and actual cache activity. Hit counts include the ramp and initial probes.

**Isolation.** [valkey_local.py](valkey_local.py) creates a memory-limited, nonpersistent container for each enabled run. A temporary SSH tunnel across the local VM exposes Valkey on IPv4 loopback. The driver compares the process ID reported by Valkey through both paths before starting the API. It checks the container ID and ownership label before cleanup. No VM port rules, persistent volumes or public endpoints are added.

**Recovery.** [recovery.py](recovery.py) exercises publication, show cancellation, a missing key, corrupt JSON, cache loss during a hold and simulated purchase, and a cold cache restart. It checks the final allocation, payment, charge, ticket and refund counts independently with SQL. The control and experiment share only this drill's disposable catalog.

Run the [100-buyer test](contend.py) separately via `python3 -B tests/load/run.py race`. It measures the normal database transaction. To return to the ordinary API package, run `(cd api && ./mvnw -B -ntp clean verify)` with the usual local databases available.
