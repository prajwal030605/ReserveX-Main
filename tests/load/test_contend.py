"""Exercise failure classification and fixture checks without sending traffic."""
import unittest
from unittest.mock import Mock, patch

from contend import classify, check_inventory, race, summarize


class TestContention(unittest.TestCase):
    def test_only_an_explicit_conflict_on_the_requested_seat_is_expected(self):
        conflict = {"code": "SEAT_CONFLICT", "conflictingSeatIds": ["seat"]}
        self.assertEqual(classify(409, conflict, "show", "seat"), "conflicts")
        self.assertEqual(classify(409, conflict, "show", "other"), "unexpected")
        self.assertEqual(classify(409, {"code": "KEY_REUSED"}, "show", "seat"), "unexpected")
        self.assertEqual(classify(503, {"code": "RESERVATION_BUSY"}, "show", "seat"), "busy")
        self.assertEqual(classify(503, {}, "show", "seat"), "unexpected")
        self.assertEqual(classify(201, {}, "show", "seat"), "unexpected")

    def test_fixture_must_match_before_creating_any_customer(self):
        plan = {"showId": "show", "title": "Midnight Frequencies", "seats": [
            {"label": "A5", "state": "AVAILABLE", "id": "seat", "pricePaise": 499900}]}
        check_inventory(plan, "show", "seat")
        with self.assertRaises(ValueError):
            check_inventory(plan, "show", "other")
        plan["seats"][0]["state"] = "HELD"
        with self.assertRaises(ValueError):
            check_inventory(plan, "show", "seat")

    def test_latency_distribution_includes_errors_and_separates_busy(self):
        attempts = [(0, i / 1000, 409, "conflicts") for i in range(1, 97)]
        attempts += [(0, .097, 201, "won"), (0, .098, 503, "busy"),
                     (0, .099, 500, "unexpected"), (0, .1, 0, "unexpected")]
        report = summarize(attempts)
        self.assertEqual(report["p95_ms"], 95.05)
        self.assertEqual(report["requests_per_second"], 1000)
        self.assertEqual(report["conflict_rate"], .96)
        self.assertEqual(report["busy"], 1)
        self.assertEqual(report["unexpected_rate"], .02)
        self.assertEqual(report["http_5xx"], 2)
        self.assertEqual(report["transport_errors"], 1)

    @patch("contend.BUYERS", 3)
    def test_one_attempt_per_session_even_when_a_reply_is_lost(self):
        winner, loser, timeout = Mock(), Mock(), Mock()
        winner.request.return_value = 201, {
            "status": "HELD", "showId": "show", "showSeatIds": ["seat"], "totalPaise": 499900}
        loser.request.return_value = 409, {"code": "SEAT_CONFLICT", "conflictingSeatIds": ["seat"]}
        timeout.request.side_effect = TimeoutError()
        sessions = [winner, loser, timeout]
        results = race(sessions, "show", "seat")
        self.assertEqual([row[3] for row in results], ["won", "conflicts", "unexpected"])
        for buyer in sessions:
            buyer.request.assert_called_once_with("/reservations", {"showId": "show", "showSeatIds": ["seat"]})


if __name__ == "__main__":
    unittest.main()
