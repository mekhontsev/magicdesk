"""Failure-path checks for the actual graphical qualification drivers, without a device."""
import json
from pathlib import Path
import shlex
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

import _bootstrap
from graphical_fixture import EntryPublication, FixtureCleanup, read_restorable_clip, restore_clip
import test_gpu
import test_distribution_app
import test_steamos_graphics
import test_qt
import test_x11_shm
import test_installer_graphics


class QualificationTest(unittest.TestCase):
    def test_catalog_publication_never_claims_an_old_unrelated_or_ambiguous_session(self):
        client = Mock()
        old = [dict(name="Editor", sessionId=1)]
        other = old + [dict(name="Terminal", sessionId=2)]
        wanted = other + [dict(name="Editor", sessionId=3)]
        ambiguous = wanted + [dict(name="Editor", sessionId=4)]
        client.call.side_effect = [dict(sessions=rows) for rows in (old, other, other, wanted, ambiguous)]
        publication = EntryPublication(client, "Editor")
        self.assertIsNone(publication.current())
        self.assertEqual(3, publication.wait())
        with self.assertRaisesRegex(RuntimeError, 'Ambiguous'):
            publication.current()

    def test_catalog_snapshot_failure_neither_claims_a_session_nor_loses_its_report(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            home = root / ".codex"
            home.mkdir()
            (home / "config.toml").write_text('[mcp_servers.magicdesk]\nurl="mock"\nhttp_headers={Authorization="fixture"}\n')
            transport, client = Mock(), Mock()
            transport.Client.return_value = client
            def call(tool, args=None):
                if tool == "get_state": return dict(shell=dict(uid=2000), workspaces=[], graphics=[], app={}, homeLease=False)
                if tool == "create_display": return dict(id=3, uniqueId="owned")
                if tool == "device.keep_awake": return dict(leaseId="lease")
                if tool == "list_desktop_entries":
                    return dict(truncated=False, entries=[dict(name="Editor", desktopPath="/magicdesk-editor.desktop")])
                if tool == "graphics.list": raise OSError("snapshot unavailable")
                if tool == "wait_for_state": return dict(matched=True)
                if tool not in ("device.release_awake", "remove_display"): self.fail(tool)
            client.call.side_effect = call
            with patch.object(test_installer_graphics, "load_transport", return_value=transport), \
                    patch.object(_bootstrap, "SOURCE", root), patch.object(Path, "home", return_value=root), \
                    patch.object(sys, "argv", ["graphics", "--names", "guest"]):
                self.assertEqual(1, test_installer_graphics.main())
            receipt, = (root / "build").glob("installer-graphics-*/report.json")
            evidence = json.loads(receipt.read_text())
            self.assertFalse(evidence["passed"])
            self.assertEqual("snapshot unavailable", evidence["checks"][0]["error"])
            client.call.assert_any_call("remove_display", dict(displayId=3, uniqueId="owned"))
            client.call.assert_any_call("device.release_awake", dict(leaseId="lease"))

    def test_distribution_preparation_uses_selected_guest_identity_and_reports_missing_payload(self):
        for application in ("blender", "gtkgl"):
            with self.subTest(application=application), tempfile.TemporaryDirectory() as directory:
                base = Path(directory)
                config = base / ".codex/config.toml"
                config.parent.mkdir()
                config.write_text('[mcp_servers.magicdesk]\nurl="mock"\nhttp_headers={Authorization="fixture"}\n')
                transport, client, commands = Mock(), Mock(), []
                transport.Client.return_value = client
                def call(tool, args=None):
                    if tool == "get_state":
                        return {"shell": {"uid": 2000}, "readiness": {"interactive": True, "deviceLocked": False,
                                "keyguardLocked": False}, "app": {}}
                    if tool == "console.open": return {"sessionId": 6}
                    if tool == "console.execute":
                        commands.append(args["command"])
                        if args["command"].startswith("id -u"):
                            return {"exitCode": 0, "output": "2000\n/tmp/shell\n"}
                        return {"exitCode": 0, "output": ""}
                    if tool != "console.close": self.fail("unexpected tool " + tool)
                client.call.side_effect = call
                with patch.object(test_distribution_app, "load_transport", return_value=transport), \
                        patch.object(test_distribution_app._bootstrap, "fixture", side_effect=FileNotFoundError("payload missing")), \
                        patch.object(Path, "home", return_value=base), \
                        patch.object(sys, "argv", ["app", directory, "--application", application, "--protocol", "wayland",
                                                  "--store", "store", "--runtime", "/runtime", "--user", "1234:1234",
                                                  "--keyboard-directory", "kbd"]):
                    with self.assertRaisesRegex(FileNotFoundError, "payload missing"):
                        test_distribution_app.main()
                client.call.assert_any_call("console.close", {"sessionId": 6})
                self.assertEqual(application == "gtkgl", any("--user 1234:1234 -- /bin/rm" in c for c in commands))
                result = json.loads((base / (application + "-wayland-distribution.json")).read_text())
                self.assertFalse(result["passed"])
                self.assertEqual("payload missing", result["failure"])

    def test_steam_lost_launch_reply_and_failed_lease_release_still_remove_display(self):
        with tempfile.TemporaryDirectory() as directory:
            suite = Mock(base=directory, runner="shroot", entry_options=[], report={"id": "run", "passed": False})
            primary = OSError("reply lost")
            def call(tool, args=None):
                if tool == "get_state": return {"readiness": {"interactive": True, "deviceLocked": False}}
                if tool == "create_display": return {"id": 6, "uniqueId": "owned"}
                if tool == "device.keep_awake": return {"leaseId": "ours"}
                if tool == "graphics.start": raise primary
                if tool == "graphics.list": return {"sessions": [
                    {"name": "SteamOS ARM64 steam run", "sessionId": "ours"},
                    {"name": "SteamOS ARM64 steam other", "sessionId": "other"}]}
                if tool == "device.release_awake": raise OSError("lease service unavailable")
                if tool == "wait_for_state": return {"matched": True}
            suite.client.call.side_effect = call
            with patch.object(test_steamos_graphics, "Suite", return_value=suite), \
                    patch.object(test_steamos_graphics, "compile_recipe", return_value={}), \
                    patch.object(sys, "argv", ["steam", directory, "store", "--client", "steam", "--installed"]):
                with self.assertRaises(OSError) as caught:
                    test_steamos_graphics.main()
            self.assertIs(primary, caught.exception)
            self.assertIn("lease service unavailable", str(suite.report["cleanupErrors"]))
            suite.client.call.assert_any_call("graphics.stop", {"sessionId": "ours"})
            suite.client.call.assert_any_call("remove_display", {"displayId": 6, "uniqueId": "owned"})
            self.assertNotIn("kill -TERM", str(suite.command.call_args_list))
            suite.finish.assert_called_once()

    def test_clipboard_admission_and_restore_preserve_item_count_and_sensitivity(self):
        clip = {"access": "available", "truncated": False, "magicDeskFileClip": False,
                "itemCount": 1, "mimeTypes": ["text/plain"], "text": "", "sensitive": True}
        for changes in ({"truncated": True}, {"itemCount": 2}, {"access": "denied"},
                        {"mimeTypes": ["text/uri-list"]}, {"magicDeskFileClip": True}):
            with self.subTest(changes=changes):
                client = Mock()
                client.call.return_value = {**clip, **changes}
                with self.assertRaises(RuntimeError):
                    read_restorable_clip(client)
                client.call.assert_called_once_with("clipboard.read_text")
        client = Mock()
        client.call.return_value = clip
        restore_clip(client, read_restorable_clip(client))
        client.call.assert_called_with("clipboard.write_text", {"text": "", "sensitive": True})
        client.call.return_value = {**clip, "access": "empty", "itemCount": 0, "mimeTypes": []}
        restore_clip(client, read_restorable_clip(client))
        client.call.assert_called_with("clipboard.clear")

    def test_lost_start_reply_recovers_only_own_session_and_keeps_known_ids_on_discovery_error(self):
        for discovery_fails in (False, True):
            with self.subTest(discovery_fails=discovery_fails):
                client, report, stopped = Mock(), {}, []
                cleanup = FixtureCleanup(report)
                def call(tool, args=None):
                    if tool == "graphics.start":
                        if args["name"] == "second": raise OSError("lost")
                        return {"sessionId": "a"}
                    if tool == "graphics.list":
                        if discovery_fails: raise OSError("snapshot failed")
                        return {"sessions": [dict(sessionId=s, name=n) for s, n in
                                             [("a", "first"), ("b", "second"), ("c", "unrelated")]]}
                    if tool == "graphics.stop": stopped.append(args["sessionId"])
                    if tool == "wait_for_state": return {"matched": True}
                client.call.side_effect = call
                cleanup.start_session(client, {"name": "first"})
                with self.assertRaises(OSError):
                    cleanup.start_session(client, {"name": "second"})
                cleanup.stop_sessions(client)
                self.assertEqual(["a"] if discovery_fails else ["a", "b"], stopped)
                self.assertEqual(discovery_fails, bool(report["cleanupErrors"]))

    def test_gpu_failure_still_saves_report_without_removing_borrowed_display(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            config = base / ".codex" / "config.toml"
            config.parent.mkdir()
            config.write_text('[mcp_servers.magicdesk]\nurl="mock"\nhttp_headers={Authorization="fixture"}\n')
            transport, client = Mock(), Mock()
            transport.Client.return_value = client
            primary = OSError("lost GPU launch reply")
            def call(tool, args=None):
                if tool == "get_state":
                    return {"shell": {"uid": 2000}, "readiness": {"interactive": True, "deviceLocked": False}, "app": {}}
                if tool == "console.open": return {"sessionId": 12}
                if tool == "console.execute": return {"exitCode": 0, "output": ""}
                if tool == "list_displays": return {"displays": [{"id": 7, "defaultDisplay": False, "state": 2}]}
                if tool == "graphics.start": raise primary
                if tool == "graphics.list": return {"sessions": []}
                if tool == "console.close": raise OSError("close failed")
                self.fail("unexpected tool: " + tool)
            client.call.side_effect = call
            with patch.object(test_gpu, "load_transport", return_value=transport), patch.object(Path, "home", return_value=base), \
                    patch.object(sys, "argv", ["gpu", str(base), "--store", "store", "--runtime", "runtime",
                                              "--keyboard-directory", "kbd", "--display", "7", "--installed"]):
                with self.assertRaises(OSError) as caught:
                    test_gpu.main()
            self.assertIs(caught.exception, primary)
            report = json.loads((base / "wayland-gpu.json").read_text())
            self.assertFalse(report["passed"])
            self.assertIn("close failed", str(report["cleanupErrors"]))
            self.assertEqual("lost GPU launch reply", report["failure"])

    def test_second_shm_case_cannot_use_first_cases_success_marker(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            suite = Mock(base=directory, runner="shroot", report={"id": "test", "cases": [], "passed": False})
            suite.image_command.return_value = ["fixture-export"]
            def command(argv, **options):
                if argv[0] in ("cat", "rm"):
                    return subprocess.run(argv, check=True, capture_output=True, text=True).stdout
                if Path(argv[0]).name == "await":
                    self.assertEqual("0\n", Path(argv[1]).read_text())
                return ""
            def call(tool, args=None):
                if tool == "get_state": return {"homeLease": None, "workspaces": []}
                if tool == "graphics.start": return {"sessionId": "mine"}
                if tool == "wait_for_state":
                    return {"matched": True, "session": {"executorUid": 2000, "serverUid": 12345}}
                if tool == "graphics.execute":
                    subprocess.run(["sh", "-c", args["command"].replace("/system/bin/sh",
                                   shlex.quote(shutil.which("sh")))], check=True)
                return {}
            suite.client.call.side_effect = call
            suite.command.side_effect = command
            first = ("printf '%s\\n' 'PASS MIT-SHM: AttachFd and CreateSegment' "
                     "'PASS MIT-SHM: swapped replay and abrupt client teardown' "
                     "'PASS MIT-SHM: real pixels, private IPC namespace, readonly rejection, invalid IDs, RMID and pixmap lifetime'")
            with patch.object(test_x11_shm, "Suite", return_value=suite), \
                    patch.object(test_x11_shm, "compile_recipe", return_value={}), \
                    patch.object(test_x11_shm.subprocess, "check_output", side_effect=[first, ":"]), \
                    patch.object(sys, "argv", ["fixture", str(base), "store"]):
                with self.assertRaises(AssertionError):
                    test_x11_shm.main()
            self.assertFalse(suite.report["passed"])
            self.assertEqual(["resources"], [c["name"] for c in suite.report["cases"] if c["passed"]])
            suite.finish.assert_called_once()

    def test_qt_diagnostics_and_discovery_failures_do_not_abandon_device_state(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            config = base / "config.toml"
            config.write_text('[mcp_servers.magicdesk]\nurl="mock"\nhttp_headers={Authorization="fixture"}\n')
            manifest = dict(profile="applications", packages=[dict(name=n) for n in ("qml-qt6", "qt6-wayland")])
            (base / "manifest.json").write_text(json.dumps(manifest))
            (base / "results-shell").mkdir()
            (base / "results-shell/device-results.json").write_text(json.dumps({"manifest": manifest,
                "checks": [{"name": "executor remains usable after cancellation", "passed": True}],
                "directory": "/already/deleted"}))
            transport, client = Mock(), Mock()
            transport.Client.return_value = client
            commands = []
            primary = OSError("launcher reply lost")
            state = {"app": {}, "shell": {"uid": 2000}, "readiness": {"interactive": True, "deviceLocked": False},
                     "workspaces": []}
            def call(tool, args=None, **options):
                if tool == "get_state":
                    if not commands: return state
                    raise OSError("no diagnostic snapshot")
                if tool == "console.open": return {"sessionId": 81}
                if tool == "console.execute":
                    cmd = args["command"]
                    commands.append(cmd)
                    value = {"command -v shroot": "/bin/shroot", "settings get secure default_input_method": "mine/.Ime",
                             "settings get secure enabled_input_methods": "mine/.Ime"}.get(cmd, "")
                    if cmd.startswith("id -u"): value = "2000\n/data/local/tmp/magicdesk/cache/tmp\n"
                    if "am instrument" in cmd: value = "guest_editor=PASS"
                    return {"exitCode": 0, "output": value}
                if tool == "create_display": return {"id": 5, "uniqueId": "owned"}
                if tool == "launch_desktop_entry": raise primary
                if tool == "graphics.list": raise OSError("no session snapshot")
                if tool == "wait_for_state": return {"matched": True}
                return {}
            client.call.side_effect = call
            client.call_result.side_effect = OSError("no screenshot")
            with patch.object(test_qt, "load_transport", return_value=transport), \
                    patch.object(sys, "argv", ["qt", str(base), "--config", str(config)]):
                with self.assertRaises(OSError) as caught:
                    test_qt.main()
            self.assertIs(primary, caught.exception)
            self.assertIn("ime set mine/.Ime", commands)
            self.assertIn("ime disable io.github.mekhontsev.magicdesk/.HostedFixtureIme", commands)
            client.call.assert_any_call("remove_display", {"displayId": 5, "uniqueId": "owned"})
            client.call.assert_any_call("console.close", {"sessionId": 81})
            report = json.loads((base / "qt-results.json").read_text())
            self.assertFalse(report["passed"])
            self.assertEqual("launcher reply lost", report["failure"])
            self.assertIn("no session snapshot", str(report["cleanupErrors"]))
            self.assertTrue(report["workspaceRetained"])
            self.assertFalse(any("/already/deleted" in command for command in commands))
