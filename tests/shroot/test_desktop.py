#!/usr/bin/env python3
"""Exercise a prepared Xfce session in one retained X11 viewer, without Desktop."""
import _bootstrap
import argparse
from magicdesk_executor import load_transport
import base64
from graphical_fixture import FixtureCleanup
from pathlib import Path
from contextlib import ExitStack
from graphical_recipe import native_recipe_tools, recipe_command
import shlex
import subprocess
import tomllib
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("--store", required=True)
    parser.add_argument("--runtime", required=True)
    parser.add_argument("--installed", action="store_true", help="Use the installed APK's guest CLI")
    parser.add_argument("--keyboard-directory", required=True)
    parser.add_argument("--trace", help="Optional native observer wrapper executable")
    args = parser.parse_args()
    transport = load_transport()
    config = tomllib.loads((Path.home() / ".codex/config.toml").read_text())["mcp_servers"]["magicdesk"]
    client = transport.Client(config["url"], config["http_headers"]["Authorization"].removeprefix("Bearer "))
    before = client.call("get_state")
    assert before["shell"]["uid"] == 2000 and before["readiness"]["interactive"]
    assert not before["readiness"]["deviceLocked"]
    tag = uuid.uuid4().hex
    report = {"id": tag, "passed": False, "app": before["app"]}
    console = client.call("console.open", {"directory": "/data/local/tmp"})["sessionId"]
    display = None
    cleanup = FixtureCleanup(report)
    staged = ExitStack()
    tools = None
    log = args.runtime + "/desktop-" + tag + ".log"
    receipt = log + ".exit"
    directory = "/tmp/desktop-" + tag
    owns_directory = False
    bus_file = directory + "/bus"
    document = directory + "/note.txt"
    profile = directory + "/profile"
    runner = "shroot" if args.installed else args.runtime + "/libshroot_guest_run.so"

    def command(text):
        response = client.call("console.execute", {"sessionId": console, "command": text})
        assert response["exitCode"] == 0, response
        return response["output"]

    def wait(condition, **selection):
        # EVENT_WAIT: native catalog/host lifecycle; timeout fails rather than establishes readiness.
        response = client.call("wait_for_state", {"condition": condition, "timeoutMillis": 30000, **selection})
        assert response.get("matched"), response
        return response

    def launch(command_text, completion):
        recipe = subprocess.check_output(["java", "-cp", str(args.build / "recipe-classes"),
            "io.github.mekhontsev.magicdesk.GraphicalRecipe", "routed", "x11", args.store, "/home/shell", command_text], text=True)
        script = ("{ " + recipe_command(recipe, tools,
            prefix=["timeout", "180", *([args.trace] if args.trace else [])])
            + "; r=$?; printf '%s\\n' \"$r\" > " + shlex.quote(completion)
            + "; } >> " + shlex.quote(log) + " 2>&1")
        client.call("graphics.execute", {"sessionId": session, "command": script})

    def completed(completion):
        result = command("timeout 30 " + shlex.quote(args.runtime + "/md-await-exit") + " " + shlex.quote(completion))
        return result

    try:
        if not args.installed:
            tools = staged.enter_context(native_recipe_tools(command, cleanup, args.runtime))
        display = client.call("create_display", {"type": "virtual", "width": 1200, "height": 800, "densityDpi": 160})
        session = cleanup.start_session(client, {"protocol": "x11", "backend": "shell", "connection": "routed",
            "name": "Guest Xfce " + tag, "keyboardDirectory": args.keyboard_directory})
        ready = wait("graphics_ready", sessionId=session)["session"]
        assert ready["executorUid"] == 2000 and ready["serverUid"] not in (0, 2000)
        client.call("graphics.open_window", {"sessionId": session, "windowId": 0,
            "placement": "display", "displayId": display["id"], "uniqueId": display["uniqueId"]})
        host = wait("graphics_host_attached", sessionId=session, windowId=0, displayId=display["id"])["matchingHosts"][0]
        assert host["wholeDesktop"] and not host["managed"]
        task = host["taskId"]
        wait("task_focused", taskId=task, displayId=display["id"])
        command(shlex.join([runner, "--store", args.store, "--", "/bin/mkdir", directory]))
        owns_directory = True
        script = ("export XDG_CURRENT_DESKTOP=XFCE XDG_SESSION_TYPE=x11 XFSM_VERBOSE=1 "
            "LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=softpipe; "
            "export XDG_CONFIG_HOME=" + shlex.quote(profile + "/config") + " XDG_CACHE_HOME="
            + shlex.quote(profile + "/cache") + "; "
            "mkdir -p \"$XDG_CONFIG_HOME\" \"$XDG_CACHE_HOME\"; "
            "printf '%s\\n' \"$DBUS_SESSION_BUS_ADDRESS\" > " + shlex.quote(bus_file) + "; "
            "xfce4-session & session=$!; "
            "timeout 40 md-x11-desktop || { kill $session; wait $session; exit 1; }; "
            "md-xfce-session || { kill $session; wait $session; exit 1; }; "
            "printf 'desktop seed\\n' > " + shlex.quote(document) + "; "
            "xfce4-terminal --disable-server --title=Guest-Terminal & "
            "mousepad " + shlex.quote(document) + " & wait $session")
        launch(script, receipt)
        mapped = wait("graphics_window_present", sessionId=session, windowTitle=document + " - Mousepad")
        report["mapped"] = mapped
        editor = next(w for w in mapped["session"]["windows"] if w["appId"] == "Mousepad")
        launch("md-x11-desktop activate " + str(editor["windowId"]), receipt + ".focus")
        completed(receipt + ".focus")
        for keys in [["CTRL_LEFT", "A"], ["X"], ["F"], ["C"], ["E"], ["ENTER"], ["CTRL_LEFT", "S"]]:
            client.call("input.key_chord", {"displayId": display["id"], "keys": keys})
        report["saved"] = command(shlex.join([runner,
            "--store", args.store, "--", "/bin/cat", document]))
        assert report["saved"] == "xfce\n"
        launch("md-x11-desktop resize " + str(editor["windowId"]) + " 640 420", receipt + ".resize")
        completed(receipt + ".resize")
        capture = client.call_result("capture_screenshot", {"taskId": task})
        png = base64.b64decode(next(c["data"] for c in capture["content"] if c["type"] == "image"))
        (args.build / "guest-desktop.png").write_bytes(png)
        rgb = subprocess.check_output(["magick", "png:-", "-depth", "8", "rgb:-"], input=png)
        assert len(set(zip(rgb[::3], rgb[1::3], rgb[2::3]))) > 100
        report["capture"] = "guest-desktop.png"
        report["shellLog"] = command("cat " + shlex.quote(log))
        assert "PASS Xfce shell:" in report["shellLog"]
        client.call("graphics.detach_viewer", {"sessionId": session, "taskId": task})
        wait("task_absent", taskId=task)
        retained = client.call("graphics.list")
        report["retained"] = retained
        client.call("graphics.open_window", {"sessionId": session, "windowId": 0,
            "placement": "display", "displayId": display["id"], "uniqueId": display["uniqueId"]})
        wait("graphics_host_attached", sessionId=session, windowId=0, displayId=display["id"])
        launch("export DBUS_SESSION_BUS_ADDRESS=$(cat " + shlex.quote(bus_file) + "); "
            "export LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=softpipe; "
            "xfce4-session-logout --logout --fast", receipt + ".logout")
        completed(receipt + ".logout")
        report["exit"] = completed(receipt)
        after = client.call("get_state")
        assert before["homeLease"] == after["homeLease"] and before["workspaces"] == after["workspaces"]
        report["passed"] = True
        print("PASS guest Xfce: shell, apps, save, resize, retained viewer and graceful logout", flush=True)
    finally:
        with cleanup.step("collect guest log"):
            report["log"] = command("test ! -f " + shlex.quote(log) + " || cat " + shlex.quote(log))
        with cleanup.step("collect guest process snapshot"):
            processes = command("ps -A -o PID,PPID,NAME,WCHAN")
            report["processes"] = [line for line in processes.splitlines()
                if any(name in line for name in ("guest", "xfce", "xfwm", "xfdesktop", "dbus", "mousepad"))]
        cleanup.stop_sessions(client)
        if display:
            cleanup.display(client, display)
        if owns_directory:
            with cleanup.step("remove guest desktop files"):
                command(shlex.join([runner, "--store", args.store, "--", "/bin/rm", "-rf", "--", directory]))
        with cleanup.step("release staged launcher"):
            staged.close()
        with cleanup.step("close console"):
            client.call("console.close", {"sessionId": console})
        cleanup.write(args.build / ("desktop.json"))


if __name__ == "__main__":
    main()
