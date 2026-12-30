"""T02. Race one POST per signed-in buyer against a disposable local catalog."""
import argparse
import json
import secrets
import sys
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPException
from statistics import quantiles
from threading import Barrier
from time import perf_counter, sleep
from urllib.error import HTTPError
from urllib.request import HTTPCookieProcessor, HTTPRedirectHandler, ProxyHandler, Request, build_opener
from uuid import UUID, uuid4

ORIGIN = "http://127.0.0.1:8081"
BUYERS = 100


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


class Session:
    def __init__(self):
        self.client = build_opener(ProxyHandler({}), NoRedirect(), HTTPCookieProcessor())
        self.headers = {"Origin": ORIGIN, "Content-Type": "application/json"}

    def request(self, path, data=None, method=None):
        payload = json.dumps(data).encode() if data is not None else None
        request = Request(ORIGIN + "/api/v1" + path, payload, self.headers, method=method)
        try:
            reply = self.client.open(request, timeout=10)
        except HTTPError as error:
            reply = error  # A 409 body tells us whether this was a genuine seat conflict.
        with reply:
            try:
                body = json.loads(reply.read())
            except ValueError:
                body = {}  # Registration returns 201 with an empty body.
            return reply.status, body if isinstance(body, dict) else {}

    def setup(self, path, data=None, expected=200, method=None):
        status, body = self.request(path, data, method)
        if status != expected:
            raise ValueError(f"Setup returned HTTP {status}")
        return body

    def csrf(self):
        self.headers["X-CSRF-TOKEN"] = self.setup("/auth/csrf")["token"]


def check_inventory(plan, show, seat):
    if (plan.get("showId") != show or plan.get("title") != "Midnight Frequencies"
            or not any(s["label"] == "A5" and s["id"] == seat and s["state"] == "AVAILABLE"
                       and s["pricePaise"] == 499900 for s in plan.get("seats", []))):
        raise ValueError("Expected the disposable catalog's available A5")


def sign_in(number):
    buyer = Session()
    buyer.csrf()
    email = f"m7-buyer-{number:03}@example.test"
    credentials = {"email": email, "password": secrets.token_urlsafe(24)}
    buyer.setup("/auth/register", {**credentials, "displayName": f"Buyer {number}"}, expected=201)
    profile = buyer.setup("/auth/login", credentials)
    if profile["email"] != email or profile["roles"] != ["CUSTOMER"]:
        raise ValueError("Unexpected buyer profile")
    buyer.csrf()  # Login rotates the session and invalidates the previous token.
    buyer.headers["Idempotency-Key"] = str(uuid4())
    return buyer


def prepare():
    # The default limit allows 60 logins per IP per minute. Keep both batches below it.
    with ThreadPoolExecutor(max_workers=4) as pool:
        buyers = [sign_in(1)]
        next_window = perf_counter() + 61
        buyers.extend(pool.map(sign_in, range(2, 51)))
        sleep(max(0, next_window - perf_counter()))
        buyers.extend(pool.map(sign_in, range(51, BUYERS + 1)))
        return buyers


def classify(status, body, show, seat):
    if (status == 201 and body.get("status") == "HELD" and body.get("showId") == show
            and body.get("showSeatIds") == [seat] and body.get("totalPaise") == 499900):
        return "won"
    if (status == 409 and body.get("code") == "SEAT_CONFLICT"
            and body.get("conflictingSeatIds") == [seat]):
        return "conflicts"
    if status == 503 and body.get("code") == "RESERVATION_BUSY":
        return "busy"
    return "unexpected"


def race(buyers, show, seat):
    gate = Barrier(BUYERS, timeout=15)
    payload = {"showId": show, "showSeatIds": [seat]}

    def attempt(buyer):
        gate.wait()
        start = perf_counter()
        try:
            status, body = buyer.request("/reservations", payload)
        except (OSError, HTTPException):
            status, body = 0, {}
        return start, perf_counter(), status, classify(status, body, show, seat)

    with ThreadPoolExecutor(max_workers=BUYERS) as pool:
        return list(pool.map(attempt, buyers))


def summarize(attempts):
    starts, ends, statuses, results = zip(*attempts)
    counts = Counter(results)
    elapsed = max(ends) - min(starts)
    durations = [(end - start) * 1000 for start, end in zip(starts, ends)]
    cuts = quantiles(durations, n=100, method="inclusive")
    n = len(attempts)
    return {
        "buyers": n, "won": counts["won"], "conflicts": counts["conflicts"],
        "busy": counts["busy"], "unexpected": counts["unexpected"],
        "http_5xx": sum(500 <= code < 600 for code in statuses),
        "transport_errors": statuses.count(0),
        "conflict_rate": counts["conflicts"] / n, "unexpected_rate": counts["unexpected"] / n,
        "elapsed_ms": round(elapsed * 1000, 3), "requests_per_second": round(n / elapsed, 2),
        "dispatch_span_ms": round((max(starts) - min(starts)) * 1000, 3),
        "p50_ms": round(cuts[49], 3), "p95_ms": round(cuts[94], 3), "p99_ms": round(cuts[98], 3),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("show", type=UUID, help="First Midnight Frequencies show from the load database")
    parser.add_argument("seat", type=UUID, help="Its A5 show_seats.id from the same database")
    parser.add_argument("--sync", action="store_true", help="Wait for GO on stdin after setup")
    args = parser.parse_args()
    show, seat = str(args.show), str(args.seat)
    # Match both random database IDs against loopback before the first registration.
    plan = Session().setup(f"/shows/{show}/seats")
    check_inventory(plan, show, seat)
    buyers = prepare()
    if args.sync:
        print("READY", flush=True)
        if sys.stdin.readline().strip() != "GO":
            raise ValueError("Runner did not signal GO")
    result = summarize(race(buyers, show, seat))
    print(json.dumps(result))
    return 0 if result["won"] == 1 and result["conflicts"] == BUYERS - 1 else 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, KeyError, OSError, HTTPException, RuntimeError) as failure:
        # Never include server payloads, credentials, cookie values or IDs in diagnostic output.
        sys.exit(f"Contention run aborted ({type(failure).__name__}). Check the local fixture and API.")
