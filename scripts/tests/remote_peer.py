"""Controller half of McpRemoteTransportTest. SSH mode uses only a private loopback sshd."""
from contextlib import contextmanager
import base64
import json
import os
from pathlib import Path
import pwd
import shutil
import socket
import subprocess
import sys
import tempfile
import urllib.error
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from mcp_remote import Remote, pair


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def key(work, name):
    subprocess.run(["ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", work / name], check=True)
    return (work / (name + ".pub")).read_text().split(" ", 2)[1]


@contextmanager
def local_ssh(work, *, phone_only=False):
    host = key(work, "host")
    controller = key(work, "controller")
    registrar = key(work, "registrar")
    ports = set()
    while len(ports) < 3:
        ports.add(free_port())
    port, forward, other = ports
    directory = work / "registry"
    directory.mkdir(mode=0o700)
    (directory / "forwards").write_text(f"# MagicDesk SSH v1 ports {forward} {other}\n")
    (work / "authorized").write_text(
        f'restrict,command="internal-sftp -d {directory} -u 077" ssh-ed25519 {registrar}\n'
        f'restrict,port-forwarding,command="/bin/false" ssh-ed25519 {controller}\n')
    (work / "known").write_text(f"[127.0.0.1]:{port} ssh-ed25519 {host}\n")
    (work / "server.conf").write_text(f"""ListenAddress 127.0.0.1
Port {port}
HostKey "{work}/host"
PidFile "{work}/pid"
AuthorizedKeysFile "{work}/authorized" "{directory}/forwards"
Subsystem sftp internal-sftp
AuthenticationMethods publickey
PasswordAuthentication no
KbdInteractiveAuthentication no
MaxSessions 1
AllowTcpForwarding {"remote" if phone_only else "yes"}
AllowStreamLocalForwarding no
PermitTTY no
PermitUserRC no
PermitTunnel no
AllowAgentForwarding no
X11Forwarding no
PermitListen 127.0.0.1:{forward} 127.0.0.1:{other}
PermitOpen 127.0.0.1:{forward}
GatewayPorts no
""")
    (work / "client.conf").write_text(f"""Host test registrar handset
  HostName 127.0.0.1
  Port {port}
  IdentitiesOnly yes
  IdentityAgent none
  UserKnownHostsFile "{work}/known"
  GlobalKnownHostsFile /dev/null
Host test
  IdentityFile "{work}/controller"
Host registrar
  IdentityFile "{work}/registrar"
Host handset
  IdentityFile "{work}/handset"
""")
    sshd = subprocess.Popen([shutil.which("sshd"), "-D", "-e", "-f", work / "server.conf"],
                            stderr=subprocess.PIPE, text=True)
    try:
        log = sshd.stderr.readline()
        if "Server listening on" not in log:
            raise RuntimeError("sshd startup failed: " + log)
        popen = subprocess.Popen

        def isolated(command, **kwargs):
            if command[0] not in ("ssh", "sftp"):
                return popen(command, **kwargs)
            return popen([command[0], "-F", str(work / "client.conf"), *command[1:]], **kwargs)
        with patch("mcp_remote.subprocess.Popen", isolated):
            user = pwd.getpwuid(os.getuid()).pw_name
            yield f"{user}@127.0.0.1:{port}", forward, "ssh-ed25519 " + host
    finally:
        sshd.terminate()
        sshd.wait(timeout=5)
        if sshd.stderr:
            sys.stderr.write(sshd.stderr.read())
            sshd.stderr.close()


@contextmanager
def direct(port):
    def open_stream(self, timeout):
        return socket.create_connection(("127.0.0.1", port), timeout)
    with patch.object(Remote, "open_stream", open_stream):
        yield "tester@localhost", 18765, sample


def controller(profile):
    ping = json.dumps(dict(jsonrpc="2.0", method="ping", id=7)).encode()
    assert input() == "ready"
    wrong = Remote(profile)
    wrong.fingerprint = bytes(32)
    try:
        wrong.post(ping, 5)
    except ValueError as exc:
        assert "certificate" in str(exc)
    else:
        raise AssertionError("Wrong pin accepted")
    print("pin rejected", flush=True)
    remote = Remote(profile)
    try:
        for _ in range(2):
            assert json.loads(remote.post(ping, 5))["id"] == 7
        print("ping twice", flush=True)
        assert input() == "revoked"
        try:
            remote.post(ping, 5)
        except urllib.error.HTTPError as error:
            assert error.code == 401
        else:
            raise AssertionError("Revoked channel accepted")
        print("denied", flush=True)
    finally:
        remote.close()


if __name__ == "__main__":
    sample = "ssh-ed25519 " + base64.b64encode(b"\0\0\0\x0bssh-ed25519\0\0\0\x20" + bytes(32)).decode()
    # OpenSSH StrictModes checks every ancestor of authorized_keys up to HOME.
    with tempfile.TemporaryDirectory(dir=Path.home() if sys.argv[2] else None) as tmp:
        work = Path(tmp)
        port = int(input())
        phone = sys.argv[2] or sample
        mode = local_ssh(work) if sys.argv[2] else direct(port)
        with mode as (server, forward, host):
            profile = work / "profile"
            print(pair(profile, "test", server, forward, host, phone + " magicdesk:" + sys.argv[1],
                       registrar="registrar" if sys.argv[2] else None), flush=True)
            if sys.argv[2]:
                print(os.getppid(), flush=True)
            controller(profile)
