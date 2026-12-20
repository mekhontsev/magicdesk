import base64
import importlib.util
import io
import json
import pathlib
import tempfile
import unittest
from unittest.mock import Mock

spec = importlib.util.spec_from_file_location("mcp_client", pathlib.Path(__file__).parents[1] / "mcp-client.py")
mcp = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mcp)


class ClientTest(unittest.TestCase):
    def test_remote_transport_is_exclusive_and_never_replays_commands(self):
        remote = Mock()
        with self.assertRaises(mcp.ToolError):
            mcp.Client("http://127.0.0.1:8765/mcp", "token", remote=remote)
        client = mcp.Client(remote=remote)
        remote.post.side_effect = mcp.urllib.error.URLError("disconnected")
        with self.assertRaises(mcp.urllib.error.URLError):
            client.call("console.execute")
        self.assertEqual(1, remote.post.call_count)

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
                        return {"app": {"versionCode": 2, "instanceId": str(len(calls))}, "workspaces": []}
                    if name == "app.update_status":
                        return ({"state": "unknown"} if calls.count(name) == 1 else
                                {"state": "installed", "versionCode": 2})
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
                                return {"app": {"versionCode": 2, "instanceId": "new"}, "workspaces": []}
                            if name == "app.update_status":
                                if outcome == "restart_failed":
                                    return {"state": "installed", "versionCode": 2, "sha256": mcp.digest(apk),
                                            "powerRestore": "not_requested", "runtimeStartError": "rejected"}
                                return {"state": "installed", "versionCode": 2, "sha256": mcp.digest(apk),
                                        "powerRestore": "pending" if calls.count(name) <= 2 else outcome}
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
                        return {"state": "completion_unknown", "sha256": mcp.digest(apk)}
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
                                return {"app": {"versionCode": 2,
                                                "instanceId": "new" if self.installed else "old"},
                                        "workspaces": [{"displayId": display_id}
                                                       for display_id in reversed(self.remaining)]}
                            if name == "app.update_status":
                                return {"state": "installed" if self.installed else "unknown",
                                        "versionCode": 2}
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
