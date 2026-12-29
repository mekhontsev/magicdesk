"""Check the same ELF contract for freshly built and supplied Venus runtimes."""
import re
import subprocess
import sys
from pathlib import Path


ICD = "libmagicdesk_venus_icd.so"
PROBE = "libmagicdesk_venus_probe.so"
SERVERS = {"libmagicdesk_venus_server.so", "libvirgl_render_server.so"}
LIBRARIES = {"libepoxy.so", "libvirglrenderer.so"}
ANDROID = LIBRARIES | {"libc.so", "libdl.so", "liblog.so", "libm.so", "libnativewindow.so", "libvulkan.so"}


def verify(path):
    elf = subprocess.check_output(["llvm-readelf", "-WhldV", path], text=True)
    needed = set(re.findall(r"\(NEEDED\).*?\[(.*?)\]", elf))
    loads = re.findall(r"^\s*LOAD\s+.*\s(0x[0-9a-f]+)$", elf, re.M)
    if not re.search(r"Machine:\s+AArch64", elf) or not re.search(r"Type:\s+DYN", elf):
        sys.exit(f"{path}: expected an ARM64 shared object or PIE")
    if not loads or any(int(a, 16) < 16384 for a in loads):
        sys.exit(f"{path}: incompatible with 16 KiB pages")
    if (path.name in SERVERS) != ("/system/bin/linker64" in elf):
        sys.exit(f"{path}: incorrect executable interpreter")
    for rpath in re.findall(r"\(R(?:UN)?PATH\).*?\[(.*?)\]", elf):
        if rpath != "$ORIGIN":
            sys.exit(f"{path}: unexpected library search path {rpath}")
    if path.name == ICD:
        versions = re.findall(r"Name: GLIBC_(\d+)\.(\d+)", elf)
        if not versions or max((int(a), int(b)) for a, b in versions) > (2, 27):
            sys.exit(f"{path}: expected the guest glibc ABI through 2.27")
        if not {"libc.so.6", "libxcb.so.1", "libwayland-client.so.0"} <= needed or needed & (
                ANDROID | {"libzstd.so.1", "libudev.so.1"}):
            sys.exit(f"{path}: unexpected guest dependencies: {sorted(needed)}")
    elif path.name == PROBE:
        if needed:
            sys.exit(f"{path}: the guest probe must resolve symbols in the guest")
    elif "libc.so" not in needed or needed - ANDROID:
        sys.exit(f"{path}: unexpected Android dependencies: {sorted(needed)}")


if __name__ == "__main__":
    root = Path(sys.argv[1])
    expected = SERVERS | LIBRARIES | {PROBE, ICD}
    difference = expected ^ {file.name for file in root.glob("*.so")}
    if difference:
        sys.exit(f"{root}: missing or unexpected Venus files: {sorted(difference)}")
    for name in sorted(expected):
        verify(root / name)
