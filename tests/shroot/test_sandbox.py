#!/usr/bin/env python3
"""Record native and guest sandbox boundaries, including expected incompatibilities."""
import _bootstrap
import argparse
from magicdesk_executor import connect
from shell_workspace import shell_workspace
from pathlib import Path
import shlex
import tarfile
import tempfile
from fixture_cleanup import ReportedCleanup
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("--runtime", required=True)
    parser.add_argument("--store", required=True, help="Prepared disposable glibc test store")
    args = parser.parse_args()
    client, transport = connect()
    state = client.call("get_state")
    assert state["shell"]["uid"] == 2000, "Requires the already selected shell UID 2000"
    tag = uuid.uuid4().hex

    report = {"id": tag, "app": state["app"], "device": state["device"],
              "runtime": args.runtime, "store": args.store, "uid": 2000,
              "observationsComplete": False, "sandboxSupportEstablished": False, "checks": []}

    with shell_workspace(client, report, "sandbox", args.build / ("sandbox-results-" + tag + ".json")) as (console, directory):
        def command(value):
            result = client.call("console.execute", {"sessionId": console, "command": value})
            report["checks"].append({"command": value, **result})
            assert result["exitCode"] == 0, result
            return result["output"]

        runner = shlex.join([args.runtime + "/libshroot_guest_run.so", "--store", args.store, "--"])
        report["kernel"] = command("uname -a")
        report["runtimeHashes"] = command("sha256sum " + shlex.join([
            args.runtime + "/libshroot_guest_" + name + ".so" for name in ["run", "supervisor", "bootstrap", "service"]]))
        binary = directory + "/md-sandbox-native-test"
        report["nativeUpload"] = transport.upload(client, str(args.build / "bundle/md-sandbox-native-test"), binary)
        command("chmod 700 " + shlex.quote(binary))
        command("mkdir " + shlex.quote(directory + "/empty"))
        command(shlex.join([args.runtime + "/libshroot_guest_service.so", "--import",
                            directory + "/empty", directory + "/rpc-store"]))
        # EVENT_WAIT: native tests await pidfds and service readiness. This outer
        # failure deadline bounds an unexpected hang, not successful readiness.
        native = command(shlex.join(["timeout", "45", binary,
                                     args.runtime + "/libshroot_guest_service.so", directory + "/rpc-store"]))
        print(native, end="", flush=True)
        guest_dir = "/tmp/md-sandbox-" + tag
        with tempfile.TemporaryDirectory(prefix="md-sandbox-") as scratch:
            archive = Path(scratch) / "fixture.tar"
            with tarfile.open(archive, "w") as output:
                output.add(args.build / "md-sandbox-guest-fixture", arcname="fixture", recursive=False)
            report["guestUpload"] = transport.upload(client, str(archive), directory + "/fixture.tar")
        command(runner + " /bin/mkdir -m 700 -- " + shlex.quote(guest_dir))
        try:
            command(runner + " /bin/tar -xf - -C " + shlex.quote(guest_dir) + " < " + shlex.quote(directory + "/fixture.tar"))
            guest = command("timeout 45 " + runner + " " + shlex.quote(guest_dir + "/fixture"))
            print(guest, end="", flush=True)
        finally:
            with ReportedCleanup(report).step("remove guest fixture"):
                command(runner + " /bin/rm -rf -- " + shlex.quote(guest_dir))
        report["observationsComplete"] = True


if __name__ == "__main__":
    main()
