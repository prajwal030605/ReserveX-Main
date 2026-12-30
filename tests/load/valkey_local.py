"""Disposable Valkey for ReserveX load tests, isolated from the preview."""
import contextlib
import re
import secrets
import socket
import subprocess as sp
import time
from pathlib import Path

IMAGE = "valkey/valkey@sha256:082126f460d612af52b7266ca1b20e870a2f03487c680fabd1d6c053f6d2d6b1"
ADDRESS = ("127.0.0.1", 16379)
CONFIG = Path.home() / ".reservex/colima/_lima/colima-reservex/ssh.config"


def _process_id(info):
    for line in info.splitlines():
        if re.fullmatch(r"run_id:[0-9a-f]{40}", line):
            return line.split(":")[1]
    raise RuntimeError("Missing Valkey process identity")


def _forwarded_id():
    # Check the server on the forwarded port against the container itself.
    with socket.create_connection(ADDRESS, timeout=1) as client, client.makefile("rb") as reply:
        client.sendall(b"INFO server\r\n")
        size = reply.readline(64)
        if not size:
            raise ConnectionError("Waiting for Valkey")
        if not re.fullmatch(rb"\$\d+\r\n", size) or int(size[1:]) > 8192:
            raise RuntimeError("Unexpected response from forwarded Valkey port")
        return _process_id(reply.read(int(size[1:])).decode())


class _Cache:
    def __init__(self, docker, container):
        self.docker = docker
        self.container = container
        self.tunnel = None

    def cli(self, *args):
        return self.docker("exec", self.container, "valkey-cli", "--raw", *args)

    def start(self):
        if self.tunnel is not None:
            raise RuntimeError("Valkey is already running")
        self.docker("start", self.container)
        # Keep the existing VM port rules intact. Only this child owns the temporary forward.
        self.tunnel = sp.Popen([
            "ssh", "-N", "-T", "-F", CONFIG, "-o", "HostName=127.0.0.1", "-o", "BatchMode=yes",
            "-o", "ControlPath=none", "-o", "ControlMaster=no", "-o", "ExitOnForwardFailure=yes",
            "-L", "127.0.0.1:16379:127.0.0.1:16379", "lima-colima-reservex",
        ], stdin=sp.DEVNULL)
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline and self.tunnel.poll() is None:
            try:
                actual = _forwarded_id()
            except OSError:
                time.sleep(.1)
                continue
            if actual != _process_id(self.cli("INFO", "server")):
                raise RuntimeError("Valkey identity mismatch on forwarded port")
            return
        raise RuntimeError("Private Valkey forward did not start")

    def close_tunnel(self):
        if self.tunnel is not None:
            self.tunnel.terminate()
            try:
                self.tunnel.wait(timeout=5)
            except sp.TimeoutExpired:
                self.tunnel.kill()
                self.tunnel.wait(timeout=5)
            self.tunnel = None

    def stop(self):
        self.close_tunnel()
        self.docker("stop", self.container)


@contextlib.contextmanager
def server(docker):
    """Use run.docker so all commands target the dedicated ReserveX VM."""
    with socket.socket() as port:
        port.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        port.bind(ADDRESS)

    owner = secrets.token_hex(12)
    container = docker("create", "--pull=never", "--label", "reservex.m7c=" + owner,
                       "--publish", "127.0.0.1:16379:6379", "--memory", "64m",
                       IMAGE, "valkey-server", "--save", "", "--appendonly", "no",
                       "--maxmemory", "16mb", "--maxmemory-policy", "allkeys-lru")
    if not re.fullmatch("[0-9a-f]{64}", container):
        raise RuntimeError("Missing Docker container identity")
    cache = _Cache(docker, container)
    try:
        cache.start()
        yield cache
    finally:
        cache.close_tunnel()
        label = docker("inspect", "--format", '{{ index .Config.Labels "reservex.m7c" }}', container)
        if label != owner:
            raise RuntimeError("Container identity changed. Cleanup refused.")
        # The pinned full ID cannot be reused by a replacement with the same name.
        docker("rm", "-fv", container)
