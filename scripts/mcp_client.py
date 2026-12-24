"""MagicDesk controller for local and paired MCP devices; no ADB dependency."""
import base64
import hashlib
import http.client
import ipaddress
import json
import math
import os
import shutil
from pathlib import Path, PurePosixPath
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


class ToolError(RuntimeError):
    pass


class HttpFailure(ToolError):
    """The endpoint rejected the HTTP request, not the tool invocation."""


class ConnectionLost(urllib.error.URLError):
    """No complete MCP reply. An operation may already be running."""


class TransportTimeout(TimeoutError):
    """The MCP exchange timed out, independently of the guest deadline."""


TRANSPORT_ERRORS = (HttpFailure, ConnectionLost, TransportTimeout)
DISCONNECTED = (urllib.error.URLError, TimeoutError, ConnectionError, http.client.IncompleteRead)
# Retries require an observation or the transfer protocol's offset/receipt checks.
REPLAYABLE = frozenset({
    "get_state", "app.update_status", "guest.status", "get_operation",
    "files.upload_begin", "files.upload_chunk", "files.upload_commit",
    "files.download_begin", "files.download_chunk", "files.download_finish",
})


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise ToolError("MCP redirects are refused; verify the configured endpoint")


class AwakeLease:
    """Renew only this display and ID. Closing a borrowed lease stops our renewals only."""

    def __init__(self, client, duration_ms, display_id, lease_id):
        if client.lease_id is not None:
            raise ToolError("A display lease is already active on this client")
        self.client = client
        self.owned = lease_id is None
        self.stop = threading.Event()
        self.worker = threading.Thread(target=self._renew, name="MagicDeskAwake", daemon=True)
        self.failure = None
        fields = {"durationMillis": duration_ms, "displayId": display_id}
        started = time.monotonic()
        result = client.call("device.keep_awake", fields if self.owned else dict(fields, leaseId=lease_id))
        self.id = result.get("leaseId")
        if not self.id or (not self.owned and self.id != lease_id):
            raise ToolError("Could not confirm the requested display lease")
        self.request = dict(fields, leaseId=self.id)
        client._lease = self
        try:
            self.expires = self._expiry(result, started)
            self.worker.start()
        except BaseException as error:
            self.__exit__(type(error), error, None)
            raise

    def _expiry(self, result, sent):
        if (not result.get("held") or result.get("leaseId") != self.id
                or result.get("displayId") != self.request["displayId"]):
            raise ToolError("Display lease no longer held")
        # Count request latency against the budget, not against the server clock.
        return sent + result["remainingMillis"] / 1000

    def _renew(self):
        # A long command may occupy the main HTTP stream for the whole lease.
        try:
            while True:
                remaining = self.expires - time.monotonic()
                if remaining <= 0:
                    raise ToolError("Display lease expired before renewal")
                if self.stop.wait(remaining / 2):
                    return
                with self.client._peer() as peer:
                    while not self.stop.is_set():
                        sent = time.monotonic()
                        try:
                            result = peer.call("device.keep_awake", self.request,
                                               deadline=self.expires, request_timeout=30)
                        except DISCONNECTED:
                            # Only this exact ID can be extended; never acquire a replacement.
                            if self.expires - time.monotonic() <= 1:
                                raise
                            if self.stop.wait(1):
                                return
                            continue
                        self.expires = self._expiry(result, sent)
                        break
        except Exception as error:
            self.failure = error

    def close(self, *, owner_lost=False):
        if self.stop.is_set():
            return
        self.stop.set()
        if self.worker.ident is not None:
            self.worker.join()
        self.client._lease = None
        if owner_lost:
            return  # the caller established death of the owning runtime
        if self.owned:
            result = self.client.call("device.release_awake", {"leaseId": self.id}, request_timeout=30)
            if not result.get("released"):
                raise ToolError("Display lease release was not confirmed")
        if self.failure:
            raise ToolError(f"Display lease renewal failed: {self.failure}") from self.failure

    def __enter__(self):
        return self.id

    def __exit__(self, kind, primary, traceback):
        try:
            self.close()
        except Exception as error:
            if primary is None:
                raise
            if hasattr(primary, "add_note"):
                primary.add_note(f"Display lease cleanup: {error}")
            else:
                print(f"Display lease cleanup: {error}", file=sys.stderr)


class Client:
    @classmethod
    def configured(cls, config=None, server="magicdesk", **options):
        """A named HTTP endpoint from the controller's MCP configuration."""
        import tomllib
        path = Path(config) if config else Path.home() / ".codex/config.toml"
        with path.open("rb") as stream:
            selected = tomllib.load(stream)["mcp_servers"][server]
        token = selected["http_headers"]["Authorization"].removeprefix("Bearer ")
        return cls(selected["url"], token, **options)

    def __init__(self, endpoint=None, token=None, timeout=300, allow_plaintext=False, request_timeout=120,
                 *, remote=None, profile=None):
        if not math.isfinite(timeout) or timeout <= 0:
            raise ToolError("Reconnect timeout must be finite and positive")
        if not math.isfinite(request_timeout) or request_timeout <= 0:
            raise ToolError("Request timeout must be finite and positive")
        self.timeout = timeout
        self.request_timeout = request_timeout
        self.sequence = 0
        self._lease = None
        if profile is not None:
            if remote is not None:
                raise ToolError("Select exactly one remote MCP profile")
            from mcp_remote import Remote
            remote = Remote(Path(profile))
        self.remote = remote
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
        self.allow_plaintext = allow_plaintext
        self.token = token
        self.opener = urllib.request.build_opener(NoRedirect())
        self.post = self._direct

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        try:
            if self._lease is not None:
                self._lease.__exit__(*exc)
        finally:
            if self.remote is not None:
                self.remote.close()

    def _peer(self):
        if self.remote is not None:
            return Client(remote=self.remote.peer(), timeout=self.timeout, request_timeout=self.request_timeout)
        return Client(self.endpoint, self.token, self.timeout, self.allow_plaintext, self.request_timeout)

    @property
    def lease_id(self):
        return self._lease.id if self._lease is not None else None

    def awake(self, *, duration_ms=None, display_id=0, lease_id=None):
        # A short workload must not shorten a borrowed phone lease by default.
        if duration_ms is None:
            duration_ms = 300000 if lease_id is None else 1800000
        return AwakeLease(self, duration_ms, display_id, lease_id)

    def _direct(self, body, timeout):
        request = urllib.request.Request(self.endpoint, data=body, headers={
            "Content-Type": "application/json", "Accept": "application/json, text/event-stream",
            "Authorization": "Bearer " + self.token})
        with self.opener.open(request, timeout=timeout) as response:
            return response.read(2 * 1024 * 1024 + 1)

    def call(self, name, arguments=None, retry=False, deadline=None, *, request_timeout=None):
        if name in ("guest.start", "graphics.execute") and "operationId" not in (arguments or {}):
            arguments = {**(arguments or {}), "operationId": uuid.uuid4().hex}
        identity = (arguments or {}).get("operationId")
        try:
            data = self.call_result(name, arguments, retry, deadline,
                                    request_timeout=request_timeout)["structuredContent"]["data"]
        except DISCONNECTED:
            if not identity or name not in ("guest.start", "guest.cancel", "graphics.execute", "console.execute"):
                raise
            observer = "guest.status" if name.startswith("guest.") else "get_operation"
            try:
                data = self.call(observer, {"operationId": identity}, retry=True, deadline=deadline)
            except (OSError, ToolError) as error:
                raise ToolError(f"{name} outcome unknown; check {observer} operationId={identity}, do not replay") from error
            if observer == "get_operation" and (data.get("operation") != name
                    or data.get("sessionId") != arguments.get("sessionId")):
                raise ToolError("Recovered command belongs to a different operation or session")
            if name == "guest.cancel" and not data.get("cancelRequested") and data.get("state") == "running":
                raise ToolError(f"Cancellation unconfirmed; check guest.status operationId={identity}")
        if identity and name in (
                "guest.start", "guest.status", "guest.cancel", "graphics.execute", "console.execute", "get_operation"):
            if data.get("operationId") != identity:
                raise ToolError(f"Wrong receipt for {name} operationId={identity}; do not replay")
        return data

    def call_result(self, name, arguments=None, retry=False, deadline=None, *, request_timeout=None):
        """Validated MCP result including image/resource content, without replay by default."""
        if retry and name not in REPLAYABLE:
            raise ToolError(f"No replay contract for {name}")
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
                raise TransportTimeout("MCP reconnect deadline expired; operation outcome may still be pending")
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
                error.close()
                if error.code < 500:
                    raise HttpFailure("MCP HTTP error " + str(error.code)) from error
                if not retry:
                    raise ConnectionLost("MCP HTTP error " + str(error.code)) from error
            except DISCONNECTED as error:
                if not retry:
                    if isinstance(error, TimeoutError):
                        raise TransportTimeout(str(error)) from error
                    raise ConnectionLost(getattr(error, "reason", error)) from error
            # Protocol reconnect backoff, never a guessed Android operation-completion delay.
            time.sleep(min(backoff, max(0, deadline - time.monotonic())))
            backoff = min(2, backoff * 2)


def wait_guest(client, receipt, timeout, *, until=None, on_progress=None):
    """Wait for exit or a caller's output condition. Never infer completion from a timeout."""
    if not math.isfinite(timeout) or timeout < 0:
        raise ToolError("Guest observation timeout must be finite and nonnegative")
    deadline = time.monotonic() + timeout
    while True:
        if receipt["state"] not in ("running", "completed", "failed", "cancelled"):
            raise ToolError("Unknown guest operation state")
        if until is not None and until(receipt):
            return receipt
        if receipt["state"] != "running":
            if until is not None:
                raise ToolError(f"Guest exited before reaching the required state: {receipt}")
            return receipt
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError("Guest observation expired: " + receipt["operationId"])
        # EVENT_WAIT: only an output/lifecycle revision or termination advances the receipt.
        current = client.call("guest.status", {
            "operationId": receipt["operationId"], "afterRevision": receipt["revision"],
            "timeoutMillis": min(30000, max(1, int(remaining * 1000))),
        }, retry=True, deadline=deadline)
        if (current["operationId"] != receipt["operationId"] or current["instanceId"] != receipt["instanceId"]
                or current["revision"] < receipt["revision"]):
            raise ToolError("Guest operation identity changed or revision regressed; do not replay")
        receipt = current
        if on_progress is not None:
            on_progress(receipt)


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


def update(client, apk, update_id=None, *, require_shell=False, permissions=()):
    update_id = update_id or uuid.uuid4().hex
    print("Update updateId=" + update_id, file=sys.stderr)
    before = client.call("get_state", retry=True)
    previous = client.call("app.update_status", {"updateId": update_id}, retry=True)
    sha = digest(apk)
    if previous.get("updateId") != update_id:
        raise ToolError("Received a different update receipt")
    previous_instance = None
    if previous["state"] == "unknown":
        previous_instance = before["app"]["instanceId"]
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
        except DISCONNECTED:
            pass
    elif previous.get("sha256") != sha:
        raise ToolError("updateId belongs to a different APK")
    return wait_update(client, update_id, sha, previous_instance=previous_instance,
                       lease_id=getattr(client, "lease_id", None),
                       require_shell=require_shell, permissions=permissions)


def wait_update(client, update_id, sha, *, previous_instance=None, lease_id=None,
                require_shell=False, permissions=()):
    """Observe only. No workspace, file, installer or privilege mutations, even for an unknown ID."""
    deadline = time.monotonic() + client.timeout
    pending = "installer receipt"
    while time.monotonic() < deadline:
        result = client.call("app.update_status", {"updateId": update_id}, retry=True, deadline=deadline)
        if result.get("updateId") != update_id or (result["state"] != "unknown" and result.get("sha256") != sha):
            raise ToolError("Update receipt does not identify the requested APK and updateId")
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
            running = result.get("runningApp", {})
            old = result.get("previousInstanceId") or previous_instance
            current = running.get("instanceId")
            if not current or not running.get("buildId") or not running.get("apkSha256"):
                raise ToolError("APK installed, but this runtime cannot verify the running APK")
            if current == old or current == previous_instance:
                pending = "replacement process"
            elif running["apkSha256"] != sha or running.get("versionCode") != result["versionCode"]:
                raise ToolError("APK was installed, but a different APK is now running")
            elif result.get("powerRestore") not in ("not_requested", "restored"):
                pending = "power restoration"
            else:
                state = client.call("get_state", retry=True, deadline=deadline)
                awake = state.get("automationAwake", {})
                if any(state["app"].get(k) != running[k] for k in ("instanceId", "buildId", "versionCode")):
                    pending = "stable runtime identity"
                elif lease_id and not (awake.get("held") and awake.get("leaseId") == lease_id):
                    raise ToolError("APK installed, but the requested awake lease was not restored")
                elif require_shell and not state.get("shell", {}).get("ready"):
                    pending = "shell readiness"
                elif missing := set(permissions).difference(state.get("connection", {}).get("permissions", ())):
                    raise ToolError("APK installed, but required MCP permissions are missing: " + ", ".join(sorted(missing)))
                else:
                    return {"update": result, "app": state["app"],
                            "processChanged": current != old if old else None}
        time.sleep(min(0.5, max(0, deadline - time.monotonic())))
    raise TimeoutError(f"Waiting for {pending}; query app.update_status with updateId={update_id}")
