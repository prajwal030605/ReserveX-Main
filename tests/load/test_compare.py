"""Guard the comparison against a missing cache or a partial workload."""
import unittest

from compare import check_trial


class ComparisonTests(unittest.TestCase):
    def setUp(self):
        self.report = {
            "http": {"min_users": 50, "users": 50, "errors": 0, "listing": {"requests": 2000},
                     "detail": {"requests": 2000}},
            "pool": {"timeouts": 0}, "before": {"accounts": 5}, "after": {"accounts": 5},
            "cache": {"keyspace_hits": 12002, "keyspace_misses": 15, "evicted_keys": 0,
                      "expired_keys": 10, "used_memory_peak": 2000000},
        }

    def test_cache_off_requires_no_valkey(self):
        self.report["cache"] = None
        check_trial(self.report, False, 50)

    def test_partial_plateau_rejected(self):
        self.report["http"]["min_users"] = 49
        with self.assertRaises(ValueError):
            check_trial(self.report, True, 50)

    def test_fallback_cannot_pass_as_measured_cache(self):
        for hits in (0, 1, 900):
            self.report["cache"]["keyspace_hits"] = hits
            with self.assertRaises(ValueError):
                check_trial(self.report, True, 50)

    def test_real_hits_and_ttl_required(self):
        check_trial(self.report, True, 50)
        self.report["cache"]["expired_keys"] = 0
        with self.assertRaises(ValueError):
            check_trial(self.report, True, 50)

    def test_inventory_must_be_identical(self):
        self.report["after"]["accounts"] = 6
        with self.assertRaises(ValueError):
            check_trial(self.report, True, 50)
