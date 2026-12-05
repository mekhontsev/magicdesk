#!/usr/bin/env python3
"""Qt guest through production recipes, Android IME and an independent display."""
import _bootstrap
import argparse
from magicdesk_executor import load_transport, source_root
from graphical_fixture import read_restorable_clip, restore_clip
from prepared_graphics import qualified_manifest, run_prepared
import base64
from pathlib import Path
import shlex
import tomllib
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("--config", type=Path, default=Path.home() / ".codex/config.toml")
    parser.add_argument("--skip-correction", action="store_true", help="Separate coverage for a toolkit with a diagnosed correction limitation")
    args = parser.parse_args()
    qualified_manifest(args.build, ("applications",), ("qml-qt6", "qt6-wayland"))
    transport = load_transport()
    config = tomllib.loads(args.config.read_text())["mcp_servers"]["magicdesk"]
    client = transport.Client(config["url"], config["http_headers"]["Authorization"].removeprefix("Bearer "))
    state = client.call("get_state")
    assert state["shell"]["uid"] == 2000 and state["readiness"]["interactive"]
    assert not state["readiness"]["deviceLocked"] and not state["workspaces"]
    tag = uuid.uuid4().hex
    report = {"runId": tag, "app": state["app"], "correction": not args.skip_correction, "passed": False}
    receipt = "qt-results" + ("-without-correction" if args.skip_correction else "") + ".json"
    run_prepared(args, transport, client, report, receipt,
                 lambda console, root, cleanup: exercise(args, transport, client, report, console, root, cleanup))


def exercise(args, transport, client, report, console, root, cleanup):
    tag = report["runId"]
    name = "Guest Qt " + tag
    display = None
    session = None
    launch_requested = False
    clipboard = None
    clipboard_changed = False
    prior_ime = None
    restore_ime = disable_fixture_ime = False
    fixture_ime = "io.github.mekhontsev.magicdesk/.HostedFixtureIme"
    path = None
    guest_dir = "/tmp/md-qt-" + tag
    editor, trace = guest_dir + "/editor.qml", guest_dir + "/ime.log"
    owns_guest_dir = False

    def command(value):
        result = client.call("console.execute", {"sessionId": console, "command": value})
        assert result["exitCode"] == 0, result
        return result["output"]

    def wait(condition, **values):
        # EVENT_WAIT: exact host/catalog publication; timeout fails this workflow.
        result = client.call("wait_for_state", {"condition": condition, "timeoutMillis": 20000, **values})
        assert result.get("matched"), result
        return result

    def keys(*values):
        client.call("input.key_chord", {"displayId": display["id"], "keys": list(values)})

    try:
        cli = command("command -v shroot").strip()
        store = root + "/store"
        installed = shlex.join([cli, "--store", store, "--", "/bin/sh", "-c"])

        def guest(value):
            return command("timeout 30 " + installed + " " + shlex.quote(value))

        guest("if test ! -e /etc/passwd; then /bin/sh /usr/bin/md-prepare-applications; fi")
        guest("mkdir -m 700 " + guest_dir)
        owns_guest_dir = True
        source = root + "/editor-" + tag + ".qml"
        transport.upload(client, source_root() / "wayland-runtime/tests/toolkits/editor.qml", source)
        command(installed + " " + shlex.quote("cat > " + editor) + " < " + shlex.quote(source))
        launch = "env WAYLAND_DEBUG=client QT_QPA_PLATFORM=wayland QT_WAYLAND_TEXT_INPUT_PROTOCOL=zwp_text_input_v3 QT_QUICK_BACKEND=software QT_QUICK_CONTROLS_STYLE=Basic /usr/lib/qt6/bin/qml " + editor
        display = client.call("create_display", {"type": "virtual", "width": 1000, "height": 700, "densityDpi": 160})
        prior_ime = command("settings get secure default_input_method").strip()
        enabled = command("settings get secure enabled_input_methods").strip()
        assert prior_ime and prior_ime != "null"
        if fixture_ime not in [s.split(";")[0] for s in enabled.split(":")]:
            disable_fixture_ime = True
            command("ime enable " + fixture_ime)
        if prior_ime != fixture_ime:
            restore_ime = True
            command("ime set " + fixture_ime)
        report["instrumentation"] = command(shlex.join(["am", "instrument", "--no-restart", "-w",
            "-e", "display", str(display["id"]), "-e", "ime", "true", "-e", "entryY", "95",
            "-e", "correction", "false" if args.skip_correction else "true",
            "-e", "guestStore", store, "-e", "keyboard", root + "/rootfs/usr/share/X11/xkb",
            "-e", "command", launch + " 2> " + trace,
            "io.github.mekhontsev.magicdesk/.HostedGuestEditorInstrumentation"]))
        trace_copy = root + "/" + tag + "-qt-ime.log"
        command(installed + " " + shlex.quote("cat " + trace) + " > " + shlex.quote(trace_copy))
        transport.download(client, trace_copy, args.build / (tag + "-qt-ime.log"))
        report["imeTrace"] = tag + "-qt-ime.log"
        assert "guest_editor=PASS" in report["instrumentation"], report["instrumentation"]
        print("PASS Qt Android IME, Unicode, purpose/privacy, caret and dialog", flush=True)
        apk = command("pm path io.github.mekhontsev.magicdesk").strip().removeprefix("package:")
        path = root + "/" + tag + "-qt.desktop"
        encoder = shlex.join(["/system/bin/app_process", "-Xnoimage-dex2oat", "/",
            "io.github.mekhontsev.magicdesk.GuestRecipeFixture", "wayland", store,
            root + "/rootfs/usr/share/X11/xkb", name, launch, path])
        command("env -u LD_PRELOAD -u LD_LIBRARY_PATH CLASSPATH=" + shlex.quote(apk) + " " + encoder + " > " + shlex.quote(path))
        awaiter = root + "/md-await-exit"
        launch_requested = True
        client.call("launch_desktop_entry", {"desktopPath": path, "displayId": display["id"], "placement": "display", "instance": "new"})
        # EVENT_WAIT: exact execution receipt, not a startup delay or repeated launch.
        command("timeout 25 " + shlex.quote(awaiter) + " " + shlex.quote(path + ".started"))
        session = next(s["sessionId"] for s in client.call("graphics.list")["sessions"] if s["name"] == name)
        catalog = wait("graphics_window_present", sessionId=session, parentWindowId=0)["session"]["windows"]
        window = next(w["windowId"] for w in catalog if w["mapped"] and not w["parentWindowId"])
        host = wait("graphics_host_attached", sessionId=session, windowId=window, displayId=display["id"])["matchingHosts"][0]
        assert host["displayId"] == display["id"] and not host["managed"]
        wait("app_ready", taskId=host["taskId"], displayId=display["id"])
        wait("task_focused", taskId=host["taskId"], displayId=display["id"])
        # Fixture entry coordinates, as in HostedGuestEditorInstrumentation.
        client.call("input.gesture", {"displayId": display["id"], "type": "tap",
            "points": [{"x": 100, "y": 95}]})
        clipboard = read_restorable_clip(client)
        text = "Qt " + chr(0x416) + chr(0x1f600) + " " + tag
        clipboard_changed = True
        client.call("clipboard.write_text", {"text": text})
        keys("CTRL_LEFT", "V")
        keys("MOVE_HOME")
        keys("Q")
        keys("CTRL_LEFT", "A")
        keys("CTRL_LEFT", "C")
        copied = client.call("clipboard.read_text", {"expectedText": "q" + text, "timeoutMillis": 10000})
        assert copied.get("matched"), copied
        report["clipboard"] = copied["text"]
        image = client.call_result("capture_screenshot", {"taskId": host["taskId"]})
        (args.build / (tag + "-qt.png")).write_bytes(base64.b64decode(next(c["data"] for c in image["content"] if c["type"] == "image")))
        for _ in range(6): keys("TAB")
        keys("SPACE")
        child = wait("graphics_window_present", sessionId=session, parentWindowId=window)["session"]["windows"]
        child = next(w["windowId"] for w in child if w["mapped"] and w["parentWindowId"] == window)
        wait("graphics_host_attached", sessionId=session, windowId=child, displayId=display["id"])
        client.call("graphics.close_window", {"sessionId": session, "windowId": child})
        wait("graphics_window_absent", sessionId=session, windowId=child)
        client.call("graphics.close_window", {"sessionId": session, "windowId": window})
        wait("graphics_window_absent", sessionId=session, windowId=window)
        report["exit"] = command("timeout 25 " + shlex.quote(awaiter) + " " + shlex.quote(path + ".exit"))
        assert not client.call("get_state")["workspaces"]
        print("PASS Qt Unicode clipboard, dependent dialog and clean protocol close", flush=True)
        report["passed"] = True
    except Exception as error:
        report["failure"] = str(error)
        with cleanup.step("collect failure state"):
            report["failureState"] = client.call("get_state")
        if display:
            with cleanup.step("capture failed display"):
                captured = client.call_result("capture_screenshot", {"displayId": display["id"]})
                image = next(c["data"] for c in captured["content"] if c["type"] == "image")
                (args.build / (tag + "-qt-failure.png")).write_bytes(base64.b64decode(image))
        raise
    finally:
        if path:
            with cleanup.step("download Qt log"):
                transport.download(client, path + ".log", args.build / (tag + "-qt.log"), overwrite=True)
        if launch_requested:
            cleanup.sessions(client, [session] if session else [], lambda item: item["name"] == name)
        if restore_ime:
            with cleanup.step("restore selected IME"):
                command("ime set " + shlex.quote(prior_ime))
        if disable_fixture_ime:
            with cleanup.step("disable fixture IME"):
                command("ime disable " + fixture_ime)
        if display:
            cleanup.display(client, display)
        if clipboard_changed:
            with cleanup.step("restore clipboard"):
                restore_clip(client, clipboard)
        if owns_guest_dir:
            with cleanup.step("remove guest Qt files"):
                guest("rm -f " + editor + " " + trace + " && rmdir " + guest_dir)


if __name__ == "__main__":
    main()
