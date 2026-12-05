#!/usr/bin/env python3
"""One graphical contract for an explicitly prepared glibc or musl store."""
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
    parser.add_argument("--runtime", required=True, help="Staged native bundle directory, not an APK replacement")
    parser.add_argument("--installed", action="store_true", help="Use the installed APK's guest CLI instead of staged executables")
    parser.add_argument("--software", action="store_true", help="Select the distribution's software renderer explicitly")
    parser.add_argument("--environment", action="append", default=[], metavar="NAME=VALUE",
                        help="Explicit guest-client environment for driver controls")
    parser.add_argument("--keyboard-directory", required=True)
    parser.add_argument("--protocol", choices=["x11", "wayland"], required=True)
    parser.add_argument("--recipes", type=Path, required=True)
    parser.add_argument("--trace", help="Optional native test observer executable")
    args = parser.parse_args()
    for value in args.environment:
        name, separator, _ = value.partition("=")
        if not separator or not name.isascii() or not name.isidentifier() or "\0" in value:
            parser.error("--environment requires NAME=VALUE with a shell variable name")
    transport = load_transport()
    config = tomllib.loads((Path.home() / ".codex/config.toml").read_text())["mcp_servers"]["magicdesk"]
    client = transport.Client(config["url"], config["http_headers"]["Authorization"].removeprefix("Bearer "))
    state = client.call("get_state")
    assert state["shell"]["uid"] == 2000 and state["readiness"]["interactive"]
    assert not state["readiness"]["deviceLocked"] and not state["readiness"]["keyguardLocked"]
    tag = uuid.uuid4().hex
    result = {"id": tag, "store": args.store, "protocol": args.protocol,
              "software": args.software, "environment": args.environment,
              "app": state["app"], "passed": False}
    console = client.call("console.open", {"directory": "/data/local/tmp"})["sessionId"]
    display = None
    cleanup = FixtureCleanup(result)
    staged = ExitStack()
    tools = None
    log = args.runtime + "/gui-" + tag + ".log"
    receipt = log + ".exit"
    document = "/tmp/userspace-" + tag + ".txt"
    owns_document = False
    runner = "shroot" if args.installed else args.runtime + "/libshroot_guest_run.so"

    def command(value):
        response = client.call("console.execute", {"sessionId": console, "command": value})
        assert response["exitCode"] == 0, response
        return response["output"]

    def guest(value):
        return command(shlex.join(["timeout", "60", runner,
            "--store", args.store, "--home", "/home/shell", "--", "/bin/sh", "-c", value]))

    def wait(condition, **selection):
        # EVENT_WAIT: native catalog/Android host event; timeout fails this workflow.
        response = client.call("wait_for_state", {"condition": condition, "timeoutMillis": 20000, **selection})
        assert response.get("matched"), response
        return response

    try:
        result["identity"] = guest("id; cat /etc/os-release; getent passwd 2000")
        assert "uid=2000" in result["identity"]
        guest("set -C; printf 'seed\\n' > " + document)
        owns_document = True
        if not args.installed:
            tools = staged.enter_context(native_recipe_tools(command, cleanup, args.runtime))
        display = client.call("create_display", {"type": "virtual", "width": 1000, "height": 700, "densityDpi": 160})
        session = cleanup.start_session(client, {"protocol": args.protocol, "backend": "shell", "connection": "routed",
            "name": "Userspace " + tag, "keyboardDirectory": args.keyboard_directory})
        info = wait("graphics_ready", sessionId=session)["session"]
        assert info["executorUid"] == 2000 and info["serverUid"] not in (0, 2000)
        result["serverUid"] = info["serverUid"]
        prefix = "export LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe; " if args.software else ""
        if args.environment:
            prefix += "export " + shlex.join(args.environment) + "; "
        recipe = subprocess.check_output(["java", "-cp", str(args.recipes),
            "io.github.mekhontsev.magicdesk.GraphicalRecipe", "routed", args.protocol,
            args.store, "/home/shell", prefix + "/usr/bin/mousepad " + document], text=True, timeout=20)
        script = ("{ " + recipe_command(recipe, tools,
            prefix=["timeout", "180", *([args.trace] if args.trace else [])])
            + "; r=$?; printf '%s\\n' \"$r\" > " + shlex.quote(receipt)
            + "; } > " + shlex.quote(log) + " 2>&1")
        client.call("graphics.execute", {"sessionId": session, "command": script})
        mapped = wait("graphics_window_present", sessionId=session, parentWindowId=0)["session"]
        windows = [w for w in mapped["windows"] if w["mapped"] and not w["parentWindowId"]]
        assert len(windows) == 1 and Path(document).name in windows[0]["title"], windows
        window = windows[0]["windowId"]
        client.call("graphics.open_window", {"sessionId": session, "windowId": window,
            "placement": "display", "displayId": display["id"], "uniqueId": display["uniqueId"]})
        hosts = wait("graphics_host_attached", sessionId=session, windowId=window, displayId=display["id"])["matchingHosts"]
        assert len(hosts) == 1 and not hosts[0]["managed"]
        task = hosts[0]["taskId"]
        wait("task_focused", taskId=task, displayId=display["id"])
        wait("app_ready", taskId=task, displayId=display["id"])
        for keys in [["CTRL_LEFT", "A"], ["M"], ["U"], ["S"], ["L"], ["ENTER"], ["CTRL_LEFT", "S"]]:
            client.call("input.key_chord", {"displayId": display["id"], "keys": keys})
        capture = client.call_result("capture_screenshot", {"taskId": task})
        png = base64.b64decode(next(c["data"] for c in capture["content"] if c["type"] == "image"), validate=True)
        picture = args.build / ("userspace-" + tag + ".png")
        picture.write_bytes(png)
        rgb = subprocess.check_output(["magick", "png:-", "-depth", "8", "rgb:-"], input=png, timeout=20)
        assert len(set(zip(rgb[::3], rgb[1::3], rgb[2::3]))) > 100
        result["capture"] = picture.name
        result["saved"] = guest("cat " + document)
        assert result["saved"] == "musl\n", result
        client.call("graphics.close_window", {"sessionId": session, "windowId": window})
        wait("graphics_window_absent", sessionId=session, windowId=window)
        result["exit"] = command("timeout 25 " + shlex.quote(args.runtime + "/md-await-exit") + " " + shlex.quote(receipt))
        final = client.call("get_state")
        assert final["homeLease"] == state["homeLease"] and final["workspaces"] == state["workspaces"]
        result["passed"] = True
        print("PASS stock userspace: real pixels, keyboard editing, saved file, zero process exit", flush=True)
    finally:
        with cleanup.step("collect guest log"):
            result["log"] = command("test ! -f " + shlex.quote(log) + " || cat " + shlex.quote(log))
        cleanup.stop_sessions(client)
        if display:
            cleanup.display(client, display)
        if owns_document:
            with cleanup.step("remove guest document"):
                guest("rm -f " + document)
        with cleanup.step("release staged launcher"):
            staged.close()
        with cleanup.step("close console"):
            client.call("console.close", {"sessionId": console})
        cleanup.write(args.build / (args.protocol + "-userspace.json"))


if __name__ == "__main__":
    main()
