"""Run the M7A measurements against a fresh database on the ReserveX VM."""
import argparse
import contextlib
import json
import os
import secrets
import shutil
import socket
import subprocess as sp
import sys
import tempfile
import time
from pathlib import Path

LOAD = Path(__file__).resolve().parent
ROOT = LOAD.parents[1]
JAR = ROOT / "api/target/reservex-api-0.0.1-SNAPSHOT.jar"
CONTAINER = "reservex-postgres-1"
SOCKET = Path.home() / ".reservex/colima/reservex/docker.sock"
ENV = {key: os.environ[key] for key in ("PATH", "HOME", "JAVA_HOME", "TMPDIR") if key in os.environ}
TARGET = """
SELECT e.id, h.id, ss.id
FROM reservex.shows h JOIN reservex.events e ON e.id = h.event_id
JOIN reservex.show_seats ss ON ss.show_id = h.id JOIN reservex.seats s ON s.id = ss.seat_id
WHERE e.slug = 'midnight-frequencies' AND h.status = 'PUBLISHED' AND s.label = 'A5' AND NOT ss.blocked
ORDER BY h.starts_at LIMIT 1;
"""


def docker(*args, sql=""):
    return sp.run(["docker", "-H", f"unix://{SOCKET}", *args], input=sql, text=True,
                  stdout=sp.PIPE, check=True, timeout=20, env=ENV).stdout.strip()


def query(db, sql, *variables):
    return docker("exec", "-i", CONTAINER, "psql", "-X", "-qAt", "-U", "postgres",
                  "-d", db, "-v", "ON_ERROR_STOP=1", *variables, sql=sql)


@contextlib.contextmanager
def fixture():
    # Never reuse an existing database, even on a previous interrupted run.
    name = "reservex_m7a_" + secrets.token_hex(4)
    docker("exec", CONTAINER, "createdb", "-U", "postgres", name)
    identity = f"SELECT oid FROM pg_database WHERE datname='{name}'"
    oid = query("postgres", identity)
    try:
        query("postgres", f"GRANT CREATE ON DATABASE {name} TO reservex_migrator")
        yield name
    finally:
        if not oid.isdigit() or query("postgres", identity) != oid:
            raise RuntimeError("Database identity changed. Cleanup refused.")
        docker("exec", CONTAINER, "dropdb", "-U", "postgres", name)


def counts(db, phase):
    try:
        raw = query(db, (LOAD / "invariants.sql").read_text(), "-v", "phase=" + phase)
    except sp.CalledProcessError as error:
        # psql echoes only aggregate counts before raising on an invariant failure.
        if error.stdout:
            print("Rejected counts:", json.loads(error.stdout), file=sys.stderr)
        raise
    return json.loads(raw)


def compile_probe(work):
    sp.run(["unzip", "-q", JAR, "BOOT-INF/classes/*", "BOOT-INF/lib/*"], cwd=work, check=True)
    cp = ".:BOOT-INF/classes:BOOT-INF/lib/*"
    sp.run(["javac", "-proc:none", "-cp", cp, "-d", ".", LOAD / "PoolProbe.java"], cwd=work, check=True)
    return cp


class Api:
    def __init__(self, work, cp, db):
        self.log = work / "api.log"
        self.demo_password = secrets.token_hex(24)
        self.command = ["java", "-Xmx384m", "-XX:+ExitOnOutOfMemoryError", "-cp", cp, "PoolProbe", db]
        self.work = work

    def __enter__(self):
        with self.log.open("w") as log:
            self.api = sp.Popen(self.command, cwd=self.work, stdin=sp.PIPE, stdout=log, stderr=log,
                                text=True, env={**ENV, "RESERVEX_DEMO_PASSWORD": self.demo_password})
        self.reader = self.log.open()
        try:
            if self.message() != "READY 4":
                raise RuntimeError("Expected the normal four-connection pool")
        except BaseException:
            self.close()
            raise
        return self

    def message(self, command=None):
        if command:
            self.api.stdin.write(command + "\n")
            self.api.stdin.flush()
        deadline = time.monotonic() + 40
        while self.api.poll() is None and time.monotonic() < deadline:
            line = self.reader.readline()
            if line.startswith("PROBE "):
                return line[6:].strip()
            if not line:
                time.sleep(.05)
        raise RuntimeError("No pool probe response. Check the API startup and port 8081.")

    def close(self):
        self.reader.close()
        self.api.stdin.close()
        try:
            self.api.wait(timeout=15)
        except sp.TimeoutExpired:
            self.api.terminate()
            self.api.wait(timeout=10)

    def __exit__(self, *_):
        self.close()


def browse(api, mode, event, show):
    api.message("RESET")
    # Strip inherited k6 options, proxy settings and output destinations.
    command = ["k6", "run", "--quiet", "--no-usage-report", "--address", "",
               "--config", str(api.work / "k6.json"), "-e", "MODE=" + mode,
               "-e", "EVENT=" + event, "-e", "SHOW=" + show, LOAD / "browse.js"]
    run = sp.run(command, env=ENV, text=True, stdout=sp.PIPE, timeout=200)
    if not run.stdout.strip():
        raise RuntimeError("No k6 summary. Check the k6 errors above.")
    result = json.loads(run.stdout)
    if result.get("incomplete"):
        raise RuntimeError(f"Incomplete k6 run: {result}")
    return run.returncode, result


def contend(api, show, seat):
    command = [sys.executable, "-B", LOAD / "contend.py", show, seat, "--sync"]
    with sp.Popen(command, stdin=sp.PIPE, stdout=sp.PIPE, text=True, env=ENV) as buyers:
        if buyers.stdout.readline().strip() != "READY":
            raise RuntimeError("Unable to prepare the 100 buyers")
        api.message("RESET")
        report, _ = buyers.communicate("GO\n", timeout=40)
        return buyers.returncode, json.loads(report)


def measure(work, cp, mode, index):
    with fixture() as db, Api(work, cp, db) as api:
        before = counts(db, "before")
        event, show, seat = query(db, TARGET).split("|")
        race = mode == "race"
        if race:
            code, result = contend(api, show, seat)
        else:
            code, result = browse(api, mode, event, show)
        pool = json.loads(api.message("REPORT"))
        report = dict(mode=mode, run=index, http=result, pool=pool, before=before)
        try:
            report["after"] = counts(db, "after" if race else "before")
        finally:
            print(json.dumps(report), flush=True)
        if code or pool["timeouts"] or (not race and result["users"] != (3 if mode == "smoke" else 50)):
            raise SystemExit("Benchmark failed. Inspect the counters and k6 thresholds.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["smoke", "baseline", "race"])
    mode = parser.parse_args().mode
    if Path.cwd().resolve() != ROOT or not SOCKET.is_socket() or not JAR.is_file():
        sys.exit("Run from the ReserveX root with the local DB up and API packaged.")
    with socket.socket() as port:
        port.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        port.bind(("127.0.0.1", 8081))
    with tempfile.TemporaryDirectory(prefix="reservex-m7a-") as folder:
        work = Path(folder)
        ENV["DOCKER_CONFIG"] = folder
        (work / "k6.json").write_text("{}")
        cp = compile_probe(work)
        for index in range(1, 4 if mode == "baseline" else 2):
            if shutil.disk_usage(work).free < 1024 ** 3:
                sys.exit("Less than 1 GiB of disk space available. Stopping.")
            print(f"Starting {mode} {index}", file=sys.stderr, flush=True)
            measure(work, cp, mode, index)


if __name__ == "__main__":
    main()
