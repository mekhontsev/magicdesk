#!/usr/bin/env python3
"""Observe native isolation capabilities under shell, without changing Android policy."""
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
    assert state["shell"]["uid"] == 2000
    tag = uuid.uuid4().hex

    report = {"id": tag, "app": state["app"], "device": state["device"],
              "observationsComplete": False, "sandboxSupportEstablished": False,
              "consoleClosed": False, "commands": []}

    with shell_workspace(client, report, "isolation", args.build / ("isolation-results-" + tag + ".json")) as (console, directory):
        def command(value, check=True):
            result = client.call("console.execute", {"sessionId": console, "command": value})
            report["commands"].append({"command": value, **result})
            if check:
                assert result["exitCode"] == 0, result
            return result

        report["identity"] = command("id")["output"]
        report["kernel"] = command("uname -a")["output"]
        # Configuration is corroboration, not a substitute for actual syscalls.
        report["kernelConfig"] = command("zcat /proc/config.gz", check=False)
        target = directory + "/md-isolation-test"
        report["upload"] = transport.upload(client, str(args.build / "md-isolation-test"), target)
        command("chmod 700 " + shlex.quote(target))
        # EVENT_WAIT: exact child completion; timeout fails the observation.
        result = command("timeout -k 3 30 " + shlex.quote(target))
        print(result["output"], end="", flush=True)
        report["observationsComplete"] = True


if __name__ == "__main__":
    main()
