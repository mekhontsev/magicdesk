#!/usr/bin/env python3
"""Check external domain/identity contracts, not browser compatibility."""
import _bootstrap
import argparse
from magicdesk_executor import connect
from shell_workspace import shell_workspace
import hashlib
import json
from pathlib import Path
import shlex
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--fixture", choices=("domain", "suid-context", "identity"), default="domain")
    parser.add_argument("--suid-main", action="store_true")
    args = parser.parse_args()
    assert 1 <= args.repeat <= 100
    assert not args.suid_main or args.fixture == "suid-context"
    client, transport = connect()
    state = client.call("get_state")
    assert state["shell"]["uid"] == 2000
    tag = uuid.uuid4().hex

    binary = args.build / ("md-browser-identity" if args.fixture == "identity"
                           else "md-" + args.fixture + "-test")
    report = {"id": tag, "app": state["app"], "device": state["device"],
              "fixture": args.fixture, "suidMain": args.suid_main,
              "sha256": hashlib.sha256(binary.read_bytes()).hexdigest(), "completed": False,
              "sandboxSupportEstablished": False, "consoleClosed": False, "commands": []}
    if args.fixture == "suid-context":
        report["sources"] = json.loads((args.build / "suid-source.json").read_text())

    with shell_workspace(client, report, args.fixture, args.build / (args.fixture + "-results-" + tag + ".json")) as (console, directory):
        def command(value):
            result = client.call("console.execute", {"sessionId": console, "command": value})
            report["commands"].append({"command": value, **result})
            assert result["exitCode"] == 0, result
            return result

        report["identity"] = command("id")["output"]
        report["kernel"] = command("uname -a")["output"]
        target = directory + "/" + binary.name
        transport.upload(client, str(binary), target)
        command("chmod 700 " + shlex.quote(target))
        for i in range(args.repeat):
            test_root = directory + "/run-" + str(i)
            command("mkdir " + shlex.quote(test_root))
            # EVENT_WAIT: owned fixture completion; deadline is cancellation, not success.
            result = command("timeout -k 3 30 " + shlex.quote(target)
                             + (" " + shlex.quote(test_root) if args.fixture != "identity" else "")
                             + (" --main" if args.suid_main else ""))
            expected = {"domain": "PASS domain fixture;", "suid-context": "PASS suid context:",
                        "identity": "PASS external identity contract;"}[args.fixture]
            assert expected in result["output"]
            print(result["output"], end="", flush=True)
        report["completed"] = True


if __name__ == "__main__":
    main()
