"""Check the prepared-chroot example's guest command contract in a disposable Alpine rootfs."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile


ENTRY = Path(__file__).resolve().parents[2] / "scripts/examples/chroot-entry.sh"


def check(rootfs, shroot):
    with tempfile.TemporaryDirectory(prefix="md-chroot-example-") as tmp:
        host = Path(tmp) / "android-bin"
        host.mkdir()
        # Stand in only for Android host operations. Account selection, cwd, su and sh
        # all run in the real guest. No host mounts or persistent library are used.
        for name, body in {"unshare": 'shift; exec "$@"', "chroot": 'shift; exec "$@"',
                           "mount": "exit 0"}.items():
            program = host / name
            program.write_text("#!/bin/sh\n" + body + "\n")
            program.chmod(0o755)
        (host / "sh").symlink_to("/bin/sh")
        android_bin = "/tmp/md-android-bin"
        (host / "entry.sh").write_text(ENTRY.read_text().replace("/system/bin/", android_bin + "/"))
        cli = [shroot, "--library", str(Path(tmp) / "linux")]
        subprocess.run([*cli, "install", str(rootfs.resolve()), "--rootfs", "--name", "guest"],
                       check=True, stdout=subprocess.DEVNULL, timeout=90)
        guest = [*cli, "exec", "guest", "--bind-ro-create", str(host), android_bin,
                 "--env", f"PATH={android_bin}:/usr/bin:/bin:/sbin:/usr/sbin",
                 "--env", "MAGICDESK_CHROOT_ROOTFS=/tmp/prepared",
                 "--env", "DISPLAY=", "--env", "WAYLAND_DISPLAY=", "--"]
        subprocess.run([*guest, "/bin/sh", "-ec", "mkdir -p /tmp/prepared/bin; ln -s /bin/sh /tmp/prepared/bin/sh"],
                       check=True, timeout=10)
        errors = []
        args = ["", "white space", "quote'and\"", "-x", "semi;colon", "ends\n\n"]
        for user, uid in (("root", "0"), ("nobody", "65534")):
            entry = [*guest, "/bin/sh", android_bin + "/entry.sh", "--user", user, "--work-dir"]
            command = ["/bin/sh", "-c", 'printf "%s\\000" "$(id -u)" "$USER" "$LOGNAME" "$PWD" "$@"; exit 7',
                       "fixture", *args]
            for work in ("/tmp", "/nonexistent-md-chroot-dir"):
                result = subprocess.run([*entry, work, "--", *command], capture_output=True, timeout=10)
                expected = b"".join(os.fsencode(a) + b"\0" for a in (uid, user, user, work, *args))
                ok = ((result.returncode == 7 and result.stdout == expected) if work == "/tmp"
                      else (result.returncode != 0 and not result.stdout))
                if not ok:
                    errors.append((user, work, result.returncode, result.stdout, result.stderr))
        entry = [*guest, "/bin/sh", android_bin + "/entry.sh"]
        for user in ("root", "md-unknown-account"):
            result = subprocess.run([*entry, "--user", user, "--", "/bin/sh", "-c", 'printf "%s:%s" "$PWD" "$HOME"'],
                                    capture_output=True, timeout=10)
            ok = ((result.returncode == 0 and result.stdout == b"/root:/root") if user == "root"
                  else (result.returncode != 0 and not result.stdout))
            if not ok:
                errors.append((user, "default cwd", result.returncode, result.stdout, result.stderr))
        if errors:
            raise AssertionError(errors)
        print("Prepared entry: identity, cwd, argv and exit status passed; invalid cwd/user never execute")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rootfs", required=True, type=Path)
    parser.add_argument("--shroot", default="shroot")
    options = parser.parse_args()
    check(options.rootfs, options.shroot)
