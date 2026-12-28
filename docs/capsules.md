# Linux and Native Capsules

A capsule is an Android app with its own UID, private files and terminal.
Each capsule runs one environment. After setup, its terminal works without
MagicDesk, Shizuku or Android root.

| What you want | What to create |
| --- | --- |
| An independent copy of a distribution, with its own packages and Linux users | [Linux Capsule](#create-a-linux-capsule) |
| A private shell for Android ARM64 executables, without a distribution | [Native Capsule](#create-a-native-capsule) |
| An Android icon that opens an app in the **original** environment | [Shortcut or launcher APK](desktop-entries.md#android-launcher-exports) |

- [Choose what starts](#startup) or [send files and text to Linux](#receive-a-share)
- [Back up, move or update a capsule](#data-and-updates)
- [Choose network access](#network-access), [share folders](#shared-folders) or [connect USB devices](#usb-devices)
- [Connect to MagicDesk for graphics, Android windows, audio or automation](#optional-magicdesk-connection)

## Create a Linux Capsule

1. [Install a Linux environment](getting-started.md#install-linux-with-shroot)
   under **User** or **Shell**, or use an existing one. For an environment
   in Termux, [back it up and restore it](shroot.md#android-folders-and-backups)
   in a MagicDesk console first.
2. In MagicDesk, open **Terminal sessions > New session > Shroot environments**.
   Select the environment and choose **Install Linux as an application**.
3. Choose whether to [allow network access](#network-access) and confirm
   installation in Android. Open the new app and approve importing the
   backup. Changes in the capsule do not affect the original distribution.

The Android launcher keeps the environment's chosen name. When the guest's
`os-release` names an installed logo, MagicDesk uses it for the APK,
the environment picker and terminals opened from that picker. The picker can
also show the distribution's own display name. Missing artwork falls back to
the MagicDesk icon. MagicDesk resolves PNG, SVG and compressed SVG artwork
from the guest's icon themes and pixmaps. Reading it does not start Linux.

In the capsule's terminal menu, **Linux settings > Environment defaults** sets the Linux account
and [service startup](shroot.md#systemd-openrc-and-runit) for the next terminal.
These settings belong to the capsule, independently of the source environment
in MagicDesk. They do not change the capsule's Android UID or connection grants.

The phone Control Panel shows **Process limit**. When it is on, Android can
stop child processes in larger Linux workloads. Tap the status (or the warning
when packaging a capsule) for the system setting. Changing it affects all
apps; it is optional and does not prevent low-memory kills. Without Shell,
MagicDesk can show a readable explicit value and open Android's developer
options. **Unknown** means MagicDesk could not determine the effective setting.

## Create a Native Capsule

In **Terminal sessions > New session > Shroot environments**, choose
**Capsules > New Native capsule**. Enter a name unique in this Android
profile, choose whether to [allow network access](#network-access) and
confirm installation. On first launch, choose **New terminal** or
[restore an exported capsule](#data-and-updates).

## Startup

Closing the terminal window retains its session. **End session** stops that
session, and **Stop** in the notification stops the capsule's service and
processes. Android process and battery policies still apply.

**Native Capsules.** **On startup** sets the default for future launches.
**New terminal** selects Native or Native Full for just that session. Both
use the same private `$HOME` and `$PREFIX`, mksh, curl, ssh and dropbearkey.
Run an executable with `./tool`. **Native** uses Shroot's lightweight
[`--host`](shroot.md#native-programs) mode. **Native Full** uses `--host=full`
for programs requiring the full supervisor. The launcher is internal:
there is no bundled `shroot` command on PATH or distribution library.
Use a MagicDesk User or Shell console for ShrootKit.

**Linux Capsules.** A terminal starts by default. Use the distribution's
own command-line tools. Only Linux Capsules offer Android folder mounts,
USB mappings, file sharing, graphical commands and optional MagicDesk
connections. To start a graphical program open **On startup**. Select
**Linux desktop** or **Linux application**, X11 or Wayland, and enter a
command installed in this distribution. For example, use `startxfce4` for
an X11 desktop or `firefox` for an application. The command runs under
the configured Linux account, with the selected service startup policy.
Keep the program in the foreground: the display belongs to this launch.

MagicDesk asks before creating the display. The command stays in the capsule;
only the requested protocol and supported services cross to MagicDesk.
Decline to use a standalone terminal. Permissions for Android windows
(desktop only), temporary web access and automation are never saved.

Opening a running capsule returns to its existing terminal. Use **Open viewer**
in its toolbar to see the display. Return via Android Back, Recents or the
capsule's notification. Closing a viewer does not end the Linux session.
After the session ends, choose **New terminal** or **Run startup command**.
Changing startup settings does not replace a running session.

**Linux settings > Hardware video decoding for Shroot** lets new Linux
sessions use the capsule's own Android decoders when supported. It is
enabled by default and independent of MagicDesk's setting. The distribution
needs the [VA-API driver](graphics.md#video-decoding); an active session
keeps its choice until it ends.

## Receive A Share

Choose **Share** in Android, select an initialized Linux Capsule and confirm the
destination. Use an existing Linux folder such as `~`, `~/Downloads` or
`/home/alice`. The capsule uses its configured account and does not start
a terminal, mount Android folders or publish the destination.

One share accepts up to 64 files with read grants. Text is saved as
`text.txt`, not executed or pasted into a shell. You can rename a single
item. If a name already exists, the copy receives a numbered suffix.
Completed files remain if a later item fails; retry applies only to
the remaining items. For ongoing access use [Shared folders](#shared-folders).

## Data And Updates

The APK contains the runtime and terminal, not the environment's files.
To move your data, export the capsule rather than copying just its APK.

**To move a capsule to another device:**

1. End the session. Choose **Export entire capsule** (under **Backup and transfer**
   for Linux) and select a parent folder. A new subfolder contains the installed signed
   `capsule.apk`, `capsule.json` and exactly one data archive: `native.tar.zst`
   (home and prefix) **or** `linux.tar.zst` (Shroot OCI backup).
2. Copy that folder and install its APK. MagicDesk is not needed on the receiver.
3. On first launch choose **Restore capsule from folder** and select the
   subfolder containing `capsule.json`. Restore only trusted backups. The
   package and type must match and the destination must be uninitialized.
   Restore does not run the imported startup command.

The manifest carries the Native launch mode or the Linux startup command,
account, service startup and network mode. Reconnect folders, ports, USB
devices and MagicDesk services explicitly. Android grants and APK signing
keys are not exported.

**Keep the backup private.** Files in the Linux environment or the Native
home and prefix can include private keys, shell history and saved credentials.
Other Android paths are outside the transfer. Absolute paths embedded by
third-party programs are not rewritten.

**To update the runtime**, open **New session > Shroot environments > Capsules**
in MagicDesk. Select the installed package, review its network permission,
prepare the APK and confirm the update in Android. The original environment
and its executor are not required. MagicDesk needs its local export record,
the same profile and the original signing key. A transfer to another phone
does not transfer that key.

To keep a rollback copy, export the entire capsule before updating. A Linux
Capsule can upgrade its [storage metadata](shroot.md#android-folders-and-backups)
on the next launch.

Exporting the same source identity again also updates the signed package. An
update keeps its label, icon, private store and settings without reimporting.
Package replacement stops that application's processes; stored files remain.
Uninstalling it deletes its Android-private data. Export the capsule before
uninstalling or clearing application data.

**For a Linux-only backup**, end the terminal session, then choose
**Backup and transfer > Export Linux backup** and a destination in Android's document picker. Export and
import use the same OCI archive as the Shroot CLI and preserve guest metadata.
Browsing a published folder does not require waiting for an idle helper to
expire before export. Finish file transfers and close editors first; export
does not revoke publications or close another app's open descriptors.
The exported file can also be loaded with `docker load -i linux-backup.tar.zst`. Both operations
work without MagicDesk; cancellation releases the owned archive process,
streams and private temporary files.

The [Android sandbox](https://source.android.com/docs/security/app-sandbox)
separates capsules. Native and Native Full share one UID and the same
files; switching modes does not change Android permissions. Guest root
does not grant access to another package's private files.

## Network Access

When packaging a capsule, clear **Allow network access** to omit both Android
permissions (`INTERNET` and `ACCESS_LOCAL_NETWORK`). Android then denies direct
IP sockets to the whole application UID, including both Native profiles. To change
this ceiling, update the same signed APK; it keeps the environment. Explicitly
connected services or document providers still act with their own permissions.

In a network-enabled Linux Capsule, choose **Linux settings > Network**.
Native programs use Android networking directly. In MagicDesk, select a
User or Shell environment in **Shroot environments**, then choose **Network**.
**Android network** is the native default. **Network with port forwarding** can
expose a Linux TCP or UDP service: for example, phone port `8080` to Linux port
`80`. Each rule listens on IPv4 loopback unless **Allow connections from other
devices** is selected. Loopback is local to the phone, not private to one app.
Android 17's local-network permission is separate: a forwarding rule does not
grant LAN access. **No external network** selects Shroot's private loopback;
it is a launch policy, not Android permission revocation.

Saving affects new process trees only. An explicitly supplied CLI `--network`
replaces the saved mode and port rules for that launch. Two launches cannot
reserve the same host port and protocol at once.

## USB Devices

On a phone with USB host support, choose **Linux settings > USB devices** from the capsule
menu. Select authorized models or all authorized devices. Clear the
selection to turn sharing off. The capsule saves this choice for future
terminals, graphical startup commands, desktops and services. Restart the
Linux session to change its selection.

Use **Grant access** to authorize a connected device for this capsule.
MagicDesk's own grants do not apply. A matching device becomes visible
in an already enabled session. USB needs neither an internet permission
nor a connection to MagicDesk. Settings and grants are not exported in
Linux backups. See [USB access and limits](shroot.md#usb-devices).

## Shared Folders

In a Linux Capsule, choose **Linux settings > Shared folders** from the terminal menu. In MagicDesk
choose **Terminal sessions > New session > Shroot environments**, select the User or Shell
environment, then **Shared folders**.

**Linux to Android.** Choose **Share Linux folder** and enter an existing
directory, for example `~/Projects` or `/home/alex/Documents`. The optional
Linux user determines permissions and the meaning of `~`. A new share starts
with the environment's default account. Changing that default does not change
the account of a published folder. Leave **Read and
write** unchecked for read-only access. The directory appears in Android's
system file picker under the environment's name. Apps can request individual
files or a subtree through the picker; publishing does not grant every app access.

The provider starts a file helper on demand under the owner's UID. It needs no
open terminal or desktop. It exposes regular files and directories, not symbolic
links, special files, the Linux filesystem root or Android mounts. Rename and
move stay within a publication, never replacing an existing entry. Directories
must be empty to delete. Select a published row and choose **Stop sharing** to
deny future access. Open descriptors can still be used. Publishing the same
path again gives it a new identity; select it again in receiving apps.

**Capsule to capsule.** Share a folder in the first capsule. In the second,
choose **Connect Android folder** and select that folder in the system picker.
Both sides must allow writing for a writable mount. The two apps keep separate
UIDs and neither needs a connection to MagicDesk. A connected tree is not
re-published, even if both capsules share folders.

**Android to Linux.** Choose **Connect Android folder**, select a directory in Android's picker
and choose **Read only** or **Read and write**. Write access is available only
when the provider grants it. Repeat to connect additional folders.

New Linux sessions mount each tree at the path shown, for example
`/mnt/android/Projects`. This is a live view, not an import. The saved choice
survives a restart; it is private to the Android package and selected environment,
and is not part of a Linux backup. A revoked grant makes that mount inaccessible;
it does not prevent the other mounts or Linux from starting. Select the folder
again to renew its grant.
Use `umount '/mnt/android/Projects'` for the current Linux namespace. To stop
mounting a folder in future sessions, select its row in **Shared folders** and
choose **Forget connection**. Neither action deletes provider files. Linux
backups include the original Linux files, not publications or Android grants.

These mounts expose documents, not a POSIX backing store for a distribution.
Provider capabilities determine which edits are possible. Atomic replacement,
recursive deletion through `rmdir`, Unix ownership and executable files are not
provided. A provider returning a non-seekable descriptor may not support random IO.

**Phone storage (`/sdcard`).** For a single folder, prefer **Connect Android
folder**. To use the primary shared storage of the current Android profile,
including Download, select **Phone storage (/sdcard)** and choose **Read only**
or **Read and write**. The setting is off by default and applies to new sessions
of this environment. It mounts the storage directly, without a document provider.

User environments require Android's **All files access** for MagicDesk. Each
Linux Capsule needs its own grant. Android grants the entire app read and write
access, even when the Linux mount is read-only. **Off** removes the mount from
future launches; revoke the app permission separately in Android Settings.
Shell uses the existing command service's access, not an app permission.
Android restrictions on private files still apply.

If the selected storage is unavailable, the launch fails rather than writing to
a local Linux directory under the same name. Restore access or choose **Off**.
The mounted files and permission are not included in Linux backups.

## Optional MagicDesk Connection

To show a graphical program from a Linux Capsule:

1. In the **Linux Capsule**, open **⋮ > Connect to MagicDesk**. Choose **Audio + new X11 display**
   and tap **Connect**. MagicDesk provides the screen, keyboard data and sound.
   No Termux, Shizuku, second Linux installation or managed Desktop is needed.
2. Save work and choose **End session and connect** if a terminal is running.
   For media alone, **Next terminal** keeps the current session unchanged
   and attaches the connection when you start the next terminal. Cancel
   releases the proposed connection. Run your graphical program in the
   connected terminal. No manual
   `DISPLAY` or socket configuration is needed.
3. Use **Open viewer** in the capsule toolbar. It opens the whole desktop
   associated with this connection, not an arbitrary host session. For an
   individual-window session, use its existing MagicDesk window controls.

The consent dialog also offers ready X11/Wayland sessions and **Audio only**.
The new display closes with its connection; a borrowed display remains running.
Existing terminals keep their original environment. The connection grants neither
host shell commands nor arbitrary host file access. X11 clients sharing a display share X11's display authority;
select a separate graphical session for mutually untrusted clients.
The capsule mounts its connection credentials read-only in Linux. The host
does not share its own authorization directory.

**Android apps inside Linux.** Choose a new X11 or Wayland display or
an existing whole desktop, then enable **Request Android windows**.
Start your Linux desktop in the connected terminal. In the focused viewer,
choose **Android Apps** from the Linux menu or run `magicdesk-android` in
that desktop. Confirm the capsule package and Android app before sharing
its window. Only this feature needs the privileged service, not the Linux
desktop. It works independently of web access and MCP.

For Wayland, start the desktop compositor in the capsule. Connecting to a
MagicDesk server does not connect to a compositor running inside another
Linux environment. Open the command from a terminal inside the desktop
so it inherits the compositor's socket.

The [window controls and permissions](graphics.md#android-windows-in-linux)
apply to this connection only. Ending the connected terminal or disconnecting
closes its Android windows. The capsule does not inherit the host's Android
app catalog or file paths. Use [shared folders](#shared-folders) for files.
If the option is missing on a whole desktop, [update the capsule APK](#data-and-updates).

**Disconnect from MagicDesk** revokes the connection's endpoints and accepted
graphics streams. It does not stop Linux or unrelated host clients. Closing the
selected graphics server or losing either Android process also releases the
connection. Linux remains usable without reconnecting. Android document grants
remain separate from audio/graphics permission.

For package updates on **No external network**, select **No audio or display**
and **Temporary web access**. Other network profiles keep their own connectivity.
The new terminal has a private Linux loopback HTTP proxy, also used for HTTPS
tunnels. Package managers that honor `http_proxy` and `https_proxy` can use
public IPv4 mirrors on ports 80 and 443. Local addresses and non-default
network routes are excluded. No Android network permission is added to the
capsule. This is web access for programs in the session, not a package-only
allowlist. Disconnecting closes existing streams as well as new admission.

**Allow authorized MCP clients** is independent of internet, audio and display.
The next terminal uses the guest's `dbus-run-session`; select its session ID
from `linux.list` in MagicDesk. Standard MCP permissions apply to AT-SPI2,
raw D-Bus and guest commands. AT-SPI2 also needs an accessibility bus and a
participating application in that Linux session. On minimal Alpine, install
`dbus at-spi2-core gsettings-desktop-schemas` to start the accessibility bus. Ending the terminal or
disconnecting invalidates its automation handles.

## Implementation Boundary

- `guest-template` owns the generated application's Android lifecycle, private
  data, terminal and optional client connection. It runs native executables;
  the syscall runtime is never loaded into ART.
- `terminal-runtime` contains the shared terminal renderer, input contract,
  PTY framing and caller-owned native relay.
- `connection-runtime` contains Binder endpoint admission and revocable Unix
  stream ownership. Sockets are accepted under the executor's UID, checked and
  transferred as descriptors. Ordinary protocol IO is direct, not a Java proxy.
- `LinuxConnections` owns the grants for audio, graphics, Android windows, temporary web access and MCP.
  `GraphicalConnection` borrows an existing protocol server, not its executor,
  display, viewer or command authorization.
- The standalone [Shroot project](https://github.com/mekhontsev/shroot) owns
  storage, backup/import and Linux execution. Android packaging is not part of
  its runtime or C management API.

The Binder contract is an internal integration interface, not a stable public
ABI. Runtime and persistent-storage compatibility are governed independently
by Shroot's native admission contract.

## Verification

Device acceptance on Android 16 / ARM64 covers two generated, non-debuggable
Alpine packages with distinct Android UIDs. Checks include independent file
changes, hardlink metadata, denied guest access to the other package's private
path, same-package runtime updates without reimport, document-picker backup and
restore, and Activity recreation while the picker is open. Closing a window
retains its PTY; ending a session or stopping its notification releases its owned
process tree without stopping the other package.

The generated application and Linux both cold-start with MagicDesk force-stopped.
Optional cross-UID checks cover X11 and Wayland offscreen rendering/input,
X11 authentication and read-only credentials, PipeWire/Pulse playback, denied
consent and connection revocation without terminating Linux. These checks cover
the tested Alpine packages on Android 16, not other distributions or Android
versions. Android package sandboxing remains the isolation boundary.

A separate two-UID Android 16 fixture checks that Android denies the capsule
a direct IP socket, Alpine installs packages with temporary web access, and a
subsequent MCP-only terminal exposes its accessibility bus until disconnect.
