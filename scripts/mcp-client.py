#!/usr/bin/env python3
"""Bounded file transport and same-app update client; no ADB dependency."""
import argparse
import base64
import hashlib
import ipaddress
import json
import math
import os
import shutil
from pathlib import Path, PurePosixPath
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


class ToolError(RuntimeError):
    pass


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise ToolError("MCP redirects are refused; verify the configured endpoint")


class Client:
    def __init__(self, endpoint=None, token=None, timeout=300, allow_plaintext=False, request_timeout=120,
                 *, remote=None):
        if not math.isfinite(timeout) or timeout <= 0:
            raise ToolError("Reconnect timeout must be finite and positive")
        if not math.isfinite(request_timeout) or request_timeout <= 0:
            raise ToolError("Request timeout must be finite and positive")
        self.timeout = timeout
        self.request_timeout = request_timeout
        self.sequence = 0
        if remote is not None:
            if endpoint is not None or token is not None or allow_plaintext:
                raise ToolError("Remote MCP has its own identity and requires TLS")
            self.post = remote.post
            return
        url = urllib.parse.urlsplit(endpoint)
        if url.scheme not in ("http", "https") or not url.hostname or url.username or url.password:
            raise ToolError("Expected an HTTP(S) endpoint without embedded credentials")
        try:
            local = ipaddress.ip_address(url.hostname).is_loopback
        except ValueError:
            local = False
        if url.scheme == "http" and not local and not allow_plaintext:
            raise ToolError("Unencrypted network transport requires --allow-plaintext-network (use a trusted test LAN or protected VPN)")
        if not token or "\n" in token or "\r" in token:
            raise ToolError("A valid MCP bearer token is required")
        self.endpoint = endpoint
        self.token = token
        self.opener = urllib.request.build_opener(NoRedirect())
        self.post = self._direct

    def _direct(self, body, timeout):
        request = urllib.request.Request(self.endpoint, data=body, headers={
            "Content-Type": "application/json", "Accept": "application/json, text/event-stream",
            "Authorization": "Bearer " + self.token})
        with self.opener.open(request, timeout=timeout) as response:
            return response.read(2 * 1024 * 1024 + 1)

    def call(self, name, arguments=None, retry=False, deadline=None, *, request_timeout=None):
        return self.call_result(name, arguments, retry, deadline,
                                request_timeout=request_timeout)["structuredContent"]["data"]

    def call_result(self, name, arguments=None, retry=False, deadline=None, *, request_timeout=None):
        """Validated MCP result including image/resource content, without replay by default."""
        request_timeout = self.request_timeout if request_timeout is None else request_timeout
        if not math.isfinite(request_timeout) or request_timeout <= 0:
            raise ToolError("Request timeout must be finite and positive")
        deadline = deadline or time.monotonic() + self.timeout
        backoff = 0.25
        while True:
            self.sequence += 1
            body = json.dumps({"jsonrpc": "2.0", "id": self.sequence, "method": "tools/call",
                               "params": {"name": name, "arguments": arguments or {}}}).encode()
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError("MCP reconnect deadline expired; operation outcome may still be pending")
            try:
                payload = self.post(body, min(request_timeout, remaining))
                if len(payload) > 2 * 1024 * 1024:
                    raise ToolError("MCP response exceeds client limit")
                rpc = json.loads(payload)
                if "error" in rpc:
                    raise ToolError(str(rpc["error"].get("message", "JSON-RPC error")))
                result = rpc["result"]["structuredContent"]
                if not result.get("success"):
                    error = result.get("error") or {}
                    raise ToolError(json.dumps({"message": result.get("message"), "error": error}, ensure_ascii=False))
                return rpc["result"]
            except urllib.error.HTTPError as error:
                if not retry or error.code < 500:
                    raise ToolError("MCP HTTP error " + str(error.code)) from error
            except (urllib.error.URLError, TimeoutError, ConnectionError):
                if not retry:
                    raise
            # Protocol reconnect backoff, never a guessed Android operation-completion delay.
            time.sleep(min(backoff, max(0, deadline - time.monotonic())))
            backoff = min(2, backoff * 2)


def digest(path):
    with Path(path).open("rb") as stream:
        value = hashlib.sha256()
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            value.update(block)
    return value.hexdigest()


def transfer_fields(transfer_id, console_session_id):
    fields = {"transferId": transfer_id}
    if console_session_id is not None:
        fields["consoleSessionId"] = console_session_id
    return fields


def stage_upload(client, source, target, transfer_id, overwrite, sha256=None, console_session_id=None):
    source = Path(source)
    print("Upload transferId=" + transfer_id, file=sys.stderr)
    size = source.stat().st_size
    fields = transfer_fields(transfer_id, console_session_id)
    result = client.call("files.upload_begin", {**fields, "path": target,
                         "size": size, "sha256": sha256 if sha256 is not None else digest(source),
                         "overwrite": overwrite}, retry=True)
    if result["state"] == "completed":
        return result
    if result["state"] != "active":
        raise ToolError("Transfer is not active: " + result["state"])
    offset = result["offset"]
    if type(offset) is not int or not 0 <= offset <= size:
        raise ToolError("Invalid upload resume offset")
    with source.open("rb") as stream:
        stream.seek(offset)
        while offset < size:
            limit = result["chunkBytes"]
            if type(limit) is not int or limit <= 0:
                raise ToolError("Invalid upload chunk limit")
            data = stream.read(min(limit, 128 * 1024, size - offset))
            if not data:
                raise ToolError("Local source shortened during upload")
            result = client.call("files.upload_chunk", {**fields, "offset": offset,
                                 "data": base64.b64encode(data).decode()}, retry=True)
            end = offset + len(data)
            offset = result["offset"]
            if type(offset) is not int or not end <= offset <= size:
                raise ToolError("Invalid upload acknowledgement")
            if offset != end:
                stream.seek(offset)
    return result


def upload(client, source, target, transfer_id=None, overwrite=False, console_session_id=None):
    transfer_id = transfer_id or uuid.uuid4().hex
    result = stage_upload(client, source, target, transfer_id, overwrite, console_session_id=console_session_id)
    if result["state"] == "completed":
        return result
    return client.call("files.upload_commit", transfer_fields(transfer_id, console_session_id), retry=True)


def download(client, source, target, transfer_id=None, overwrite=False, console_session_id=None):
    target = Path(target)
    transfer_id = transfer_id or uuid.uuid4().hex
    print("Download transferId=" + transfer_id, file=sys.stderr)
    if target.exists() and not overwrite:
        raise ToolError("Destination exists; pass --overwrite to replace it")
    part = target.with_name(target.name + "." + transfer_id + ".part")
    fields = transfer_fields(transfer_id, console_session_id)
    result = client.call("files.download_begin", {**fields, "path": source}, retry=True)
    if result["state"] != "active":
        raise ToolError("Download is already finished; use a new transferId")
    offset = part.stat().st_size if part.exists() else 0
    if offset > result["size"]:
        raise ToolError("Local partial file is longer than source")
    with part.open("ab") as stream:
        while offset < result["size"]:
            chunk = client.call("files.download_chunk", {**fields, "offset": offset}, retry=True)
            data = base64.b64decode(chunk["data"], validate=True)
            if not data or chunk["nextOffset"] != offset + len(data) or chunk["nextOffset"] > result["size"]:
                raise ToolError("Invalid download range response")
            stream.write(data)
            stream.flush()
            offset += len(data)
        os.fsync(stream.fileno())
    if digest(part) != result["sha256"]:
        raise ToolError("Download SHA-256 mismatch; partial file retained for inspection")
    if overwrite:
        os.replace(part, target)
    else:
        # Exclusive creation also works on Android Python builds without hard-link support.
        with target.open("xb") as output:
            identity = os.fstat(output.fileno())
            try:
                with part.open("rb") as source_file:
                    shutil.copyfileobj(source_file, output, 1024 * 1024)
                output.flush()
                os.fsync(output.fileno())
            except OSError:
                current = target.stat()
                if (current.st_dev, current.st_ino) == (identity.st_dev, identity.st_ino):
                    target.unlink()
                raise
        part.unlink()
    client.call("files.download_finish", fields, retry=True)
    return {"path": str(target), "size": result["size"], "sha256": result["sha256"]}


def runtime_temporary_directory(client):
    session = client.call("console.open")["sessionId"]
    try:
        result = client.call("console.execute", {"sessionId": session, "command": "printf '%s' \"$TMPDIR\""})
        value = result["output"]
        path = PurePosixPath(value)
        if result["exitCode"] or not path.is_absolute() or value == "/" or any(c in value for c in "\r\n\0"):
            raise ToolError("The selected executor did not provide a private temporary directory")
        return path
    finally:
        client.call("console.close", {"sessionId": session})


def update(client, apk, update_id=None):
    update_id = update_id or uuid.uuid4().hex
    print("Update updateId=" + update_id, file=sys.stderr)
    before = client.call("get_state", retry=True)
    previous = client.call("app.update_status", {"updateId": update_id}, retry=True)
    sha = digest(apk)
    if previous["state"] == "unknown":
        for workspace in sorted(before["workspaces"], key=lambda item: item["displayId"]):
            client.call("close_desktop", {"displayId": workspace["displayId"]})
            closed = client.call("wait_for_state", {"condition": "desktop_inactive",
                                 "displayId": workspace["displayId"], "timeoutMillis": 30000})
            if not closed.get("matched"):
                raise ToolError("Desktop cleanup has not completed; update was not started")
        closed = client.call("wait_for_state", {"condition": "desktop_inactive", "timeoutMillis": 30000})
        if not closed.get("matched"):
            raise ToolError("Desktop cleanup has not completed; update was not started")
        path = runtime_temporary_directory(client) / ("update-" + update_id + ".apk")
        staged = stage_upload(client, apk, str(path), update_id, False, sha)
        if staged["state"] != "active":
            raise ToolError("Update requires an unpublished upload; its existing destination was not changed")
        try:
            # Reinstallation may kill the HTTP request. Do not repeat this mutation on uncertainty.
            client.call("app.update", {"updateId": update_id, "uploadId": update_id, "sha256": sha})
        except (urllib.error.URLError, TimeoutError, ConnectionError):
            pass
    elif previous.get("sha256") != sha:
        raise ToolError("updateId belongs to a different APK")
    deadline = time.monotonic() + client.timeout
    while time.monotonic() < deadline:
        result = client.call("app.update_status", {"updateId": update_id}, retry=True, deadline=deadline)
        if result["state"] in ("failed", "user_action_required"):
            raise ToolError(json.dumps(result, ensure_ascii=False))
        if result["state"] == "completion_unknown":
            raise ToolError("Installer outcome is unknown; do not repeat installation automatically: "
                            + json.dumps(result, ensure_ascii=False))
        if result["state"] == "installed":
            if result.get("runtimeStartError"):
                raise ToolError("APK installed, but automation restart failed: "
                                + json.dumps(result, ensure_ascii=False))
            if result.get("powerRestore") == "failed":
                raise ToolError("APK installed, but phone power restoration failed: "
                                + json.dumps(result, ensure_ascii=False))
            state = client.call("get_state", retry=True, deadline=deadline)
            if (state["app"]["versionCode"] == result["versionCode"]
                    and result.get("powerRestore") != "pending"):
                return {"update": result, "app": state["app"],
                        "processChanged": before["app"]["instanceId"] != state["app"]["instanceId"]}
        time.sleep(min(0.5, max(0, deadline - time.monotonic())))
    raise TimeoutError("Update or power restoration is pending; query app.update_status with updateId=" + update_id)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    address = parser.add_mutually_exclusive_group()
    address.add_argument("--endpoint", default="http://127.0.0.1:8765/mcp")
    address.add_argument("--remote", type=Path, help="Paired remote MCP profile")
    parser.add_argument("--token-file", type=Path, help="Defaults to MAGICDESK_TOKEN environment variable")
    parser.add_argument("--timeout", type=float, default=300)
    parser.add_argument("--allow-plaintext-network", action="store_true")
    commands = parser.add_subparsers(dest="command", required=True)
    call = commands.add_parser("call")
    call.add_argument("tool")
    call.add_argument("arguments", nargs="?", default="{}")
    for name in ("upload", "download"):
        command = commands.add_parser(name)
        command.add_argument("source")
        command.add_argument("target")
        command.add_argument("--transfer-id")
        command.add_argument("--console-session-id", help="Use the captured app or shell host console identity")
        command.add_argument("--overwrite", action="store_true")
    command = commands.add_parser("update")
    command.add_argument("apk", type=Path)
    command.add_argument("--update-id")
    args = parser.parse_args()
    remote = None
    if args.remote:
        if args.token_file or args.allow_plaintext_network:
            parser.error("--remote supplies its own identity and requires TLS")
        from mcp_remote import Remote
        remote = Remote(args.remote)
        client = Client(timeout=args.timeout, remote=remote)
    else:
        token = args.token_file.read_text().strip() if args.token_file else os.environ.get("MAGICDESK_TOKEN", "")
        client = Client(args.endpoint, token, args.timeout, args.allow_plaintext_network)
    try:
        if args.command == "call":
            result = client.call(args.tool, json.loads(args.arguments))
        elif args.command == "update":
            result = update(client, args.apk, args.update_id)
        else:
            result = globals()[args.command](client, args.source, args.target, args.transfer_id, args.overwrite,
                                             args.console_session_id)
    finally:
        if remote is not None:
            remote.close()
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    try:
        main()
    except (ToolError, OSError, ValueError, KeyError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
