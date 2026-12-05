#!/usr/bin/env python3
"""Installed guest recipes and content workflows, on an independent virtual display."""
import _bootstrap
import argparse
from magicdesk_executor import load_transport
from graphical_fixture import read_restorable_clip, restore_clip
from prepared_graphics import qualified_manifest, run_prepared
import base64
import json
from pathlib import Path
import re
import shlex
import tomllib
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("--protocol", choices=["x11", "wayland"], required=True)
    parser.add_argument("--repeat-digit", action="store_true", help="Investigate rapid repeated GTK accelerator input with 2+2")
    parser.add_argument("--trace-wayland", action="store_true", help="Retain client-side Wayland protocol events for the calculator")
    parser.add_argument("--config", type=Path, default=Path.home() / ".codex/config.toml")
    args = parser.parse_args()
    if args.trace_wayland and args.protocol != "wayland":
        parser.error("--trace-wayland requires --protocol wayland")
    qualified_manifest(args.build, ("applications",))
    transport = load_transport()
    config = tomllib.loads(args.config.read_text())["mcp_servers"]["magicdesk"]
    client = transport.Client(config["url"], config["http_headers"]["Authorization"].removeprefix("Bearer "))
    state = client.call("get_state")
    assert state["shell"]["uid"] == 2000 and state["readiness"]["interactive"]
    assert not state["readiness"]["deviceLocked"] and not state["readiness"]["keyguardLocked"]
    tag = uuid.uuid4().hex
    report = {"runId": tag, "protocol": args.protocol, "app": state["app"], "cases": [],
              "waylandTrace": args.trace_wayland}
    suffix = "-repeat-digit" if args.repeat_digit else ""
    receipt = args.protocol + "-shortcuts" + suffix + "-results.json"
    run_prepared(args, transport, client, report, receipt,
                 lambda console, root, cleanup: exercise(args, transport, client, report, console, root, cleanup))


def exercise(args, transport, client, report, console, root, cleanup):
    tag = report["runId"]
    display = None
    sessions = []
    recipes = []
    clipboard = None
    clipboard_changed = False
    launch_names = set()
    guest_dir = "/tmp/md-shortcut-" + tag
    owns_guest_dir = False

    def command(value):
        result = client.call("console.execute", {"sessionId": console, "command": value})
        assert result["exitCode"] == 0, result
        return result["output"]

    def wait(condition, **selection):
        # EVENT_WAIT: shared task/catalog publication; timeout fails this exact workflow.
        result = client.call("wait_for_state", {"condition": condition, "timeoutMillis": 20000, **selection})
        assert result.get("matched"), result
        return result

    def keys(*values):
        return client.call("input.key_chord", {"displayId": display["id"], "keys": list(values)})

    def type_path(value):
        assert re.fullmatch(r"[a-z0-9/.-]+", value), value
        for character in value:
            keys({"/": "SLASH", ".": "PERIOD", "-": "MINUS"}.get(character, character.upper()))

    def clipboard_text(expected):
        # EVENT_WAIT: asynchronous native selection transfer publishes Android's primary clip.
        result = client.call("clipboard.read_text", {"expectedText": expected, "timeoutMillis": 10000})
        assert result.get("matched") and result.get("text") == expected, result
        return result["text"]

    def capture(task, suffix):
        result = client.call_result("capture_screenshot", {"taskId": task} if task is not None else {"displayId": display["id"]})
        data = next(item["data"] for item in result["content"] if item["type"] == "image")
        path = args.build / ("shortcut-" + tag + "-" + suffix + ".png")
        path.write_bytes(base64.b64decode(data, validate=True))
        return path.name

    try:
        report["rejectedFilters"] = []
        for name, value in [("windowTitle", "Document"), ("parentWindowId", 1)]:
            try:
                client.call("wait_for_state", {"condition": "display_present", "displayId": 0,
                    "sessionId": "fixture", name: value, "timeoutMillis": 1})
                raise AssertionError("Inapplicable presence filter was ignored: " + name)
            except transport.ToolError as error:
                rejected = json.loads(str(error))
                assert rejected["error"]["code"] == "INVALID_ARGUMENT", rejected
                report["rejectedFilters"].append(name)
        cli = command("command -v shroot").strip()
        assert cli.startswith("/") and "\n" not in cli
        installed = shlex.join([cli, "--store", root + "/store", "--", "/bin/sh", "-c"])

        def guest(value):
            return command("timeout 30 " + installed + " " + shlex.quote(value))

        guest("set -eu; if test ! -e /etc/passwd; then /bin/sh /usr/bin/md-prepare-applications; fi")
        guest("mkdir -m 700 " + guest_dir)
        owns_guest_dir = True
        document = guest_dir + "/seed.txt"
        guest("printf 'seed\\n' > " + shlex.quote(document))
        opened_document = guest_dir + "/opened.txt"
        opened_text = "File picker content: " + tag
        guest("printf %s " + shlex.quote(opened_text) + " > " + shlex.quote(opened_document))
        apk = command("pm path io.github.mekhontsev.magicdesk").strip().removeprefix("package:")
        assert apk.startswith("/") and "\n" not in apk
        awaiter = root + "/md-await-exit"
        display = client.call("create_display", {"type": "virtual", "width": 1000, "height": 700, "densityDpi": 160})

        def focused_host(session, window):
            host = wait("graphics_host_attached", sessionId=session, windowId=window, displayId=display["id"])["matchingHosts"]
            assert len(host) == 1 and host[0]["displayId"] == display["id"] and not host[0]["managed"], host
            task = host[0]["taskId"]
            wait("task_focused", taskId=task, displayId=display["id"])
            wait("app_ready", taskId=task, displayId=display["id"])
            return task

        def dialog(case, parent=None):
            if args.protocol == "wayland":
                observed = wait("graphics_window_present", sessionId=case["sessionId"],
                    parentWindowId=parent or case["windowId"])
                items = [w for w in observed["session"]["windows"] if w["mapped"]
                    and w["parentWindowId"] == (parent or case["windowId"])]
                assert len(items) == 1, observed
                selected = items[0]["windowId"]
                return selected, focused_host(case["sessionId"], selected)
            observed = wait("graphics_family_present", sessionId=case["sessionId"],
                windowId=case["windowId"], memberType="dialog", memberParentId=parent or case["windowId"])
            items = [w for w in observed["matchingMembers"] if w["transientFor"] == (parent or case["windowId"])]
            assert len(items) == 1, observed
            return items[0]["id"], focused_host(case["sessionId"], case["windowId"])

        def dialog_gone(case, native):
            if args.protocol == "wayland":
                wait("graphics_window_absent", sessionId=case["sessionId"], windowId=native)
            else:
                wait("graphics_family_absent", sessionId=case["sessionId"], windowId=case["windowId"], memberId=native)

        def open_dialog(case, *chord):
            keys(*chord)
            return dialog(case)

        def launch(application, command_line):
            name = "Guest recipe " + tag + " " + application
            path = root + "/" + tag + "-" + application + ".desktop"
            recipes.append(path)
            encoder = shlex.join(["/system/bin/app_process", "-Xnoimage-dex2oat", "/",
                "io.github.mekhontsev.magicdesk.GuestRecipeFixture", args.protocol,
                root + "/store", root + "/rootfs/usr/share/X11/xkb", name, command_line, path])
            command("env -u LD_PRELOAD -u LD_LIBRARY_PATH CLASSPATH=" + shlex.quote(apk)
                    + " " + encoder + " > " + shlex.quote(path))
            launch_names.add(name)
            accepted = client.call("launch_desktop_entry", {"desktopPath": path, "displayId": display["id"],
                "placement": "display", "instance": "new"})
            assert accepted.get("accepted"), accepted
            # EVENT_WAIT: executor starts this exact recipe; no settling delay or repeated launch.
            command("timeout 25 " + shlex.quote(awaiter) + " " + shlex.quote(path + ".started"))
            found = [s for s in client.call("graphics.list")["sessions"] if s["name"] == name]
            assert len(found) == 1, found
            session = found[0]["sessionId"]
            sessions.append(session)
            ready = wait("graphics_window_present", sessionId=session, parentWindowId=0)["session"]
            assert ready["executorUid"] == 2000 and ready["serverUid"] not in (0, 2000), ready
            windows = [w for w in ready["windows"] if w["mapped"] and not w["parentWindowId"]]
            assert len(windows) == 1, windows
            window = windows[0]["windowId"]
            task = focused_host(session, window)
            case = {"application": application, "path": path, "sessionId": session,
                    "taskId": task, "windowId": window, "serverUid": ready["serverUid"], "title": windows[0]["title"]}
            report["cases"].append(case)
            print("PASS recipe launch " + application, flush=True)
            return case

        editor = launch("mousepad", "/usr/bin/mousepad " + shlex.quote(document))
        editor["capture"] = capture(editor["taskId"], "editor")
        clipboard = read_restorable_clip(client)
        text = "MagicDesk guest: " + chr(0x416) + chr(0x1f600) + "\n" + tag
        clipboard_changed = True
        client.call("clipboard.write_text", {"text": text})
        keys("CTRL_LEFT", "A")
        keys("CTRL_LEFT", "V")
        keys("CTRL_LEFT", "S")
        editor["savedText"] = guest("cat " + shlex.quote(document))
        assert editor["savedText"] == text, editor["savedText"]
        # Change text in the guest, so a stale Android clipboard cannot satisfy the assertion.
        keys("CTRL_LEFT", "MOVE_HOME")
        keys("G")
        keys("2")
        keys("2")
        keys("CTRL_LEFT", "A")
        keys("CTRL_LEFT", "C")
        keys("CTRL_LEFT", "S")
        editor["savedText"] = guest("cat " + shlex.quote(document))
        assert editor["savedText"] == "g22" + text, editor["savedText"]
        clipboard_text("g22" + text)
        print("PASS bidirectional Unicode clipboard, repeated keys and guest file save", flush=True)

        native, task = open_dialog(editor, "CTRL_LEFT", "O")
        editor["dialogCapture"] = capture(task, "file-dialog")
        keys("ESCAPE")
        dialog_gone(editor, native)
        focused_host(editor["sessionId"], editor["windowId"])
        print("PASS guest file dialog mapping and keyboard dismissal", flush=True)

        native, task = open_dialog(editor, "CTRL_LEFT", "O")
        keys("CTRL_LEFT", "L")
        keys("CTRL_LEFT", "A")
        type_path(opened_document)
        editor["locationCapture"] = capture(task, "file-location")
        keys("ENTER")
        dialog_gone(editor, native)
        assert editor["title"].count(Path(document).name) == 1, editor["title"]
        expected_title = editor["title"].replace(Path(document).name, Path(opened_document).name)
        wait("graphics_window_present", sessionId=editor["sessionId"], windowId=editor["windowId"], windowTitle=expected_title)
        focused_host(editor["sessionId"], editor["windowId"])
        keys("CTRL_LEFT", "A")
        keys("CTRL_LEFT", "C")
        editor["openedText"] = clipboard_text(opened_text)
        editor["openedCapture"] = capture(editor["taskId"], "opened-document")
        print("PASS file picker open, document title publication and actual content", flush=True)

        saved_as = guest_dir + "/saved.txt"
        native, task = open_dialog(editor, "CTRL_LEFT", "SHIFT_LEFT", "S")
        keys("CTRL_LEFT", "A")
        type_path(saved_as)
        keys("CTRL_LEFT", "TAB")
        editor["saveAsCapture"] = capture(task, "save-as")
        keys("ALT_LEFT", "S")
        dialog_gone(editor, native)
        focused_host(editor["sessionId"], editor["windowId"])
        editor["savedAsText"] = guest("cat " + shlex.quote(saved_as))
        assert editor["savedAsText"] == opened_text, editor
        print("PASS Save As with fresh-process readback", flush=True)

        native, task = open_dialog(editor, "CTRL_LEFT", "SHIFT_LEFT", "S")
        keys("CTRL_LEFT", "A")
        type_path(document)
        # An existing pathname offers GTK completion; dismiss that observed popup,
        # not the file dialog. Its keyboard grab otherwise consumes Save's mnemonic.
        if args.protocol == "wayland":
            offered = wait("graphics_family_present", sessionId=editor["sessionId"], windowId=native, memberType="subsurface")
            completion = offered["matchingMembers"][-1]["id"]
            keys("ESCAPE")
            wait("graphics_family_absent", sessionId=editor["sessionId"], windowId=native, memberId=completion)
        keys("ALT_LEFT", "S")
        confirmation, task = dialog(editor, native)
        editor["overwriteCapture"] = capture(task, "overwrite")
        keys("ALT_LEFT", "R")
        dialog_gone(editor, confirmation)
        dialog_gone(editor, native)
        focused_host(editor["sessionId"], editor["windowId"])
        editor["overwrittenText"] = guest("cat " + shlex.quote(document))
        assert editor["overwrittenText"] == opened_text
        print("PASS overwrite confirmation and fresh-process readback", flush=True)

        blocked = guest_dir + "/blocked"
        guest("mkdir -m 000 " + blocked)
        native, task = open_dialog(editor, "CTRL_LEFT", "SHIFT_LEFT", "S")
        keys("CTRL_LEFT", "A")
        type_path(blocked + "/forbidden.txt")
        keys("CTRL_LEFT", "TAB")
        keys("ALT_LEFT", "S")
        denied, task = dialog(editor, native)
        editor["deniedCapture"] = capture(task, "denied")
        keys("ESCAPE")
        dialog_gone(editor, denied)
        if args.protocol == "wayland": focused_host(editor["sessionId"], native)
        keys("ESCAPE")
        dialog_gone(editor, native)
        focused_host(editor["sessionId"], editor["windowId"])
        guest("chmod 700 " + shlex.quote(blocked) + "; test ! -e " + shlex.quote(blocked + "/forbidden.txt"))
        print("PASS inaccessible path, error dismissal and cancellation without mutation", flush=True)

        native, task = open_dialog(editor, "CTRL_LEFT", "SHIFT_LEFT", "S")
        # Fixture-only points in the captured 1000x700 GTK chooser, not production UI policy.
        keys("CTRL_LEFT", "A")
        type_path(guest_dir + "/placeholder.txt")
        keys("CTRL_LEFT", "TAB")
        client.call("input.gesture", {"displayId": display["id"], "type": "tap",
            "points": [{"x": 976, "y": 114 if args.protocol == "wayland" else 95}]})
        folder_popup = None
        if args.protocol == "wayland":
            offered = wait("graphics_family_present", sessionId=editor["sessionId"],
                windowId=native, memberType="subsurface")
            folder_popup = offered["matchingMembers"][-1]["id"]
        # X11 GTK paints this popover inside its existing dialog, without a new XID.
        client.call("input.gesture", {"displayId": display["id"], "type": "tap",
            "points": [{"x": 760, "y": 196 if args.protocol == "wayland" else 177}]})
        editor["newFolderCapture"] = capture(task, "new-folder")
        folder = "md-folder-" + tag
        keys("CTRL_LEFT", "A")
        type_path(folder)
        keys("CTRL_LEFT", "A")
        keys("CTRL_LEFT", "C")
        clipboard_text(folder)
        editor["folderNameCapture"] = capture(task, "folder-name")
        keys("ENTER")
        if folder_popup is not None:
            wait("graphics_family_absent", sessionId=editor["sessionId"], windowId=native, memberId=folder_popup)
        guest("test -d " + guest_dir + "/" + folder)
        keys("ESCAPE")
        dialog_gone(editor, native)
        focused_host(editor["sessionId"], editor["windowId"])
        guest("test -d " + guest_dir + "/" + folder)
        editor["createdFolder"] = guest_dir + "/" + folder
        print("PASS file chooser creates a directory, cancellation retains only that directory", flush=True)

        # A unique application config keeps another run's notation/preferences out of this case.
        calculator_command = shlex.join(["env", "GALCULATOR_CONFIG=" + guest_dir + "/galculator",
            *(["WAYLAND_DEBUG=client"] if args.trace_wayland else []), "/usr/bin/galculator"])
        calculator = launch("galculator", calculator_command)
        first, second, expected = ("2", "2", "4") if args.repeat_digit else ("7", "8", "15")
        calculator["expression"] = first + "+" + second
        keys(first)
        keys("NUMPAD_ADD")
        keys(second)
        keys("NUMPAD_ENTER")
        keys("CTRL_LEFT", "C")
        calculator["clipboard"] = client.call("clipboard.read_text", {"expectedText": expected, "timeoutMillis": 10000})
        calculator["capture"] = capture(calculator["taskId"], "calculator")
        assert calculator["clipboard"].get("matched") and calculator["clipboard"].get("text") == expected, calculator["clipboard"]
        calculator["result"] = calculator["clipboard"]["text"]
        active = client.call("graphics.list")["sessions"]
        assert all(any(s["sessionId"] == case["sessionId"] and any(w["windowId"] == case["windowId"]
            for w in s["windows"]) for s in active) for case in [editor, calculator])
        client.call("graphics.close_window", {"sessionId": calculator["sessionId"], "windowId": calculator["windowId"]})
        wait("graphics_window_absent", sessionId=calculator["sessionId"], windowId=calculator["windowId"])
        calculator["exit"] = command("timeout 25 " + shlex.quote(awaiter) + " " + shlex.quote(calculator["path"] + ".exit"))
        client.call("launch_desktop_entry", {"desktopPath": editor["path"], "displayId": display["id"],
            "placement": "display", "instance": "reuse"})
        wait("task_focused", taskId=editor["taskId"], displayId=display["id"])
        attached = wait("graphics_host_attached", sessionId=editor["sessionId"], windowId=editor["windowId"], displayId=display["id"])
        assert len(attached["matchingHosts"]) == 1 and attached["matchingHosts"][0]["taskId"] == editor["taskId"]
        print("PASS simultaneous applications, independent close and recipe reuse", flush=True)
        client.call("graphics.close_window", {"sessionId": editor["sessionId"], "windowId": editor["windowId"]})
        wait("graphics_window_absent", sessionId=editor["sessionId"], windowId=editor["windowId"])
        editor["exit"] = command("timeout 25 " + shlex.quote(awaiter) + " " + shlex.quote(editor["path"] + ".exit"))
        final = client.call("get_state")
        assert not final["workspaces"] and final["homeLease"] is None
        report["passed"] = True
    except Exception as error:
        report["failure"] = str(error)
        with cleanup.step("collect failure state"):
            report["failureState"] = client.call("get_state")
        with cleanup.step("collect failure log"):
            report["failureLog"] = command("logcat -d -t 12000 | grep -E 'InputDispatcher|ClipboardService|HostedContent|MagicDeskClipboard' | tail -100")
        if display:
            with cleanup.step("capture failed display"):
                report["failureCapture"] = capture(None, "failure")
        raise
    finally:
        report["logs"] = {}
        for path in recipes:
            with cleanup.step("download " + path):
                if command("test ! -f " + shlex.quote(path + ".log") + " || printf present"):
                    local = args.build / Path(path + ".log").name
                    transport.download(client, path + ".log", local, overwrite=True)
                    content = local.read_text()
                    report["logs"][path] = {"file": local.name, "bytes": local.stat().st_size,
                        "monitorWarnings": content.count("GDK_IS_MONITOR")}
        if launch_names:
            cleanup.sessions(client, sessions, lambda item: item["name"] in launch_names)
        if display:
            cleanup.display(client, display)
        if clipboard_changed:
            with cleanup.step("restore clipboard"):
                restore_clip(client, clipboard)
        if owns_guest_dir:
            with cleanup.step("remove guest shortcut files"):
                guest("if test -d " + guest_dir + "/blocked; then chmod 700 " + guest_dir
                      + "/blocked || exit 1; fi; rm -rf -- " + guest_dir)


if __name__ == "__main__":
    main()
