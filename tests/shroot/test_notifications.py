#!/usr/bin/env python3
"""Run native no-ptrace notification controls under the selected shell identity."""
import _bootstrap
import argparse
from magicdesk_executor import connect
from shell_workspace import shell_workspace
from pathlib import Path
import shlex
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    args = parser.parse_args()
    client, transport = connect()
    state = client.call("get_state")
    assert state["shell"]["uid"] == 2000, "This control requires the already selected shell UID 2000"
    tag = uuid.uuid4().hex

    report = {"id": tag, "app": state["app"], "device": state["device"],
              "uid": state["shell"]["uid"], "productionAdapter": False, "checks": [], "passed": False}

    with shell_workspace(client, report, "notifications", args.build / ("notification-results-" + tag + ".json")) as (console, directory):
        def command(value):
            result = client.call("console.execute", {"sessionId": console, "command": value})
            assert result["exitCode"] == 0, result
            return result["output"]

        report["kernel"] = command("uname -a")
        for name in ("md-notification-test", "md-notification-lifecycle-test"):
            target = directory + "/" + name
            receipt = transport.upload(client, str(args.build / "bundle" / name), target)
            command("chmod 700 " + shlex.quote(target))
            # EVENT_WAIT: each native fixture has descriptor deadlines; this outer
            # command bound cancels an unexpected fixture hang, not a readiness wait.
            output = command("timeout 45 " + shlex.quote(target))
            report["checks"].append({"fixture": name, "upload": receipt, "output": output})
            print(output, end="", flush=True)
        report["passed"] = True


if __name__ == "__main__":
    main()
