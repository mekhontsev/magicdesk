# Linux Integration in the Android App

Use the installed APK for the installer checks. For automated checks, start
from the repository root with the [device test prerequisites](README.md#device-checks).
Use disposable environments and run one workflow at a time.

## Installer Acceptance

A disposable-library recipe test is not end-to-end installer acceptance. Before
a release, also exercise the ordinary user path with the packaged APK:

1. Follow [Install Linux](../../docs/getting-started.md#install-linux-with-shroot)
   through the wizard or [start the installer from the console](../../docs/getting-started.md#install-from-the-console).
   Record whether the environment belongs to User or Shell.
2. Use the default environment library, without a test-only
   `SHROOT_LIBRARY` override or staged helper bundle.
3. Exercise interactive configuration, DNS repair/cancellation before image
   work, and package-setup retry in the same environment after a resolver
   failure. Use a new independent environment name and retain an incompatible
   cached image to verify format-aware import without deleting existing stores.
4. Refresh Apps, find the installed application and whole-desktop entries in
   Start, and launch them without manually creating shortcuts.
5. Verify the selected protocol, usable content/input and applicable audio/GPU
   services. Close and relaunch through the same discovered entry.
6. Exercise `--resume` without replacing user data or silently changing DNS.

Custom-library tests remain useful for isolation. Their entries are not
automatically registered in the Android default-library catalog. Test
`--gui apps` and a whole-desktop profile separately; installing application
packages does not verify a desktop-session launcher.

## Named Environment Workflows

Use a debug APK with the Shell service running as UID 2000. Close Desktop
and choose a fresh alphanumeric tag of at most 32 characters. The following
command installs Debian and Alpine in the Shell catalog:

```sh
python3 tests/shroot/test_environment_workflows.py --tag NAME --stage all
```

The test checks package installation, account login, concurrent cancellable operations,
authenticated file import/export and cleanup, then two simultaneous editors
on each protocol in turn (X11, then Wayland). It verifies keyboard input,
bidirectional clipboard and saved-file readback.
Backup checks remove the original instances, restore new storage identities and
relaunch graphical clients against the restored files.

The fixture uses a virtual display without Desktop and retains its two named
environments and archives for inspection. `--stage prepare|accounts|files|graphics|backup`
can run a focused phase against the same tag. `--dns system` is the default;
an explicit address opts into that resolver for the test stores when Android's
network uses Private DNS or a VPN. `--apk PATH` installs through the normal MCP
update protocol; `--lease ID` reuses an existing wake lease without releasing it.
Reports and screenshots live under `build/environment-workflow-*` and
`build/check-*`. No Termux executor, Android root or HOME lease is required.

The file phase invokes debug-only `GuestFilesInstrumentation` with an exact
store. It exercises production shell admission, the selected-guest static helper,
Android import, independent guest read, SCM_RIGHTS export and owner-loss cleanup,
without creating a graphical session.

### Catalog and Recovery

Use a Shroot test build containing the static ARM64 `client-guest` to check
the APK catalog without installing a distribution. Run one executor at a time:

```sh
python3 tests/shroot/test_magicdesk_library.py SHROOT_BUILD --executor app --output build/catalog-app
python3 tests/shroot/test_magicdesk_library.py SHROOT_BUILD --executor shell --output build/catalog-shell
```

By default this uses the configured local MagicDesk MCP server. Append
`--remote PROFILE` for a [paired phone](../../docs/remote-mcp.md).
Add `--keep-awake` to hold an unlocked phone for the duration of this test.
Leave it off when the controller already owns the wake lease.
The selected console owns the transfer and temporary library. The test
checks the operation UID, resolver, backup and restore, and cancellation of
one launch while its peer stays alive. If a launch cannot be accounted for,
the workspace is retained; inspect `result.json` before retrying.

`python3 tests/shroot/test_environment_catalog.py --names NAME1 NAME2` uses
prepared Shell environments with Python 3 and Mousepad. It checks independent
catalog identities, rendered X11/Wayland windows, shared terminal ownership
and exact CLI/MCP stop without cancelling a peer. It removes its temporary
desktop entries and releases the virtual display and graphical sessions.

`python3 tests/shroot/test_environment_recovery.py --archive PATH --cancel`
interrupts one Shell restore in a private library without stopping MagicDesk.
Supply an absolute Shell path to an existing Shroot backup containing
`/bin/sh` and `/etc/os-release`, large enough to observe import before
publication. The archive is read-only. Use `--kill-app` instead of `--cancel`
only on an idle device to test actual app-process death and launcher recovery.
Both paths check helper termination, an unchanged default catalog, pruning
and a successful retry. Reports are `build/environment-catalog.json` and
`build/environment-recovery.json`.

## Shared Folders Between Capsules

Use two fresh debug installations, not an installed user environment. Prepare an
ARM64 rootfs tar with a root account whose home is `/root`, an empty
`/root/Projects`, `/tmp` and Shroot's static `/bin/client-guest` test fixture.
Build and install both the debug APK and its instrumentation APK from each
invocation before building the other (output names are shared):

```sh
./gradlew :guest-template:assembleDebug :guest-template:assembleDebugAndroidTest \
  -PmagicDeskFolderRootfs=/absolute/path/to/fixture.tar
./gradlew :guest-template:assembleDebug :guest-template:assembleDebugAndroidTest \
  -PmagicDeskFolderRootfs=/absolute/path/to/fixture.tar -PmagicDeskFolderPeer
```

In the Android Shell, set `source=io.github.mekhontsev.magicdesk.guesttemplate`
and `runner=io.github.mekhontsev.magicdesk.documents.FolderInstrumentation`.
The source fixture alone can check the native device provider:

```sh
am instrument -w -e devices true "$source.test/$runner"
```

Require `PASS device set`. This uses real Android socket admission and JNI
descriptor passing with two character devices. It checks an empty initial
set, hotplug, replacement at the same name, denied opens and shutdown.
For USB hardware, use **USB devices** in both MagicDesk and a capsule.
Check Android consent independently for each APK. Switch from all authorized
devices to one model and back, reopening the dialog to check that only the
chosen option persists. Run Shroot's `usb_guest --probe` with an authorized
test device in a terminal and a graphical launch. Disable sharing and start
a second session: only the older session should retain its provider. Check
hotplug and reauthorization while another device remains attached.

On a fresh source fixture, test **Phone storage** with the package's Android
all-files permission disabled. Repeat with the permission enabled for this
fixture only, then revoke it. Both phases check the two access modes and
disconnect, without editing files in shared storage:

```sh
am instrument -w -e storage denied "$source.test/$runner"
am instrument -w -e storage granted "$source.test/$runner"
```

Run each phase separately and require `PASS`:

```sh
am instrument -w -e publication receive "$source.peer.test/$runner"
am instrument -w -e publication mount "$source.peer.test/$runner"
am instrument -w -e publication revoke "$source.test/$runner"
am instrument -w -e publication revoked "$source.peer.test/$runner"
```

The recipient starts the publisher and persists a tree grant while both are
running. Android force-stops the target after instrumentation; verify the
published root is available again in the Android file picker before **mount**.
That phase starts the recipient's Linux client with two views of the same
folder, checks writes, a read-only mount and unmount, then exercises the FUSE
protocol. The last two phases verify write visibility, denial of old IDs on
republication and loss of the recipient's persisted permission. The grant
handoff is automated; the picker consent UI is a separate manual check.

Device coverage: both APKs passed these phases on Android 16 (API 36,
NX809J, ARM64 Linux 6.12.23, 4 KiB pages) with Shroot `140d033ce59d`.
The shared file session also passed create, write, read and delete under
UID 2000. This does not qualify the MagicDesk User/Shell menu and service
handoff end to end, or establish behavior on Android 14.
