import base64
import io
import json
import pathlib
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
import mcp_client as mcp


def running(instance="new"):
    return {"instanceId": instance, "buildId": "build", "versionCode": 2}


def installed(apk, **changes):
    sha = mcp.digest(apk)
    return {"updateId": "update1234567890", "sha256": sha, "state": "installed",
            "versionCode": 2, "previousInstanceId": "old", "powerRestore": "not_requested",
            "runningApp": dict(running(), apkSha256=sha), **changes}


class ClientTest(unittest.TestCase):
    def test_disconnect_observes_exact_operation_without_resubmitting(self):
        for action, observer in (("guest.start", "guest.status"), ("guest.cancel", "guest.status"),
                                 ("console.execute", "get_operation"), ("graphics.execute", "get_operation")):
            with self.subTest(action=action):
                client = mcp.Client(remote=Mock())
                seen = []

                def post(payload, timeout):
                    request = json.loads(payload)["params"]
                    seen.append(request)
                    if len(seen) == 1:
                        raise ConnectionResetError("lost ack")
                    identity = seen[0]["arguments"]["operationId"]
                    self.assertEqual({"operationId": identity}, request["arguments"])
                    data = dict(operationId=identity, operation=action, state="running",
                                sessionId="owned", cancelRequested=True)
                    return json.dumps({"result": {"structuredContent": {"success": True, "data": data}}}).encode()

                client.post = post
                args = {"sessionId": "owned"}
                if action in ("console.execute", "guest.cancel"):
                    args["operationId"] = "held_request_0123"
                result = client.call(action, args)
                self.assertEqual(seen[0]["arguments"]["operationId"], result["operationId"])
                self.assertEqual([action, observer], [item["name"] for item in seen])

    def test_no_replay_of_foreign_or_missing_receipts(self):
        for reply in ({"operationId": "foreign"}, {"operationId": "held_request_0123",
                       "operation": "console.execute", "sessionId": "other"}, None):
            client = mcp.Client(remote=Mock())
            client.call_result = Mock(side_effect=[TimeoutError(), mcp.ToolError("gone") if reply is None
                                      else {"structuredContent": {"data": reply}}])
            with self.assertRaises(mcp.ToolError):
                client.call("console.execute", {"sessionId": "own", "operationId": "held_request_0123"})
            self.assertEqual(["console.execute", "get_operation"],
                             [req.args[0] for req in client.call_result.call_args_list])
        client = mcp.Client(remote=Mock())
        for name in ("app.update", "console.execute", "guest.start", "device.keep_awake"):
            with self.assertRaisesRegex(mcp.ToolError, "No replay"):
                client.call(name, retry=True)
        client.remote.post.assert_not_called()

    def test_lease_ownership_and_loss_of_process(self):
        for borrowed, lost in ((False, False), (True, False), (False, True)):
            client = mcp.Client(remote=Mock())
            held = dict(leaseId="owned", displayId=0, held=True, remainingMillis=60000)
            client.call = Mock(side_effect=[held, {"released": True}])
            lease = client.awake(lease_id="owned" if borrowed else None)
            with self.assertRaises(mcp.ToolError):
                client.awake()
            lease.close(owner_lost=lost)
            lease.close()
            self.assertIsNone(client.lease_id)
            self.assertEqual(1 if borrowed or lost else 2, client.call.call_count)
            self.assertEqual(borrowed, "leaseId" in client.call.call_args_list[0].args[1])
            if not borrowed and not lost:
                self.assertEqual(("device.release_awake", {"leaseId": "owned"}), client.call.call_args.args)

    def test_lease_renewal_uses_separate_stream_and_never_replaces_lost_id(self):
        client = mcp.Client(remote=Mock())
        held = dict(leaseId="ours", displayId=0, held=True, remainingMillis=1000)
        client.call = Mock(side_effect=[held, {"released": True}])
        peer = mcp.Client(remote=Mock())
        attempted = mcp.threading.Event()

        def renew(*args, **kwargs):
            attempted.set()
            return dict(held, leaseId="foreign")

        peer.call = Mock(side_effect=renew)
        client._peer = Mock(return_value=peer)
        with self.assertRaisesRegex(mcp.ToolError, "renewal failed"):
            with client.awake():
                self.assertTrue(attempted.wait(3))
        peer.call.assert_called_once()
        self.assertEqual("ours", peer.call.call_args.args[1]["leaseId"])
        self.assertEqual(("device.release_awake", {"leaseId": "ours"}), client.call.call_args.args)
        peer.remote.close.assert_called_once()

    def test_controller_exit_releases_owned_lease_even_on_workload_failure(self):
        remote = Mock()
        client = mcp.Client(remote=remote)
        held = dict(leaseId="ours", displayId=0, held=True, remainingMillis=300000)
        client.call = Mock(side_effect=[held, {"released": True}])
        with self.assertRaisesRegex(RuntimeError, "work failed"):
            with client:
                client.awake()
                raise RuntimeError("work failed")
        self.assertIsNone(client.lease_id)
        self.assertEqual(("device.release_awake", {"leaseId": "ours"}), client.call.call_args.args)
        remote.close.assert_called_once()

    def test_guest_observation_rejects_wrong_owner_or_reversed_revision(self):
        start = dict(operationId="ours", instanceId="before", revision=2, state="running")
        for change in (dict(operationId="peer"), dict(instanceId="after"), dict(revision=1)):
            client = Mock()
            client.call.return_value = dict(start, state="completed", **change)
            with self.assertRaisesRegex(mcp.ToolError, "do not replay"):
                mcp.wait_guest(client, start, 20)
            client.call.assert_called_once()
            self.assertEqual("guest.status", client.call.call_args.args[0])
            self.assertEqual(2, client.call.call_args.args[1]["afterRevision"])
        client = Mock()
        with self.assertRaises(TimeoutError):
            mcp.wait_guest(client, start, 0)
        client.call.assert_not_called()
        client.call.side_effect = [dict(start, revision=3), dict(start, revision=4, state="failed")]
        observed = []
        end = mcp.wait_guest(client, start, 20, on_progress=lambda data: observed.append(data["revision"]))
        self.assertEqual([3, 4], observed)
        self.assertEqual("failed", end["state"])
        self.assertEqual(3, client.call.call_args.args[1]["afterRevision"])

    def test_update_observation_rejects_stale_receipt_or_unrestored_lease(self):
        app = running()
        result = dict(state="installed", versionCode=2, sha256="expected", updateId="ours",
                      runningApp=dict(app, apkSha256="expected"), previousInstanceId="old", powerRestore="restored")
        for change, expected in ((dict(updateId="other"), "receipt"), (dict(sha256="other"), "receipt"),
                                 (dict(runningApp=app), "cannot verify"),
                                 (dict(runningApp=dict(app, apkSha256="later")), "different APK"),
                                 ({}, "awake lease")):
            client = Mock(timeout=5)
            client.call.side_effect = [dict(result, **change),
                dict(app=app, automationAwake=dict(held=True, leaseId="another"))]
            with self.assertRaisesRegex(mcp.ToolError, expected):
                mcp.wait_update(client, "ours", "expected", lease_id="requested")
            self.assertTrue(all(c.args[0] in ("get_state", "app.update_status") for c in client.call.call_args_list))

    def test_replacement_and_service_readiness_must_agree_on_one_instance(self):
        client = Mock(timeout=5)
        def receipt(instance):
            return dict(state="installed", versionCode=2, sha256="expected", updateId="ours",
                        runningApp=dict(running(instance), apkSha256="expected"),
                        previousInstanceId="old", powerRestore="not_requested")
        ready = dict(app=running(), shell=dict(ready=True), connection=dict(permissions=["shell"]))
        client.call.side_effect = [receipt("old"), receipt("intermediate"), ready,
                                   receipt("new"), dict(ready, shell=dict(ready=False)), receipt("new"), ready]
        with patch.object(mcp.time, "sleep"):
            outcome = mcp.wait_update(client, "ours", "expected", require_shell=True, permissions=["shell"])
        self.assertEqual(7, client.call.call_count)
        self.assertTrue(outcome["processChanged"])
        self.assertEqual(running(), outcome["app"])

    def test_remote_transport_is_exclusive_and_never_replays_commands(self):
        remote = Mock()
        with self.assertRaises(mcp.ToolError):
            mcp.Client("http://127.0.0.1:8765/mcp", "token", remote=remote)
        client = mcp.Client(remote=remote)
        remote.post.side_effect = mcp.urllib.error.URLError("disconnected")
        with self.assertRaises(mcp.urllib.error.URLError):
            client.call("console.execute")
        self.assertEqual(1, remote.post.call_count)

    def test_transport_failure_is_distinct_from_a_tool_or_workload_failure(self):
        for cause in (mcp.urllib.error.URLError(BrokenPipeError()), TimeoutError(),
                      mcp.urllib.error.HTTPError("remote:/mcp", 400, "bad request", {}, None),
                      mcp.urllib.error.HTTPError("remote:/mcp", 503, "unavailable", {}, None)):
            remote = Mock()
            remote.post.side_effect = cause
            with self.subTest(cause=cause), self.assertRaises(mcp.TRANSPORT_ERRORS) as result:
                mcp.Client(remote=remote).call("console.execute")
            self.assertIs(result.exception.__cause__, cause)
            retryable = not isinstance(cause, mcp.urllib.error.HTTPError) or cause.code >= 500
            self.assertEqual(isinstance(result.exception, mcp.DISCONNECTED), retryable)
            remote.post.assert_called_once()
        self.assertNotIsInstance(mcp.ToolError("guest refused"), mcp.TRANSPORT_ERRORS)
        self.assertNotIsInstance(TimeoutError("guest hung"), mcp.TRANSPORT_ERRORS)

    def test_console_identity_follows_every_transfer_request(self):
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / "data"
            path.write_bytes(b"abc")
            client = Mock()
            client.call.side_effect = [
                {"state": "active", "offset": 0, "chunkBytes": 3},
                {"state": "active", "offset": 3}, {"state": "completed"},
                {"state": "active", "size": 3, "sha256": mcp.digest(path)},
                {"data": "YWJj", "nextOffset": 3}, {},
            ]
            mcp.upload(client, path, "/input", console_session_id="console-test")
            mcp.download(client, "/input", path.with_name("copy"), console_session_id="console-test")
            self.assertEqual(len(client.call.call_args_list), 6)
            for request in client.call.call_args_list:
                self.assertEqual(request.args[1]["consoleSessionId"], "console-test")

    def test_per_call_request_bound_does_not_mutate_client(self):
        client = mcp.Client("http://127.0.0.1:8765/mcp", "token", timeout=270, request_timeout=240)
        client.opener = Mock()
        payload = {"result": {"structuredContent": {"success": True, "data": {}}}}
        client.opener.open.side_effect = lambda *args, **kwargs: io.BytesIO(json.dumps(payload).encode())
        client.call("console.execute", deadline=mcp.time.monotonic() + 1245, request_timeout=1245)
        self.assertGreater(client.opener.open.call_args.kwargs["timeout"], 1240)
        self.assertEqual((client.timeout, client.request_timeout), (270, 240))
        client.call("console.status")
        self.assertEqual(client.opener.open.call_args.kwargs["timeout"], 240)
        client.call("console.execute", deadline=mcp.time.monotonic() + 10, request_timeout=1245)
        self.assertLessEqual(client.opener.open.call_args.kwargs["timeout"], 10)
        for value in (0, -1, float("inf"), float("nan")):
            with self.assertRaises(mcp.ToolError):
                client.call("console.execute", request_timeout=value)

    def test_long_request_keeps_deadline_and_does_not_replay(self):
        client = mcp.Client("http://127.0.0.1:8765/mcp", "token", timeout=600, request_timeout=400)
        client.opener = Mock()
        payload = {"result": {"structuredContent": {"success": True, "data": {}}}}
        client.opener.open.side_effect = lambda *args, **kwargs: io.BytesIO(json.dumps(payload).encode())
        client.call("console.execute")
        self.assertEqual(400, client.opener.open.call_args.kwargs["timeout"])
        client.call("console.execute", deadline=mcp.time.monotonic() + 10)
        self.assertLessEqual(client.opener.open.call_args.kwargs["timeout"], 10)
        client.opener.open.side_effect = TimeoutError("read deadline")
        before = client.opener.open.call_count
        with self.assertRaises(TimeoutError):
            client.call("console.execute")
        self.assertEqual(before + 1, client.opener.open.call_count)
        for value in (0, -1, float("inf"), float("nan")):
            with self.assertRaises(mcp.ToolError):
                mcp.Client("http://127.0.0.1:8765/mcp", "token", request_timeout=value)
            with self.assertRaises(mcp.ToolError):
                mcp.Client("http://127.0.0.1:8765/mcp", "token", timeout=value)

    def test_validated_result_retains_images_and_data_call_stays_compatible(self):
        result = {"structuredContent": {"success": True, "data": {"width": 3}},
                  "content": [{"type": "image", "mimeType": "image/png", "data": "AQID"}]}
        client = mcp.Client("http://127.0.0.1:8765/mcp", "token")
        client.opener = Mock()
        client.opener.open.side_effect = lambda *args, **kwargs: io.BytesIO(json.dumps({"result": result}).encode())
        self.assertEqual(result, client.call_result("capture_screenshot", {"taskId": 7}))
        self.assertEqual({"width": 3}, client.call("capture_screenshot", {"taskId": 7}))
        self.assertEqual(2, client.opener.open.call_count)

    def test_content_call_still_rejects_tool_errors_without_replay(self):
        client = mcp.Client("http://127.0.0.1:8765/mcp", "token")
        client.opener = Mock()
        failed = {"result": {"structuredContent": {"success": False,
                  "message": "denied", "error": {"code": "PERMISSION_DENIED"}}, "content": []}}
        client.opener.open.return_value = io.BytesIO(json.dumps(failed).encode())
        with self.assertRaisesRegex(mcp.ToolError, "PERMISSION_DENIED"):
            client.call_result("capture_screenshot", {"taskId": 7})
        self.assertEqual(1, client.opener.open.call_count)

    def test_network_requires_explicit_plaintext_consent(self):
        with self.assertRaises(mcp.ToolError):
            mcp.Client("http://192.168.1.9:8765/mcp", "token")
        mcp.Client("http://127.0.0.1:8765/mcp", "token")
        mcp.Client("http://192.168.1.9:8765/mcp", "token", allow_plaintext=True)
        with self.assertRaises(mcp.ToolError):
            mcp.Client("https://user:password@example.test/mcp", "token")

    def test_upload_starts_at_acknowledged_offset(self):
        with tempfile.TemporaryDirectory() as directory:
            source = pathlib.Path(directory) / "source.bin"
            source.write_bytes(b"binary\0content")
            received = bytearray(b"bin")

            class Fake:
                def call(self, name, args, **kwargs):
                    if name == "files.upload_begin":
                        return {"state": "active", "offset": 3, "chunkBytes": 4}
                    if name == "files.upload_commit":
                        return {"state": "completed"}
                    self.assert_offset(args)
                    received.extend(base64.b64decode(args["data"]))
                    return {"state": "active", "offset": len(received), "chunkBytes": 4}

                def assert_offset(self, args):
                    assert args["offset"] == len(received)

            self.assertEqual("completed", mcp.upload(Fake(), source, "/data/local/tmp/file", "transfer1234567890")["state"])
            self.assertEqual(source.read_bytes(), received)

    def test_download_keeps_existing_destination_and_verifies_hash(self):
        with tempfile.TemporaryDirectory() as directory:
            target = pathlib.Path(directory) / "target.bin"
            expected = b"binary\0content"

            class Fake:
                def call(self, name, args, **kwargs):
                    if name == "files.download_begin":
                        return {"state": "active", "size": len(expected), "sha256": mcp.hashlib.sha256(expected).hexdigest()}
                    if name == "files.download_finish":
                        return {}
                    data = expected[args["offset"]:]
                    return {"data": base64.b64encode(data).decode(), "nextOffset": len(expected)}

            mcp.download(Fake(), "/file", target, "transfer1234567890")
            self.assertEqual(expected, target.read_bytes())
            with self.assertRaises(mcp.ToolError):
                mcp.download(Fake(), "/file", target)

    def test_upload_follows_acknowledgement_that_advanced_during_retry(self):
        with tempfile.TemporaryDirectory() as directory:
            source = pathlib.Path(directory) / "input"
            source.write_bytes(b"abcdefghijkl")
            writes = []

            def call(name, args, **kwargs):
                if name == "files.upload_begin":
                    return {"state": "active", "offset": 0, "chunkBytes": 4}
                if name == "files.upload_commit":
                    return {"state": "completed"}
                writes.append((args["offset"], base64.b64decode(args["data"])))
                return {"state": "active", "offset": 8 if len(writes) == 1 else 12, "chunkBytes": 4}

            mcp.upload(Mock(call=call), source, "/output", "transfer1234567890")
            self.assertEqual([(0, b"abcd"), (8, b"ijkl")], writes)

    def test_download_does_not_append_beyond_announced_end(self):
        with tempfile.TemporaryDirectory() as directory:
            target = pathlib.Path(directory) / "output"
            transfer = "transfer1234567890"
            fake = Mock()
            fake.call.side_effect = [{"state": "active", "size": 1, "sha256": "0" * 64},
                                     {"data": "YWJj", "nextOffset": 3}]
            with self.assertRaises(mcp.ToolError):
                mcp.download(fake, "/input", target, transfer)
            self.assertEqual(b"", target.with_name(target.name + "." + transfer + ".part").read_bytes())

    def test_lost_update_response_does_not_repeat_install(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = pathlib.Path(directory) / "app.apk"
            apk.write_bytes(b"apk")
            calls = []

            class Fake:
                timeout = 1

                def call(self, name, args=None, **kwargs):
                    calls.append(name)
                    if name == "get_state":
                        return {"app": running("old" if calls.count(name) == 1 else "new"), "workspaces": []}
                    if name == "app.update_status":
                        return (dict(args, state="unknown") if calls.count(name) == 1 else
                                installed(apk, previousInstanceId=None))
                    if name == "wait_for_state":
                        assert args["timeoutMillis"] == 30000
                        return {"matched": True}
                    if name == "console.open":
                        return {"sessionId": "update-console"}
                    if name == "console.execute":
                        return {"exitCode": 0, "output": "/selected/runtime/cache/tmp"}
                    if name == "console.close":
                        return {}
                    if name == "files.upload_begin":
                        assert args["path"] == "/selected/runtime/cache/tmp/update-update1234567890.apk"
                        return {"state": "active", "offset": 3, "chunkBytes": 4}
                    if name == "app.update":
                        assert args["uploadId"] == args["updateId"] and "path" not in args
                        raise ConnectionResetError("app replaced")
                    raise AssertionError(name)

            result = mcp.update(Fake(), apk, "update1234567890")
            self.assertTrue(result["processChanged"])
            self.assertEqual(1, calls.count("app.update"))
            self.assertNotIn("close_desktop", calls)

    def test_update_waits_for_power_handoff_without_reinstalling(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = pathlib.Path(directory) / "app.apk"
            apk.write_bytes(b"apk")
            for outcome in ("restored", "failed", "restart_failed"):
                with self.subTest(outcome=outcome):
                    calls = []

                    class Fake:
                        timeout = 2

                        def call(self, name, args=None, **kwargs):
                            calls.append(name)
                            if name == "get_state":
                                return {"app": running(), "workspaces": []}
                            if name == "app.update_status":
                                if outcome == "restart_failed":
                                    return installed(apk, runtimeStartError="rejected")
                                return installed(apk, powerRestore="pending" if calls.count(name) <= 2 else outcome)
                            raise AssertionError(name)

                    if outcome == "restart_failed":
                        with self.assertRaisesRegex(mcp.ToolError, "APK installed, but automation restart failed"):
                            mcp.update(Fake(), apk, "update1234567890")
                    elif outcome == "failed":
                        with self.assertRaisesRegex(mcp.ToolError, "APK installed, but phone power restoration failed"):
                            mcp.update(Fake(), apk, "update1234567890")
                    else:
                        result = mcp.update(Fake(), apk, "update1234567890")
                        self.assertEqual("restored", result["update"]["powerRestore"])
                        self.assertTrue(result["processChanged"])  # relative to submission, not reconnection
                    self.assertNotIn("app.update", calls)
                    self.assertEqual(2 if outcome == "restart_failed" else 3, calls.count("app.update_status"))

    def test_unknown_completion_never_repeats_an_accepted_update(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = pathlib.Path(directory) / "app.apk"
            apk.write_bytes(b"apk")
            calls = []

            class Fake:
                timeout = 1

                def call(self, name, args=None, **kwargs):
                    calls.append(name)
                    if name == "get_state":
                        return {"app": {"versionCode": 2, "instanceId": "new"}, "workspaces": []}
                    if name == "app.update_status":
                        return dict(args, state="completion_unknown", sha256=mcp.digest(apk))
                    raise AssertionError(name)

            with self.assertRaisesRegex(mcp.ToolError, "outcome is unknown"):
                mcp.update(Fake(), apk, "update1234567890")
            self.assertNotIn("app.update", calls)

    def test_update_waits_for_each_workspace_and_stops_on_incomplete_cleanup(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = pathlib.Path(directory) / "app.apk"
            apk.write_bytes(b"apk")
            for incomplete_display in (None, 0, 52):
                with self.subTest(incomplete_display=incomplete_display):
                    calls = []

                    class Fake:
                        timeout = 1
                        pending = None
                        remaining = [0, 52]
                        installed = False

                        def call(self, name, args=None, **kwargs):
                            calls.append((name, args))
                            if name == "get_state":
                                return {"app": running("new" if self.installed else "old"),
                                        "workspaces": [{"displayId": display_id}
                                                       for display_id in reversed(self.remaining)]}
                            if name == "app.update_status":
                                return installed(apk) if self.installed else dict(args, state="unknown")
                            if name == "close_desktop":
                                assert self.pending is None
                                assert args["displayId"] == self.remaining[0]
                                self.pending = args["displayId"]
                                return {}
                            if name == "wait_for_state":
                                assert args["condition"] == "desktop_inactive"
                                assert args["timeoutMillis"] == 30000
                                if "displayId" in args:
                                    assert args["displayId"] == self.pending
                                    if self.pending == incomplete_display:
                                        return {"matched": False, "waitExpired": True}
                                    self.remaining.remove(self.pending)
                                    self.pending = None
                                else:
                                    assert not self.remaining
                                return {"matched": True}
                            if name == "files.upload_begin":
                                assert self.pending is None and not self.remaining
                                return {"state": "active", "offset": 3, "chunkBytes": 4}
                            if name == "console.open":
                                return {"sessionId": "update-console"}
                            if name == "console.execute":
                                return {"exitCode": 0, "output": "/selected/runtime/cache/tmp"}
                            if name == "console.close":
                                return {}
                            if name == "app.update":
                                assert self.pending is None and not self.remaining
                                self.installed = True
                                return {}
                            raise AssertionError(name)

                    if incomplete_display is None:
                        self.assertTrue(mcp.update(Fake(), apk, "update1234567890")["processChanged"])
                        self.assertEqual([0, 52], [args["displayId"] for name, args in calls
                                                  if name == "close_desktop"])
                    else:
                        with self.assertRaisesRegex(mcp.ToolError, "cleanup has not completed"):
                            mcp.update(Fake(), apk, "update1234567890")
                        self.assertFalse(any(name in ("files.upload_begin", "app.update")
                                             for name, args in calls))


if __name__ == "__main__":
    unittest.main()
