# Shroot Integration Tests

MagicDesk owns Android execution transports, APK packaging, installer integration,
command delegation and graphical workflows. ShrootKit owns the recipes.
Native engine assertions, guest payloads and the local executor live in
the [Shroot tests](https://github.com/mekhontsev/shroot/blob/develop/tests/README.md).
These drivers import them rather than maintaining a second copy.

Recipe-specific probes live here with their drivers. See [installer and environment workflows](recipe-workflows.md)
for APK acceptance, and [compositor package adaptation](compositor-adaptation.md)
for the KWin and Weston experiments.

Run application drivers from this repository:

```sh
python tests/shroot/test_command_access.py --help
python tests/shroot/test_k3s_boot.py --help
PYTHONPATH=tests/shroot python -m unittest discover -s tests/shroot/unit
PYTHONPATH=tests/shroot python tests/shroot/test_boot_helpers.py
python scripts/tests/test_command_shroot.py
```

With a local Alpine minirootfs archive, `python tests/shroot/test_prepared_chroot.py
--rootfs PATH` checks argument passing, identity, working directory and exit
status in a disposable guest. It does not perform Android host mounts or require root.

`SHROOT_SOURCE` optionally selects a separate native checkout for the drivers;
otherwise they use the working tree at `native/shroot`. Gradle builds from
`native/shroot`. Build and package the same runtime when testing
the app executor. The debug fixture APK verifies helper hashes before execution.
The tests read the existing MCP configuration; they do not create a new server.

Shared engine drivers can use the same adapter:

```sh
export PYTHONPATH="$PWD/tests/shroot"
export SHROOT_TEST_ADAPTER=magicdesk_executor
export SHROOT_TEST_EXECUTOR=app  # or shell
python native/shroot/tests/test_resources.py app/build/shroot --case fs-results --kernel-profile linux-5.15
python native/shroot/tests/test_resources.py app/build/shroot --case supervisor-state
```

`app` executes in MagicDesk's actual Zygote identity. `shell` verifies UID 2000
and the shell SELinux domain. Neither falls back to the other. Local native
tests keep the caller's identity and need no MCP or APK.
The [kernel profiles](https://github.com/mekhontsev/shroot/blob/develop/tests/README.md#kernel-profiles)
retain Android's real SELinux and inherited seccomp policies. Run each
executor separately; an on-device profile is not a boot of that kernel.

Keep test stores disposable and retain exact launch IDs through completion and
cleanup. A transport timeout does not authorize replay. Close an active Desktop
through its normal cleanup before replacing an APK. Graphical tests require
the selected graphics services; a headless browser pass does not verify Android
presentation, input or audio.

For a retained Plasma session, measure the same supervisor before opening
Flatpak Chromium and during playback:

```sh
python tests/shroot/benchmark_browser.py --desktop-session SESSION/session.json \
  --idle-seconds 20 --seconds 25 --rounds 1 \
  --video sample.webm --output build/plasma-video
```

The benchmark uses the retained session's launch mode. To compare Base and Lazy
on a graphical desktop, start one desktop with `--entry base` and one with
`--entry lazy`, and run the same workload on each. Use `--url` instead of
`--video` for a live player. The pre-browser interval
includes any desktop startup work still in progress. CPU percentages use one
core as 100%. `supervisorPercent` measures the main thread; `processPercent`
uses the kernel's whole-process counter, including workers that exited during
the interval. Neither includes guest processes. The per-thread breakdown lists
only threads present at both endpoints. JSON also records CPU frequencies,
frame counts and input timing.
Add `--profile` for separate simpleperf recordings of each requested interval.
The `-supervisor.txt` reports distinguish inclusive and self cost on the main
thread; the other text reports show self cost across the process's threads.
Do not use profiled runs as the timing baseline.
Use `--wait-timeline` instead to record cumulative CPU milliseconds, context
switches and delivered `wait4` statuses for the supervisor TID every 500 ms.
Difference consecutive CSV rows using their actual elapsed times; an empty wait
is not a delivered status. Recording requires host tracepoint access.
Use `--wait-profile` to distinguish empty, successful and failed waits by
their return value and supervisor call site in a bounded simpleperf recording.
Use `--session-stops` to attribute traced scheduler stops across the Shroot
process tree, including init, desktop services, audio and browser workers.
The recording includes new descendants and is capped at 20 MiB. A stop is not
a syscall count or a CPU sample; use ordinary playback for timing.
