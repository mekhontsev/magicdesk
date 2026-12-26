# Shroot Integration Tests

These tests cover Android execution, APK packaging, command delegation and
graphical sessions. See [APK workflows](recipe-workflows.md) for installation,
named environments, recovery and shared folders between Linux Capsules.
[ShrootKit](https://github.com/mekhontsev/shrootkit) supplies the recipes.

## Local checks

Run the integration checks used by CI from the MagicDesk repository root:

```sh
python3 scripts/tests/test_command_shroot.py
PYTHONPATH=tests/shroot python3 -m unittest discover -s tests/shroot/unit
PYTHONPATH=tests/shroot python3 -m unittest discover -s tests/shroot -p 'test_*fixture*.py'
```

With a local Alpine minirootfs archive and `shroot` on PATH, run
`python3 tests/shroot/test_prepared_chroot.py --rootfs PATH` to check argument
passing, identity, working directory and exit status in a disposable guest.
This does not perform Android host mounts or require root.

## Device checks

The device drivers use the existing MagicDesk MCP configuration. For command
delegation options, run `python3 tests/shroot/test_command_access.py --help`.

To check host programs on an installed development APK, build the static
ARM64 fixture in a [Shroot test build](https://github.com/mekhontsev/shroot/blob/develop/tests/README.md)
and run from the MagicDesk checkout:

```sh
cmake --build "$SHROOT_BUILD" --target client-guest
python3 tests/shroot/test_host_programs.py "$SHROOT_BUILD/client-guest"
```

Set `SHROOT_BUILD` to the configured test build directory. The driver uses
User and Shell in sequence, or pass `--backend app` or `--backend shell`
to select one. It uploads the fixture to a private temporary directory and
checks ordinary launches, child execution, explicit modes, arguments,
identity and execute permissions. It needs no distribution or Desktop.

For a standalone host probe or a component linked with the changed code,
[upload just that binary](../../docs/automation.md#file-transfers-and-updates)
and run `shroot exec --host=direct ./probe` with its fixture arguments in
the target console. This tests the uploaded build under the actual host UID
without supervising it. It does not update the APK's runtime.

For packaged runtime checks, the Android adapter runs the
[Shroot tests](https://github.com/mekhontsev/shroot/blob/develop/tests/README.md)
under the selected identity.

`SHROOT_SOURCE` optionally selects a separate native checkout for the drivers;
otherwise they use the working tree at `native/shroot`. Gradle builds from
`native/shroot`. For the app executor, build and install a matching debug
APK with guest fixtures. The driver verifies helper hashes before execution.

```sh
./gradlew :app:assembleDebug -PMAGICDESK_GUEST_FIXTURES=true
```

After [installing the debug APK](../../docs/automation.md#file-transfers-and-updates),
run the selected checks:

```sh
export PYTHONPATH="$PWD/tests/shroot"
export SHROOT_TEST_ADAPTER=magicdesk_executor
export SHROOT_TEST_EXECUTOR=app  # or shell
python3 native/shroot/tests/test_resources.py app/build/shroot --case fs-results --kernel-profile linux-5.15
python3 native/shroot/tests/test_resources.py app/build/shroot --case supervisor-state
```

`app` executes in MagicDesk's actual Zygote identity. `shell` verifies UID 2000
and the shell SELinux domain. Neither falls back to the other. Local native
tests keep the caller's identity and need no MCP or APK.
The [kernel profiles](https://github.com/mekhontsev/shroot/blob/develop/tests/README.md#kernel-profiles)
retain Android's real SELinux and inherited seccomp policies. Run each
executor separately; an on-device profile is not a boot of that kernel.

For a [paired phone](../../docs/remote-mcp.md), `fixture_app.py --remote PROFILE`
uses the App console to transfer files under its own UID. To collect a retained
receipt after a disconnect, supply the original launch ID and an empty local
output directory. This does not start another fixture or update the APK:

```sh
python3 tests/shroot/fixture_app.py --remote "$PROFILE" --observe-run "$RUN_ID" --output "$OUTPUT"
```

Keep test stores disposable and retain exact launch IDs through completion and
cleanup. A transport timeout does not authorize replay. Close an active Desktop
through its normal cleanup before replacing an APK. Graphical tests require
the selected graphics services; a headless browser pass does not verify Android
presentation, input or audio.
