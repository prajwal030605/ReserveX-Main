"""M7C. Matched public reads with and without a disposable Valkey server."""
import argparse
import contextlib
import hashlib
import json
import shutil
import socket
import subprocess as sp
import sys
import tempfile
from pathlib import Path

import run
import valkey_local


def compile_experiment(work):
    cp = run.compile_probe(work)
    if not list((work / "BOOT-INF/lib").glob("jedis-*.jar")):
        raise ValueError("Rebuild with -Pvalkey-benchmark")
    sp.run(["javac", "-proc:none", "-cp", cp, "-d", ".", run.LOAD / "ValkeyDiscovery.java"],
           cwd=work, check=True)
    return cp


def cache_stats(cache):
    fields = dict(line.split(":", 1) for line in cache.cli("INFO").splitlines() if ":" in line)
    stats = {key: int(fields[key]) for key in ("keyspace_hits", "keyspace_misses", "expired_keys",
                                               "evicted_keys", "used_memory", "used_memory_peak")}
    stats["cpu_seconds"] = float(fields["used_cpu_sys"]) + float(fields["used_cpu_user"])
    stats["version"] = fields["valkey_version"]
    return stats


def check_trial(report, enabled, users):
    http = report["http"]
    if http["min_users"] != users or http["users"] != users or http["errors"] or report["pool"]["timeouts"]:
        raise ValueError("Incomplete load, errors or timeouts")
    if report["before"] != report["after"]:
        raise ValueError("Browsing changed the database")
    cache = report["cache"]
    if enabled:
        # Each measured listing reads five keys, each detail reads one. Probes and ramp add more.
        minimum = 5 * http["listing"]["requests"] + http["detail"]["requests"]
        if (not cache or cache["keyspace_hits"] < minimum or cache["keyspace_misses"] < 5
                or cache["evicted_keys"] or (users == 50 and cache["expired_keys"] < 5)):
            raise ValueError("Could not verify cache use and expiry")
    elif cache is not None:
        raise ValueError("Unexpected cache on the control run")


def measure(work, cp, mode, index, enabled):
    server = valkey_local.server(run.docker) if enabled else contextlib.nullcontext()
    with run.fixture() as db, server as cache:
        api = run.Api(work, cp, db)
        if enabled:
            api.command.insert(1, "-Dreservex.benchmark.valkey=true")
        with api:
            before = run.counts(db, "before")
            event, show, _ = run.query(db, run.TARGET).split("|")
            start = cache_stats(cache) if enabled else None
            cpu = int(api.message("CPU"))
            code, result = run.browse(api, mode, event, show)
            cpu = (int(api.message("CPU")) - cpu) / 1e9
            pool = json.loads(api.message("REPORT"))
            rss = int(sp.check_output(["ps", "-p", str(api.api.pid), "-o", "rss="]))
            stats = cache_stats(cache) if enabled else None
            if enabled:
                stats["cpu_seconds"] = round(stats["cpu_seconds"] - start["cpu_seconds"], 6)
            report = dict(run=index, mode=mode, enabled=enabled, http=result, pool=pool, cache=stats,
                          api_cpu_seconds=cpu, api_end_rss_kib=rss, before=before)
            try:
                report["after"] = run.counts(db, "before")
            finally:
                print(json.dumps(report), flush=True)
            if code:
                raise SystemExit("k6 thresholds failed")
            check_trial(report, enabled, 3 if mode == "smoke" else 50)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["smoke", "baseline", "recovery"])
    mode = parser.parse_args().mode
    if Path.cwd().resolve() != run.ROOT or not run.SOCKET.is_socket() or not run.JAR.is_file():
        sys.exit("Run from the ReserveX root with the local DB up and benchmark API packaged.")
    with socket.socket() as port:
        port.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        port.bind(("127.0.0.1", 8081))
    with tempfile.TemporaryDirectory(prefix="reservex-m7c-") as folder:
        work = Path(folder)
        run.ENV["DOCKER_CONFIG"] = folder
        (work / "k6.json").write_text("{}")
        print("JAR SHA-256", hashlib.sha256(run.JAR.read_bytes()).hexdigest(), file=sys.stderr)
        cp = compile_experiment(work)
        if mode == "recovery":
            from recovery import exercise
            exercise(work, cp)
            return
        for index in range(1, 4 if mode == "baseline" else 2):
            # Reverse the order in the middle pair to reduce sensitivity to machine warm-up.
            for enabled in ((True, False) if index == 2 else (False, True)):
                if shutil.disk_usage(work).free < 1024 ** 3:
                    sys.exit("Less than 1 GiB of disk space available. Stopping.")
                print(f"Starting {mode} {index}, Valkey={enabled}", file=sys.stderr, flush=True)
                measure(work, cp, mode, index, enabled)


if __name__ == "__main__":
    main()
