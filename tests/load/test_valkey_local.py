"""No real containers, SSH processes or sockets in these tests."""
import unittest
from unittest.mock import Mock, call, patch

import valkey_local as local


@patch("valkey_local.socket.socket")
@patch("valkey_local.sp.Popen")
@patch("valkey_local._forwarded_id", return_value="f" * 40)
class TestValkeyLocal(unittest.TestCase):
    def setUp(self):
        self.container = "a" * 64
        self.docker = Mock(side_effect=self.command)

    def command(self, action, *args):
        if action == "create":
            self.label = args[args.index("--label") + 1].split("=")[1]
            return self.container
        if action == "inspect":
            return self.label
        if action == "exec":
            return "run_id:" + "f" * 40
        return self.container

    def test_restart_uses_only_its_own_container(self, forwarded, ssh, sock):
        ssh.return_value.poll.return_value = None
        with local.server(self.docker) as cache:
            cache.stop()
            cache.start()
            cache.cli("DBSIZE")
        create = self.docker.call_args_list[0].args
        for option in ("--pull=never", "127.0.0.1:16379:6379", local.IMAGE, "64m", "16mb"):
            self.assertIn(option, create)
        self.assertIn("127.0.0.1:16379:127.0.0.1:16379", ssh.call_args.args[0])
        self.assertEqual(ssh.return_value.terminate.call_count, 2)
        self.assertEqual(forwarded.call_count, 2)
        self.assertIn(call("exec", self.container, "valkey-cli", "--raw", "DBSIZE"),
                      self.docker.call_args_list)
        self.assertEqual(self.docker.call_args_list[-1], call("rm", "-fv", self.container))

    def test_occupied_port_prevents_start(self, forwarded, ssh, sock):
        sock.return_value.__enter__.return_value.bind.side_effect = OSError("busy")
        with self.assertRaisesRegex(OSError, "busy"), local.server(self.docker):
            self.fail("Port already in use")
        self.docker.assert_not_called()
        ssh.assert_not_called()

    def test_failed_create_never_removes_an_existing_container(self, forwarded, ssh, sock):
        self.docker.side_effect = RuntimeError("unavailable")
        with self.assertRaisesRegex(RuntimeError, "unavailable"), local.server(self.docker):
            self.fail("No container was created")
        self.assertEqual(self.docker.call_count, 1)
        ssh.assert_not_called()

    def test_wrong_endpoint_is_rejected_and_cleaned_up(self, forwarded, ssh, sock):
        ssh.return_value.poll.return_value = None
        forwarded.return_value = "0" * 40
        with self.assertRaisesRegex(RuntimeError, "identity"), local.server(self.docker):
            self.fail("Wrong endpoint")
        ssh.return_value.terminate.assert_called_once()
        self.assertEqual(self.docker.call_args_list[-1], call("rm", "-fv", self.container))

    def test_unexpected_label_blocks_removal(self, forwarded, ssh, sock):
        ssh.return_value.poll.return_value = None
        with self.assertRaisesRegex(RuntimeError, "identity"):
            with local.server(self.docker):
                self.label = "different"
        self.assertFalse(any(c.args[0] == "rm" for c in self.docker.call_args_list))
