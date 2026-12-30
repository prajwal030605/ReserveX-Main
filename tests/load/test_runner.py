"""Offline checks for failure cases which must not touch the preview."""
import io
import json
import subprocess
import unittest
from contextlib import redirect_stdout
from unittest.mock import Mock, patch

import run


class TestRunner(unittest.TestCase):
    @patch("run.docker")
    @patch("run.query")
    def test_creation_failure_never_triggers_cleanup(self, query, docker):
        docker.side_effect = subprocess.CalledProcessError(1, "createdb")
        with self.assertRaises(subprocess.CalledProcessError), run.fixture():
            self.fail("Cannot reuse an existing database")
        query.assert_not_called()
        self.assertEqual(docker.call_count, 1)

    @patch("run.docker")
    @patch("run.query", side_effect=["123", "", "124"])
    def test_refuses_to_drop_a_replacement_database(self, query, docker):
        with self.assertRaisesRegex(RuntimeError, "identity changed"), run.fixture() as name:
            self.assertRegex(name, r"^reservex_m7a_[0-9a-f]{8}$")
        self.assertEqual(docker.call_count, 1)

    @patch("run.sp.run")
    def test_interrupted_load_never_reports_full_duration_throughput(self, invoke):
        api = Mock(work=run.LOAD)
        invoke.return_value = subprocess.CompletedProcess([], 1, '{"incomplete":true}')
        with self.assertRaisesRegex(RuntimeError, "Incomplete k6"):
            run.browse(api, "baseline", "event", "show")

    @patch("run.fixture")
    @patch("run.Api")
    @patch("run.counts", side_effect=[{}, RuntimeError("wrong seat")])
    @patch("run.query", return_value="event|show|seat")
    @patch("run.contend", return_value=(1, {"busy": 1}))
    def test_report_survives_failed_database_check(self, contend, query, counts, api, fixture):
        api.return_value.__enter__.return_value.message.return_value = '{"timeouts":0}'
        output = io.StringIO()
        with redirect_stdout(output), self.assertRaisesRegex(RuntimeError, "wrong seat"):
            run.measure(None, None, "race", 1)
        report = json.loads(output.getvalue())
        self.assertEqual(report["http"]["busy"], 1)
        self.assertNotIn("after", report)


if __name__ == "__main__":
    unittest.main()
