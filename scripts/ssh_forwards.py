"""Manage a dedicated OpenSSH registry of loopback reverse forwards over SFTP."""
import argparse
import base64
from pathlib import Path
import re
import subprocess
import sys
import tempfile


def ssh_alias(value):
    if not re.fullmatch(r"[a-zA-Z0-9_][a-zA-Z0-9_.@-]*", value):
        raise ValueError("Expected an SSH alias")
    return value


def ed25519(line):
    if len(line.strip().splitlines()) != 1:
        raise ValueError("Expected one SSH public key")
    fields = line.strip().split()
    if len(fields) >= 2 and fields[0] == "ssh-ed25519":
        blob = base64.b64decode(fields[1], validate=True)
        if len(blob) == 51 and blob.startswith(b"\0\0\0\x0bssh-ed25519\0\0\0\x20"):
            return fields[1]
    raise ValueError("Expected an Ed25519 SSH public key")


def entry(name, key, port):
    if not re.fullmatch(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}", name):
        raise ValueError("Use a short device name with letters, digits, dot, underscore or dash")
    if ed25519("ssh-ed25519 " + key) != key:
        raise ValueError("Invalid registry key")
    return (f'restrict,port-forwarding,command="/bin/false",permitlisten="127.0.0.1:{port}" '
            f'ssh-ed25519 {key} {name}\n')


class Registry:
    """The port pool and assignments live together in one sshd-readable file."""

    def __init__(self, text):
        header, _, body = text.partition("\n")
        pool = re.fullmatch(r"# MagicDesk SSH v1 ports((?: [1-9][0-9]{3,4})+)", header)
        if not pool:
            raise ValueError("Not a MagicDesk SSH registry")
        self.ports = [int(p) for p in pool[1].split()]
        if (len(set(self.ports)) != len(self.ports)
                or not all(1024 <= p <= 65535 for p in self.ports)):
            raise ValueError("Invalid registry port pool")
        self.header = header + "\n"
        self.devices = {}
        for line in body.splitlines(keepends=True):
            options, _, key, name = line.split()
            port = int(options.rsplit(":", 1)[-1].removesuffix('"'))
            if entry(name, key, port) != line or name in self.devices:
                raise ValueError("Unexpected or duplicate entry in SSH registry")
            self.register(name, key, port)
        if not text.endswith("\n"):
            raise ValueError("Incomplete SSH registry")

    def serialize(self):
        return self.header + "".join(entry(name, key, port)
                                     for name, (key, port) in self.devices.items())

    def register(self, name, key, port=None):
        if name in self.devices:
            current, assigned = self.devices[name]
            if current != key or port not in (None, assigned):
                raise ValueError("Device name already registered with a different key or port")
            return assigned
        if any(other == key for other, _ in self.devices.values()):
            raise ValueError("Device key already registered under another name")
        used = {p for _, p in self.devices.values()}
        if port is None:
            port = next((p for p in self.ports if p not in used), None)
            if port is None:
                raise ValueError("No free ports in this registry")
        if port not in self.ports or port in used:
            raise ValueError("Requested port is outside the pool or already assigned")
        entry(name, key, port)
        self.devices[name] = (key, port)
        return port

    def revoke(self, name, key):
        if name not in self.devices or self.devices[name][0] != key:
            raise ValueError("No registration matches both this name and device key")
        del self.devices[name]


def _sftp(alias, directory, batch):
    # Never share a multiplexed connection with a device or controller identity.
    command = ["sftp", "-q", "-b", "-", "-oBatchMode=yes", "-oStrictHostKeyChecking=yes",
               "-oControlPath=none", "-oClearAllForwardings=yes", "--", ssh_alias(alias)]
    try:
        subprocess.run(command, cwd=directory, input=batch + "\n", text=True,
                       stdout=subprocess.DEVNULL, check=True, timeout=30)
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as exc:
        raise OSError("SFTP registry operation failed; check the registry and .forwards.lock") from exc


def registry(alias, change=None):
    """Serialize writers across controllers. Readers see the old or the new file."""
    with tempfile.TemporaryDirectory() as work:
        def run(batch):
            _sftp(alias, work, batch)

        path = Path(work) / "forwards"
        if change is not None:
            run("mkdir .forwards.lock")
        try:
            run("get forwards")
            original = path.read_bytes().decode("ascii")
            records = Registry(original)
            if change is None:
                return records
            result = change(records)
            updated = records.serialize()
            if updated != original:
                path.chmod(0o600)
                path.write_bytes(updated.encode("ascii"))
                try:
                    run("put -f forwards .forwards.lock/new\nchmod 600 .forwards.lock/new\n"
                        "rename .forwards.lock/new forwards")
                except OSError:
                    run("-rm .forwards.lock/new")
                    raise
            return result
        finally:
            if change is not None:
                run("rmdir .forwards.lock")


def reserve(alias, name, key, port=None):
    return registry(alias, lambda records: records.register(name, key, port))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("registry", help="SSH alias of the SFTP registrar")
    commands = parser.add_subparsers(dest="action", required=True)
    commands.add_parser("list", help="List assignments, not connection status")
    add = commands.add_parser("add", help="Reserve a reverse forward for a device")
    add.add_argument("--forward", type=int, help="Require this port instead of the first free one")
    remove = commands.add_parser("revoke", help="Remove a device key for future SSH connections")
    for action in (add, remove):
        action.add_argument("name")
        action.add_argument("--key", required=True, type=Path, help="Device Ed25519 public key file")
    args = parser.parse_args()
    if args.action == "list":
        for name, (_, port) in registry(args.registry).devices.items():
            print(f"{name}\t{port}")
        return
    key = ed25519(args.key.read_text())
    if args.action == "add":
        print(reserve(args.registry, args.name, key, args.forward))
    else:
        registry(args.registry, lambda records: records.revoke(args.name, key))


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError) as exc:
        sys.exit(str(exc))
