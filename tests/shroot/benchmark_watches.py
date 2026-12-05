#!/usr/bin/env python3
"""Interleaved metadata/spawn measurements with explicit watch ownership."""
import _bootstrap
import argparse
from contextlib import contextmanager
from fixture_cleanup import ReportedCleanup
from magicdesk_executor import connect
from shell_workspace import shell_workspace
import json
from pathlib import Path
import re
import shlex
import statistics
import uuid
from benchmark_cpu import observe_cpu


@contextmanager
def watch_tree(guest, cleanup, path="/bench/tree"):
    target = shlex.quote(path)
    state = guest("if [ -L " + target + " ]; then exit 1; elif [ -d " + target
                  + " ]; then echo borrowed; else mkdir -m 700 -- " + target + " && echo owned; fi").strip()
    if state not in ("owned", "borrowed"):
        raise RuntimeError("No ownership receipt for benchmark tree: " + state)
    cleanup.report["treeOwnership"] = state
    try:
        yield state == "owned"
    finally:
        if state == "owned":
            with cleanup.step("remove benchmark tree"):
                guest("rm -rf -- " + target)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("--store", required=True)
    parser.add_argument("--baseline", required=True)
    parser.add_argument("--current", required=True)
    parser.add_argument("--rounds", type=int, default=5)
    args = parser.parse_args()
    assert args.rounds > 0
    client, transport = connect()
    state = client.call("get_state")
    assert state["shell"]["uid"] == 2000
    tag = uuid.uuid4().hex
    report = {"id": tag, "app": state["app"], "device": state["device"], "store": args.store,
              "baseline": args.baseline, "current": args.current, "samples": [], "profiles": [], "passed": False,
              "timing": "CLOCK_MONOTONIC around workload only; watch setup/draining and launch excluded"}
    output = args.build / ("watch-benchmark-" + tag + ".json")

    def shell(command):
        result = client.call("console.execute", {"sessionId": console, "command": command})
        assert result["exitCode"] == 0, result
        return result["output"]

    def launch(runtime, workload, watch, profile=False):
        return shell(shlex.join(["timeout", "60", runtime + "/libshroot_guest_run.so",
            *(["--statistics"] if profile else []), "--store", args.store, "--",
            binary, workload, watch]))

    def guest(script, stdin=None):
        return shell(shlex.join([args.current + "/libshroot_guest_run.so", "--store", args.store, "--",
                                "/bin/sh", "-c", script]) + (" < " + shlex.quote(stdin) if stdin else ""))

    cleanup = ReportedCleanup(report)
    with shell_workspace(client, report, 'watch-benchmark', output) as (console, remote):
        target = remote + "/workload"
        report["fixture"] = transport.upload(client, args.build / "runtime-workloads", target)
        scratch = "/bench/md-watch-" + tag
        binary = scratch + "/runtime-workloads"
        guest(shlex.join(["mkdir", "-m", "700", "--", scratch]))
        try:
            guest("cat > " + binary + " && chmod 700 " + binary, target)
            with watch_tree(guest, cleanup) as create:
                if create:
                    launch(args.current, "prepare", "none")
                report["powerBefore"] = shell("dumpsys battery")
                report["thermalBefore"] = shell("dumpsys thermalservice")
                cases = [(workload, watch, label, runtime) for workload in ("metadata", "spawn")
                         for watch in ("none", "self", "external")
                         for label, runtime in (("baseline", args.baseline), ("current", args.current))]
                for round_number in range(args.rounds + 1):
                    order = cases if not round_number % 2 else list(reversed(cases))
                    for workload, watch, label, runtime in order:
                        with observe_cpu(shell) as cpu:
                            result = launch(runtime, workload, watch)
                        match = re.search(r"MD_ELAPSED workload=" + workload + " watch=" + watch + r" ns=(\d+)", result)
                        assert match and "MD_WORKLOAD_OK " + workload in result, result
                        sample = {"round": round_number, "warmup": not round_number, "runtime": label,
                                  "workload": workload, "watch": watch, "ns": int(match[1]), "output": result, "cpu": cpu}
                        report["samples"].append(sample)
                        output.write_text(json.dumps(report, indent=2) + "\n")
                        print(f"{round_number} {label} {workload}/{watch}: {int(match[1]) / 1e6:.2f} ms", flush=True)
                for workload, watch, label, runtime in cases:
                    report["profiles"].append({"runtime": label, "workload": workload, "watch": watch,
                                               "output": launch(runtime, workload, watch, True)})
                report["powerAfter"] = shell("dumpsys battery")
                report["thermalAfter"] = shell("dumpsys thermalservice")
                report["mediansMs"] = {"/".join((label, workload, watch)): statistics.median(
                    s["ns"] for s in report["samples"] if not s["warmup"] and s["runtime"] == label
                    and s["workload"] == workload and s["watch"] == watch) / 1e6
                    for workload, watch, label, _ in cases}
                report["passed"] = True
                print(json.dumps(report["mediansMs"], indent=2), flush=True)
        finally:
            with cleanup.step("remove guest benchmark binary"):
                guest(shlex.join(["rm", "-rf", "--", scratch]))


if __name__ == "__main__":
    main()
