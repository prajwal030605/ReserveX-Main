"""Exercise public metadata caching, publication and an actual loss of Valkey."""
import json
import time
from uuid import uuid4

from contend import Session, check_inventory
import run
import valkey_local

LIST = "/events?city=Delhi"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def login(name, password):
    actor = Session()
    actor.csrf()
    actor.setup("/auth/login", {"email": name + "@demo.reservex.test", "password": password})
    actor.csrf()
    return actor


def catalog(guest, event):
    # Compare every field apart from the continuously advancing PostgreSQL timestamp.
    listing = guest.setup(LIST)
    detail = guest.setup("/events/" + event)
    for show in [card["nextShow"] for card in listing["items"]] + detail["shows"]:
        require(bool(show.pop("serverNow")), "Missing database clock")
    return listing, detail


def check_public_keys(cache, listing):
    keys = cache.cli("KEYS", "*").splitlines()
    expected = {card["id"] for card in listing["items"]}
    require(len(keys) == len(expected) == 5, "Unexpected number of public keys")
    for key in keys:
        value = json.loads(cache.cli("GET", key))
        require(set(value) == {"key", "title", "slug", "category", "description"}
                and set(value["key"]) == {"id", "version"}, "Unexpected cached fields")
        event = value["key"]["id"]
        version = value["key"]["version"]
        require(event in expected and key == f"reservex:public:event:{event}:{version}", "Wrong version or event")
        require(0 < int(cache.cli("TTL", key)) <= 60, "Unbounded cache entry")
        expected.remove(event)
    return keys


def publish_and_close(db, guest, password):
    owner = login("organizer.one", password)
    admin = login("admin", password)
    event = run.query(db, "SELECT id FROM reservex.events WHERE status='REJECTED'")
    path = "/events/" + event
    guest.setup(path, expected=404)
    draft = owner.setup("/organizer" + path)
    change = {key: draft[key] for key in ("slug", "description", "category", "version")}
    change["title"] = "Newly published rehearsal"
    edited = owner.setup("/organizer" + path, change, method="PATCH")
    review = owner.setup("/organizer" + path + "/submit", {"version": edited["version"]})
    guest.setup(path, expected=404)
    admin.setup("/admin" + path + "/review", {"decision": "APPROVE", "reason": "Schedule checked",
                                             "version": review["version"]})
    listing, detail = catalog(guest, event)
    require(len(listing["items"]) == 6 and detail["title"] == change["title"], "Publication missing")
    show = detail["shows"][0]["id"]
    admin.headers["Idempotency-Key"] = str(uuid4())
    admin.setup("/admin/shows/" + show + "/cancel", {"confirm": True, "reason": "Venue closed"}, expected=202)
    guest.setup(path, expected=404)
    require(len(guest.setup(LIST)["items"]) == 5, "Cancelled performance still visible")


def exercise(work, cp):
    guest = Session()
    with run.fixture() as db:
        api = run.Api(work, cp, db)
        with api:
            run.counts(db, "before")
            event, show, a5 = run.query(db, run.TARGET).split("|")
            seats = "/shows/" + show + "/seats"
            check_inventory(guest.setup(seats), show, a5)
            control = catalog(guest, event)

        with valkey_local.server(run.docker) as cache:
            api.command.insert(1, "-Dreservex.benchmark.valkey=true")
            with api:
                require(catalog(guest, event) == control == catalog(guest, event), "Cold or warm response changed")
                keys = check_public_keys(cache, control[0])
                cache.cli("SET", keys[0], "malformed", "EX", "60")
                require(catalog(guest, event) == control, "Malformed value escaped fallback")
                cache.cli("DEL", keys[0])
                require(catalog(guest, event) == control, "Missing key changed listing")
                publish_and_close(db, guest, api.demo_password)
                require(catalog(guest, event) == control, "Unrelated publication changed active shows")
                print("PASS cold, warm, public fields, TTL, malformed value, eviction, publication and cancellation")

                buyer = login("customer.one", api.demo_password)
                buyer.headers["Idempotency-Key"] = str(uuid4())
                body = {"showId": show, "showSeatIds": [a5]}
                order = buyer.setup("/reservations", body, expected=201)
                held = catalog(guest, event)
                require(held[0]["items"][0]["nextShow"]["remaining"] == held[1]["shows"][0]["remaining"] == 58,
                        "Warm listing hid a hold")
                cache.stop()
                require(catalog(guest, event) == held, "Cache outage changed public data")
                retry = buyer.setup("/reservations", body, expected=201)
                require(retry["orderId"] == order["orderId"] and retry["expiresAt"] == order["expiresAt"],
                        "Retry changed the hold or deadline")
                buyer.headers["Idempotency-Key"] = str(uuid4())
                payment = buyer.setup("/payments", {"orderId": order["orderId"]}, expected=202)
                for _ in range(50):
                    status = buyer.setup("/payments/" + payment["paymentId"])
                    if status.get("bookingRef"):
                        break
                    time.sleep(.2)
                require(status["status"] == "SUCCEEDED" and status.get("bookingRef"), "No booking confirmation")
                cache.start()
                require(cache.cli("DBSIZE") == "0", "Restart should lose all keys")
                require(catalog(guest, event) == held and cache.cli("DBSIZE") == "5", "Failed to refill cache")
                seat = next(s for s in guest.setup(seats)["seats"] if s["id"] == a5)
                require(seat["state"] == "BOOKED", "Sale disappeared on restart")

                result = run.query(db, """
                    SET search_path = reservex;
                    SELECT (SELECT count(*) FROM orders), (SELECT count(*) FROM orders WHERE status='CONFIRMED'),
                           (SELECT count(*) FROM order_seats WHERE released_at IS NULL),
                           (SELECT count(*) FROM payments),
                           (SELECT count(*) FROM payments WHERE status='SUCCEEDED' AND applied_at IS NOT NULL),
                           (SELECT count(*) FROM simulator_operations WHERE operation_type='CHARGE' AND outcome='SUCCEEDED'),
                           (SELECT count(*) FROM tickets WHERE status='VALID'), (SELECT count(*) FROM refunds)
                """)
                require(result == "1|1|1|1|1|1|1|0", "Unexpected order, charge, seat or ticket counts")
                print("PASS cache down during retry and payment, cold refill, one seat, one charge, one ticket")
