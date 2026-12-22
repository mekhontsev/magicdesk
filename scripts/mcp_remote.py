#!/usr/bin/env python3
"""Pair MagicDesk over SSH, manage phone registrations or serve MCP over stdio."""
import argparse
import base64
import copy
import hashlib
import hmac
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import socket
import ssl
import subprocess
import sys
import time
import urllib.error

from ssh_forwards import ed25519, reserve, ssh_alias


def phone_identity(line):
    key = ed25519(line)
    pin = re.fullmatch(r"ssh-ed25519 \S+ magicdesk:([a-fA-F0-9]{64})", line.strip())
    if not pin:
        raise ValueError("Copy the full phone public key including the MagicDesk fingerprint")
    return key, pin[1].lower()


def register(profile, registrar, name, phone_key):
    client = Remote(profile)
    key, pin = phone_identity(phone_key)
    if client.fingerprint.hex() != pin:
        raise ValueError("The phone certificate does not match this profile")
    return reserve(registrar, name or profile.stem, key, client.forward)


def pair(profile, via, server, forward, host_key, phone_key, *, registrar=None, name=None):
    address = re.fullmatch(r"([a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63})@([a-zA-Z0-9][a-zA-Z0-9.-]{0,252})(?::([0-9]{1,5}))?", server)
    port = int(address[3] or 22) if address else 0
    if not 1 <= port <= 65535 or (forward is not None and not 1024 <= forward <= 65535):
        raise ValueError("Expected USER@HOST[:PORT] and a forward port in 1024-65535")
    ssh_alias(via)
    host = ed25519(host_key)
    key, pin = phone_identity(phone_key)
    if registrar is None and name is not None:
        raise ValueError("--name requires --registry")
    token = secrets.token_urlsafe(32)
    verifier = base64.urlsafe_b64encode(hashlib.sha256(token.encode()).digest()).decode().rstrip("=")
    # Claim the private destination before changing anything on the server.
    fd = os.open(profile, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        with os.fdopen(fd, "w") as stream:
            if registrar is not None:
                forward = reserve(registrar, name or profile.stem, key, forward)
            elif forward is None:
                forward = 18765
            json.dump(dict(via=via, forward=forward, token=token, fingerprint=pin), stream)
    except BaseException:
        profile.unlink(missing_ok=True)
        raise
    return f"mdssh1:{address[1]}:{address[2]}:{port}:{forward}:{host}:{verifier}"


class Remote:
    """Sequential requests over pinned TLS. Never repeat a submitted command on disconnect."""

    def __init__(self, path):
        with path.open() as stream:
            if os.fstat(stream.fileno()).st_mode & 0o077:
                raise ValueError("Protect the profile with chmod 600")
            data = json.load(stream)
        self.fingerprint = bytes.fromhex(data["fingerprint"])
        self.token = data["token"]
        self.via = data["via"]
        self.forward = int(data["forward"])
        self._reset()

    def _reset(self):
        self.process = None
        self.connection = None
        self.last = 0

    def peer(self):
        """A separate stream to the same pinned identity, without rereading a mutable profile."""
        peer = copy.copy(self)
        peer._reset()
        return peer

    def open_stream(self, timeout):
        # OpenSSH owns the controller identity and host verification. No local TCP listener.
        sock, proxy = socket.socketpair()
        try:
            with proxy:
                self.process = subprocess.Popen(
                    ["ssh", "-T", "-o", "BatchMode=yes", "-o", "StrictHostKeyChecking=yes",
                     "-o", "ControlPath=none", "-W", f"127.0.0.1:{self.forward}", "--", self.via],
                    stdin=proxy, stdout=proxy)
            sock.settimeout(min(timeout, 20))
            return sock
        except BaseException:
            sock.close()
            raise

    def connect(self, timeout):
        sock = self.open_stream(timeout)
        try:
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
            context.minimum_version = ssl.TLSVersion.TLSv1_3
            context.check_hostname = False
            context.verify_mode = ssl.CERT_NONE  # trust the exact out-of-band DER fingerprint below
            sock = context.wrap_socket(sock)
            if not hmac.compare_digest(hashlib.sha256(sock.getpeercert(binary_form=True)).digest(),
                                       self.fingerprint):
                raise ValueError("Wrong MagicDesk device certificate; no MCP request sent")
            conn = http.client.HTTPConnection("localhost", timeout=timeout)
            conn.sock = sock
            conn.auto_open = False
            self.connection = conn
        except BaseException:
            sock.close()
            self.close()
            raise

    def close(self):
        if self.connection is not None:
            self.connection.close()
            self.connection = None
        if self.process is not None:
            if self.process.poll() is None:
                self.process.terminate()
            try:
                self.process.wait(timeout=2)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait()
            self.process = None

    def post(self, payload, timeout):
        if time.monotonic() - self.last > 20:
            self.close()
        try:
            if self.connection is None:
                self.connect(timeout)
            conn = self.connection
            conn.sock.settimeout(timeout)
            conn.request("POST", "/mcp", payload, {
                "Authorization": "Bearer " + self.token,
                "Content-Type": "application/json", "Connection": "keep-alive"})
            with conn.getresponse() as result:
                if result.status not in (200, 202):
                    raise urllib.error.HTTPError("remote:/mcp", result.status, "MCP error", {}, None)
                if result.length is None or not 0 <= result.length <= 2 * 1024 * 1024:
                    raise http.client.HTTPException("Invalid MCP response length")
                body = result.read()
                if result.will_close:
                    self.close()
                self.last = time.monotonic()
                return body
        except (OSError, http.client.HTTPException) as error:
            self.close()
            if isinstance(error, urllib.error.HTTPError):
                raise
            raise urllib.error.URLError(error) from error


def stdio(profile):
    remote = Remote(profile)
    try:
        while line := sys.stdin.buffer.readline(1024 * 1024 + 1):
            if len(line) > 1024 * 1024:
                raise ValueError("MCP request exceeds 1 MiB")
            message = json.loads(line)
            try:
                response = remote.post(line.strip(), 300)
                if not response:
                    continue
                result = json.loads(response)
            except OSError as error:
                if "id" not in message:
                    continue
                result = dict(jsonrpc="2.0", id=message["id"], error=dict(code=-32000, message=str(error)))
            print(json.dumps(result, separators=(",", ":")), flush=True)
    finally:
        remote.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    create = commands.add_parser("pair", help="Create a profile and print an invitation")
    create.add_argument("profile", type=Path)
    create.add_argument("--via", required=True, help="Local SSH alias for the controller")
    create.add_argument("--server", required=True, metavar="USER@HOST[:PORT]", help="SSH destination for the phone")
    create.add_argument("--forward", type=int, help="Loopback port (default: first free with --registry, else 18765)")
    create.add_argument("--host-key", required=True, type=Path, help="Server Ed25519 public key file")
    add = commands.add_parser("register", help="Register an existing pairing without changing it")
    add.add_argument("profile", type=Path)
    for action in (create, add):
        action.add_argument("--registry", required=action is not create, help="SFTP registry SSH alias")
        action.add_argument("--phone-key", required=True, type=Path, help="Public key copied from MagicDesk")
        action.add_argument("--name", help="Registry name (default: profile filename without extension)")
    commands.add_parser("stdio").add_argument("profile", type=Path)
    args = parser.parse_args()
    if args.action == "pair":
        print(pair(args.profile, args.via, args.server, args.forward, args.host_key.read_text(),
                   args.phone_key.read_text(), registrar=args.registry, name=args.name))
    elif args.action == "register":
        print(register(args.profile, args.registry, args.name, args.phone_key.read_text()))
    else:
        stdio(args.profile)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError) as exc:
        sys.exit(str(exc))
