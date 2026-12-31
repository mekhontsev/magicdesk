# Getting Started

MagicDesk runs on ARM64 phones and tablets with Android 11 or later.
**Desktop** refers to the managed Android workspace. **Windowed desktop**
is a separate full-screen app with its own window frames. A **Linux desktop**
such as Xfce or Plasma runs in its own viewer and requires neither.

| What do you want to do? | Start here |
| --- | --- |
| Set up MagicDesk | [Install](#install) and [open tools](#open-tools) |
| Use a terminal | [Open a console](#open-the-android-shell-console) and [see the bundled commands](#user-and-shell-console-commands) |
| Run Linux | [Install Linux](#install-linux-with-shroot), [launch an installed environment](#launch-installed-linux) or [connect Termux](#open-linux-applications) |
| Manage an installation | [Use the console](#install-from-the-console) or [resume or refresh an installation](#resume-or-refresh-an-installation) |
| Give a distribution or native shell its own Android app | [Create a capsule](capsules.md) |
| Run an Android app in a Linux desktop | [Open Android Apps](#open-android-apps-in-linux) |
| Arrange Android and Linux apps on Android 11+ | [Open Windowed desktop](#windowed-desktop) |
| Use native Android window management on Android 15+ | [Set up the privileged service](#privileged-service) and [start Desktop](#prepare-and-start-desktop) |
| Use another screen | [Choose a display](#choose-or-create-a-display), [control input](#control-display-input) and [adjust scale](#scale-and-output) |
| Configure your workspace | [Appearance](#customize-appearance) and [automation](#automation) |
| Manage sessions and updates | [Close, exit and recover](#close-exit-and-recovery), [update or uninstall](#updates-and-removal) and [troubleshoot](#problems) |

## Install

Install the [stable APK](https://github.com/mekhontsev/magicdesk/releases/latest)
or the [development APK](https://github.com/mekhontsev/magicdesk/releases/download/development/MagicDesk-development.apk),
then open MagicDesk. Phone Control Panel is the starting point for tools,
display selection and Desktop.

For Linux alone, go straight to [Install Linux](#install-linux-with-shroot)
and choose **MagicDesk user**. No privileged service is needed. See
[compatibility](compatibility.md) for tested devices and
[runtime requirements](runtime-api-levels.md) for individual features.

### Privileged Service

Set this up for managed Desktop, the Shell console, Android apps inside
Linux and other operations that require Android Shell access.

1. Install official [Shizuku](https://github.com/RikkaApps/Shizuku/releases).
2. Start its server using a method from the
   [Shizuku setup guide](https://shizuku.rikka.app/guide/setup/).
3. Authorize MagicDesk when it requests Shizuku access.

[Shevery](https://github.com/HmnDev-Tech/shevery) is a compatible alternative
using the same authorization and UserService API. Before replacing Shizuku,
use **Exit MagicDesk** to close active sessions. Uninstall the Shizuku manager
before installing [Shevery](https://github.com/HmnDev-Tech/shevery/releases/latest):
their Android permissions and provider authorities conflict. Start Shevery's
server, then in MagicDesk's **Settings > Integrations** select **Shizuku** for
**Privileged service**. The default **Shizuku manager package** list is
`com.hamondev.shevery;moe.shizuku.privileged.api`; MagicDesk selects the first
installed package at startup. If an older custom value is saved, reset the field
or add Shevery to that list. Exit and reopen MagicDesk, then grant access through
Shevery. Keep **Limits > Maximum access > Shell** for UID 2000.

Alternatively, on a rooted phone, choose **Settings > Integrations > Privileged
service > Root (su)** and restart MagicDesk. Approve its request in the root
manager. **Settings > Limits > Maximum access** defaults to **Shell** (UID 2000)
for either direct root or root-backed Shizuku. Choose **Root** to permit UID 0,
or **App only** to disable privileged startup. Exit and reopen MagicDesk
to apply the change. Termux and Desktop have independent switches under
**Limits**. See [Privilege boundaries](privilege-modes.md).

After a reboot you may need to restart Shizuku or Shevery yourself.
The User console and authorized Termux sessions still work without it.

### Check Readiness

Tap a status in Phone Control Panel for details. Each check is independent:
Termux can be ready even when Desktop is unavailable.

| Status | What it tells you |
| --- | --- |
| **Access** | Whether the privileged service is connected and running as Shell or root. Tap to authorize it. |
| **Termux** | Whether setup is complete and a command has returned a result. [Check the connection](#open-linux-applications) if it shows **Available** instead of **Ready**. |
| **Desktop** | The window manager for new desktops. Tap to change it, check readiness or open System setup. |
| **Process limit** | Whether Android restricts child processes. Check here if Linux programs disappear unexpectedly. |

**Limited** means the framework does not advertise a Desktop provider.
Freeform windows may still work, but system captions and controls can be
incomplete. This is separate from unfinished device setup.

## Open Tools

The terminal button beside Settings opens **Terminal sessions** on the control
panel's own screen. It shares the picker with console toolbars and Apps, and
offers **New session** even when no sessions exist.

Open **Apps** in the control panel, then choose an application or **Terminal
sessions**. The selector beside Start search defaults to **Current**, the screen
containing Start. Select another display there to launch on it.
Without Shell or root, you can still select displays exposed by Android and
open saved **Recent** entries. Android decides whether an app can launch
on the selected display. Listing all running tasks or moving existing tasks
requires the privileged service.

Outside managed Desktop, independent launches default to fullscreen. An
explicit **Window** selection can request freeform on the selected screen
when Shell and the firmware support it; stock Nubia requires managed Desktop
for this. A destination with an active Desktop uses its managed window path.
Opening a tool does not start or provision Desktop.

**User** consoles run under MagicDesk's own app UID without Shizuku or root.
**Shell** consoles and Files need the authorized privileged service.
**Termux Console** needs Termux, external app commands enabled in its configuration,
and MagicDesk's Termux `RUN_COMMAND` permission. Each executor retains its own
UID, home directory and filesystem access.

Closing an ordinary terminal window detaches it. **Terminal sessions** can reopen
the same retained session; **End session** terminates it. Retention lasts only
while the MagicDesk process and transport survive. Optional tmux sessions
inside Termux provide a separate lifetime for longer-running programs. Closing
a managed Termux tmux window releases only its client PTY. A tmux client
inside Shroot keeps its terminal when hidden. See [Session lifetimes](terminal-integration.md#sessions).

User and Shell sessions use MagicDesk's bundled mksh. Up/Down recalls commands
from earlier sessions; `fc -l` lists the shell history. Each actual executor
stores its own history in `$MAGICDESK_ROOT/files/state/shell_history`.
This retains commands, not
running programs or their output: APK replacement still ends local PTYs.
Commands containing secrets can be saved; `unset HISTFILE` disables disk history
for the current shell. Termux and Linux shells keep their own history settings.

See [Workstation tools](workstation-tools.md).

### Open The Android Shell Console

1. Open MagicDesk's control panel.
2. Tap the terminal icon beside **Settings** at the top. This opens
   **Terminal sessions**.
3. Choose **New session > User** for MagicDesk's app UID, or **Shell** for the
   configured privileged service, normally UID 2000.

This guide calls either session **MagicDesk Console**. **User** needs no privileged
service. If **Shell** is missing, complete the [privileged-service setup](#privileged-service).
Shell remains named **Shell** when its actual access is root; Control Panel shows
that access separately. You do not need to start MagicDesk Desktop.

Choose the host that should own the installation. **User** and **Shell** include
Shroot. **Termux Console** uses Termux's own library and needs Shroot installed
in Termux. The same installer and native commands work in all three. **Shroot
environments** opens an already installed guest, not its host console.
Existing sessions and saved launchers keep their selected executor.

Commands marked as running **inside Linux** belong in a terminal in that
environment, opened through **Shroot environments** or `shroot login NAME`.
After `shroot login`, enter `exit` to return to the outer MagicDesk Console
before running further environment-management commands.

#### User And Shell Console Commands

Both host consoles include the same MagicDesk tools. Choosing **Shell** changes
the Android identity and what it can access, not which tools the APK supplies.

| Command | What it does |
| --- | --- |
| `sh`, `mksh` | Run a shell or shell script with MagicDesk's bundled mksh. |
| `curl` | Make HTTP and HTTPS requests. Run `curl -V` to see the features in this build. [Examples and certificates](automation.md#http-requests) |
| `ssh`, `dropbearkey` | Connect to an SSH server or create a key in the current console. [SSH client](automation.md#ssh-client) |
| `shroot` | Manage Linux environments or enter one with `shroot login NAME`. Run `shroot --help` for its commands. |
| `./tool` | Run a trusted [native ARM64 program](shroot.md#native-programs). By default, User supervises private executables and their children; Shell runs them directly. |
| `shroot exec --host=direct ./probe` | Load a single ARM64 ELF without Shroot syscall interception. |
| `shroot exec --host ./tool` | Follow program launches with direct host file IO in either console. |
| `shroot exec --host=full ./tool` | Use [full supervision](shroot.md#native-programs) for nested Shroot or a projected process image. |
| `magicdesk` | Control the app. Use `magicdesk --help` for app commands and `magicdesk linux --help` for Android-specific Linux integration. [CLI reference](automation.md#application-commands) |
| `magicdesk-connect` | Run a program with temporary access to the MagicDesk command interface. Used by PRoot launchers; not needed to run `magicdesk` in this console. [Details](automation.md#linux-command-access) |

**Android** supplies tools such as `ls`, `id` and `toybox`. Run `toybox` to
list its commands on this device, or `command -v NAME` to check what the
current shell would run.

**ShrootKit** is a separate [download](#install-from-the-console): run
`sh ~/shrootkit` in the host console. Its `shrootkit-init` command runs
**inside the installed Linux environment** to [boot system services](shroot.md#systemd-openrc-and-runit).
Termux sessions and Linux guests use their own tools, including their own `curl` if installed.

## Open Linux Applications

For a distribution installed with MagicDesk, see [Launch installed Linux](#launch-installed-linux).
The following setup is for applications installed in Termux.

Enable external commands in Termux's `~/.termux/termux.properties` with
`allow-external-apps=true`, reload its settings, and grant MagicDesk the requested
Termux `RUN_COMMAND` permission. Tap **Termux** in Phone Control Panel for
**Grant permission**, **Copy setup command**, **Open Termux** and **Check connection**.
Paste and run the copied command in Termux; it preserves other settings and can
be run again. MagicDesk checks the connection once when its UI opens with these
prerequisites available. **Ready** confirms command execution and a returned result;
**Available** means execution has not been verified (including a reply timeout).
The check can start Termux's background service, but does not open its window or
create a terminal session. Use **Check connection** to retry after changing settings.
Install the X11 repository, keyboard data and
an application in Termux, for example:

```sh
pkg install x11-repo
pkg install xkeyboard-config gimp
```

Open Start and search for GIMP. MagicDesk discovers installed Termux `.desktop`
launchers when Start opens. The X server is embedded; no separate Termux:X11 APK
is required. Choose the display and window mode with Start's normal controls.
Interactive Linux graphics launches and reopening an existing window on its
current display do not require Desktop or shell access, including Android-allowed
secondary displays. Display resource management, existing-task transfers and background
placement require the privileged service.

For a native Termux desktop, install a desktop environment in Termux, open
**Apps**, tap the active **Apps** tab and choose **Termux**. For example,
choose **Xfce Session** with the **X11** label. A Wayland session needs a
compositor capable of running inside MagicDesk. Neither requires a manually
created shortcut when the package supplies a session entry.

For an installed proot-distro desktop or application, choose **PRoot**
in that same menu, then the distribution. **Refresh** reloads
its entries. Search stays within the selected source; **All apps** returns
to the combined catalog. Close the viewer to return to the same desktop later,
or log out inside the desktop to end the session. In a full Termux or PRoot
desktop, the privileged service also lets you
[open Android apps in Linux](#open-android-apps-in-linux).

**Linux graphics** manages retained X11 and Wayland sessions. Choose **New
graphical session**, select the protocol and executor, and enter an optional
startup command. **Application windows** opens an individual client; the desktop
viewer opens a whole X11 screen or a Wayland session created with **Nested Linux
desktop**. A Wayland desktop command must run a nested compositor with its
Wayland backend, not start another display server on Android hardware.

Installed Termux graphical launchers default to X11. For a Wayland application,
use **New command app > Termux graphics**, select Wayland and enter its command.
See [Wayland session controls](wayland.md#session-controls) for examples.
In **New command app**, choose
**Linux (Termux)** for an installed proot-distro environment or a custom entry
script. Choose **Linux (User)** or **Linux (Shell)** for the corresponding Shroot
library. **Linux (Shell)** also accepts a prepared chroot without Termux.
Chroot entry requires actual root access; custom graphical launchers also need
an Android-visible XKB data directory. MagicDesk supplies the terminal, X11 server
and Wayland compositor, while your Linux environment supplies its programs.
See [Embedded X11](x11.md), [Embedded Wayland](wayland.md) and
[Desktop Entry files](desktop-entries.md) for launch and file-exchange requirements.

## Install Linux With Shroot

Shroot runs ARM64 distributions on the phone's [Linux kernel](shroot.md#requirements).
You do not need Termux or Android root. Use trusted images: distributions
under the same Android UID are not isolated from each other. For a separate
Android UID, install the distribution as a [Linux Capsule](capsules.md).

1. In Phone Control Panel, tap **Install Linux**.
2. Under **Run as**, choose **MagicDesk user** for an app-owned installation
   or **Shell** to use the [privileged service](#privileged-service).
   Each has its own Linux library.
3. Choose a distribution. Select **Linux apps** for individual windows or
   a desktop such as **Xfce desktop** for a full workspace. To open Android
   apps inside Linux, choose a full desktop.
4. Review the name, **DNS** and graphics settings, then tap **Install**.
   If Android Private DNS prevents using **Current network**, choose
   **Keep image DNS** if the image has a working resolver, or **Manual**
   to enter up to three server IP addresses separated by commas.
   When installation finishes, [launch Linux from Apps](#launch-installed-linux).

### Install From the Console

The wizard and the console use the same [ShrootKit recipes](shroot.md#linux-installer).
For additional options, open [MagicDesk Console](#open-the-android-shell-console),
select **User** or **Shell**, then run these commands **outside Linux**:

```sh
curl -fL --proto '=https' -o ~/shrootkit https://github.com/mekhontsev/shrootkit/releases/latest/download/shrootkit &&
    sh ~/shrootkit
```

The first command downloads the [latest ShrootKit release](https://github.com/mekhontsev/shrootkit/releases/latest).
The second runs it interactively. Do not pipe the download into `sh`: the
installer reads your answers from the terminal. Use the same
[console and library](shroot.md#requirements) to manage the installation later.

Choose a distribution, environment name, GUI profile, graphics driver,
compiler job count, language and optional user. Installation and
package-manager output stay in the console.
The compiler job count applies to Mesa, KWin, Weston and Nix builds.
**Current network** copies the selected Android executor's DNS addresses once.
It does not lock the guest to that network or follow later DNS changes; see
[network choices](shroot.md#linux-installer).
Most distributions default to software rendering. For hardware acceleration,
choose **Automatic**, **Turnip** (Adreno) or **PanVK** (Mali with Kbase).
ShrootKit builds Mesa inside Linux without replacing Android drivers.
GUI recipes and distro-specific limits are listed in the
[installer guide](shroot.md#linux-installer).
SteamOS ARM64 uses an official recovery archive and preserves its supplied
applications and system drivers. Its default Plasma profile adds a nested
Wayland launcher and uses automatic GPU selection with a software fallback.
See [SteamOS recovery image](shroot.md#steamos-recovery-image) for storage
requirements and the `steamos` guest account.

### Resume or Refresh an Installation

To finish an interrupted installation, use the saved installer. To update
the recipes first, repeat just the `curl` command above. In the original console, use
`shroot list` to find the environment name, then run
`sh ~/shrootkit --name NAME --resume`, replacing `NAME` with that name.
This updates the guest helpers and reruns package setup without importing
the rootfs again. See [resume options](shroot.md#resume-an-interrupted-installation).
Avoid replacing the APK while the installer is running: its console PTY will end.

### Launch Installed Linux

Installation prepares an environment; it does not open its GUI automatically.
For Shell installations, keep the configured privileged access available.
User installations remain app-owned. Neither Termux nor a MagicDesk
Desktop session is required, and you do not need to rerun the installer to launch
Linux again.

1. In MagicDesk's control panel, select the destination display and open **Apps**.
   This opens Start; during a Desktop session you can use Start on the taskbar instead.
2. Press **Refresh** beside the search field to discover installed Linux entries.
3. Select an application or desktop entry. MagicDesk supplies its X11/Wayland
   connection and opens its Android window; no display-server command is needed.

The default `apps` profile adds **Mousepad**, **Thunar** and **Xfce Terminal**
entries with `(x11)` and/or `(wayland)` suffixes according to the selected protocol.
Choose one of these entries to run an individual application.

For a whole Linux desktop in one viewer, open **Xfce Desktop** with the `xfce`
profile, **Weston Desktop** with `weston`, or **Plasma Desktop** with `plasma`
on Debian, Ubuntu 26.04, SteamOS or NixOS. Fedora and Ubuntu 26.04 also offer
**GNOME Shell (development kit)**. Long-press its entry, open **Launch options**
and enable **Start system services** for the Linux system bus. The `apps` profile does not install a whole desktop, and `none`
installs console tools only. See the [profile limits](shroot.md#linux-installer).

For a login shell, choose **Terminal sessions > New session > Shroot environments**,
then your environment and **New session**. The same picker can show its running launches.
Alternatively, in [MagicDesk Console](#open-the-android-shell-console):

```sh
shroot list
shroot login debian
```

Replace `debian` with the environment name you chose, which can differ from the
distribution name. For an optional account created during installation, append
`--user USER` to the login command.

To add a desktop to an existing environment, explicitly resume package setup,
for example `sh ~/shrootkit --name debian --resume --gui xfce`, then refresh
Start again. Existing environment names are never silently replaced;
`--resume` without `--gui` preserves the installed GUI configuration.

## Open Android Apps in Linux

Use a full X11 or Wayland desktop hosted by MagicDesk, including a native
Termux desktop. In a [Linux Capsule](capsules.md#optional-magicdesk-connection),
select **Request Android windows** when connecting the desktop. Opening
Android apps needs the [privileged service](#privileged-service), but not
managed Desktop or a change of Android launcher.

1. With the Linux viewer in focus, open **Android Apps** in the Linux menu
   (**Applications → System → Android Apps** in Xfce) or run
   `magicdesk-android` without arguments in a terminal **inside that desktop**.
   Neither method requires sharing the app list.
2. Choose the app in the Android prompt. Only approve a desktop you trust:
   its programs can see the window and send input to it. You can allow
   subsequent new windows of this app until the Linux session ends.
3. Move, resize and switch windows with the Linux window manager. If the
   app allows only one task, MagicDesk can ask to move the existing task
   instead of opening a second copy. Press **F11** to enter or leave fullscreen.

For individual launchers (**Applications → Android** in Xfce), enable
**Settings → Linux graphics → Share Android app names and icons with new Linux desktops**.
This shares the current profile's app list with programs in new sessions,
not permission to open windows. If the desktop is running, log out of Linux
and start a new session. Reopening the viewer is not enough. Use
`magicdesk-android --list` to check the shared list. A Linux Capsule does
not inherit that catalog.

A known package works without sharing the list, including in a capsule:

```sh
magicdesk-android --fullscreen org.telegram.messenger
```

An app can protect individual screens. If its window turns black on a
particular page, return to the previous page or use the phone for that content.
Closing the Linux window ends a new task or returns a borrowed one to Android.
Closing the viewer leaves the desktop session running. For missing menu
entries, device requirements and limits, see
[Android windows in Linux](graphics.md#android-windows-in-linux).

## Choose Or Create A Display

The control panel lists displays exposed by Android, using the privileged
inventory when available. Select the phone, a wired/wireless display, or a
MagicDesk-owned virtual display, then use the actions below the list.
Resource creation, input control, Viewer and global task actions require
privileged access; ordinary interactive application launches do not.
Selecting a row does not
redirect input; **Control this display** does. Availability and display identity
are checked again when an action runs.
By default, newly connected or created displays are selected without starting
Desktop or claiming input. On first opening, already connected external or virtual
displays take priority over built-in screens.
**Apps** opens the shared Start with that destination selected. Start can also
choose **Current** or another display, managed window/fullscreen or independent
placement, and request a new window where the application supports it.
Independent tasks appear in that display's application list, not Desktop Alt+Tab.

**Create display** creates a headless virtual display by default, suitable for
a scrcpy viewer; several may coexist. Enable **Preview on phone** at the bottom
of the dialog to use Android's preview surface instead. Its shared overlay
configuration cannot replace an existing overlay set. Preview does not support
protected content or availability while the phone is locked; these options are
cleared and disabled while preview is selected.

Dimensions and scale initially follow the selected display, using its saved DPI
when configured. You can override them before creation. A virtual display keeps
its own settings and the original display's profile identity, even when created
from another virtual display. Changing its scale or attaching it to a different
output does not change the original display's settings. Protection remains an
explicit choice, not an inherited setting.

Creation requires the privileged service but does not acquire
HOME or start Desktop. To view an existing display from a computer, use its ID
with the [scrcpy example](../README.md#magicdesk-on-a-computer-with-scrcpy).
MagicDesk does not bundle or start the computer-side viewer.

**Display Viewer** in Start opens another display inside a normal application
window. Select the destination and window mode using the same Start controls as
other applications, then choose the source inside Viewer. It mirrors the source
without changing its existing output attachment. In the display panel, select
an output and use **Show another display...** to choose a source by name, ID and
Desktop status. This opens a fullscreen Viewer without moving applications.
The same button becomes **Stop showing**. It closes only that Viewer, retaining
the source. You do not need to stop showing before unplugging the output.

Tap **Desktop** above the display list. Choose **System** for Android's window
manager or **MagicDesk** for MagicDesk frames. This sets the default for new
desktops on all displays, including connection actions. A running or parked
desktop keeps its own window manager. Select the destination display.
**Start desktop** starts there directly, except that **System** uses a portable workspace on an untrusted
public external display. **Start portable desktop** uses a virtual display
with either window manager. MagicDesk reuses a compatible source where possible,
preserving its scale and applications, or creates one. It never switches a live
workspace to another window manager. **Show desktop** and **Close desktop** on
the output address the attached desktop. **Stop showing** only parks it.

**Wireless** opens the available Android Cast settings or
platform connection UI. Complete the connection there and return to MagicDesk.
A mirroring image is not itself an active MagicDesk session: Android must first
publish a usable secondary display, which can then be selected.

**Settings → Session → When an external display connects** selects one action
for new wired and wireless outputs. The default is **Off**. MagicDesk must be
running with the privileged service ready. Connecting while locked defers the
action until unlock. Changing a setting, waking an already connected display
or creating a virtual display does not trigger a new action.

- **Resume parked workspace** shows the live virtual display last presented on
  that output. It does nothing if the source is gone or already showing
  elsewhere. It does not create a workspace or take control of input.
- **Start desktop** and **Start portable desktop** use the same window
  manager and startup rules as the display panel for that output.
- **Open application…** opens an Android app from the current profile or a
  saved graphical Linux entry without starting Desktop. If you change the
  Linux launch command or executor, select the entry again.

The resource lifetimes are separate:

- **Close desktop** keeps the selected display.
- **Remove display** is available only for MagicDesk-owned displays. It closes
  a session on that display first and removes it after cleanup.
- Wired and wireless connections remain under system control.
- Stopping a viewer does not remove a MagicDesk-created display. Process loss
  releases MagicDesk's owned display resources.

Additional built-in screens on dual-screen devices are not yet verified
Desktop targets. A virtual display does not emulate another Android version.

## Control Display Input

Select the destination and press **Control this display** before using a
phone-attached mouse, keyboard, external touchscreen or MagicDesk's phone
touchpad there. This works independently of Desktop, including on Android 14.
**Release input** restores the previous routing; opening an application alone
never acquires input.

An external touchscreen must first be recognized by Android as a touch device.
MagicDesk associates it with the selected display; Android delivers touch and
multitouch directly. The phone's built-in touchscreen is not redirected.
This does not install missing USB/HID drivers or override firmware-static
input routes.

On Android 14, the selected screen must expose an input viewport and match
Android's shared pointer target. Follow the input setup's **System desktop mode
on external displays** guidance and reconnect the output when requested.
An output can accept applications without accepting a pointer. See
[Android 14 coverage](testing-backlog.md#android-14-shared-services) for the
tested Miracast path and the Google Cast limitation.

**Settings > Display input > Show keyboard on app display** chooses where the
keyboard appears, beside the app instead of on the phone. It needs shell access, not a
Desktop session, and can be changed while input is active. Android and the
installed IME decide whether that placement is supported. A placement warning
does not disable the touchpad or hardware input; changing this preference does
not restart them.

To open the keyboard, focus a text field on the controlled screen and tap
**Show keyboard** on the phone touchpad. With a physical keyboard connected,
Linux windows leave the on-screen keyboard closed by default. Only an explicit
request can temporarily enable it for that input session. Selecting a display
alone never changes Android's keyboard preference.

## Windowed Desktop

Connect the [privileged service](#privileged-service). In Phone Control Panel
choose **Desktop → MagicDesk**, select the phone or another display, then press
**Start desktop** or **Start portable desktop**. On Android 11–14,
MagicDesk is the only choice and the selector is hidden.
No Device setup or Home selection is needed. The output must not already
run managed Desktop.

Open apps from Start. Use the title bar to move, minimize, maximize or
close a window. Drag just outside a free window's edges or corners to resize
it. Select the app icon in the title bar for tiling and fullscreen. Use Back to
leave fullscreen, **Open tasks** to switch, and long-press Start > **Close
desktop** to exit. If an app only supports a single task, confirm the
transfer to bring it into a window. Closing the window returns a borrowed
task to the original display when available.

Each window uses a private virtual display. Some apps or firmware may
reject secondary displays. If only one page turns black, the app may protect
that screen. Fullscreen keeps the app on the same virtual display. Go back
or close the window and open the app directly on the phone.

Keyboard combinations reserved by Android may
not reach the app. Use **Open tasks** if Alt+Tab switches system tasks.

## Prepare And Start Desktop

Only managed Desktop needs this preparation. Connect the
[privileged service](#privileged-service) first.

1. On Android 15+, open **Settings > Device setup**.
2. Under **Window setup**, choose **Use current settings** to try the desktop
   without changing Android's window settings, including those on the phone.
   If the firmware cannot open the windows you need, you can return here and
   explicitly **Enable Android window overrides**. These affect all displays.
3. Reboot only if setup requests it; cached framework configuration may require
   that step. MagicDesk never reboots automatically.
4. Restart Shizuku as needed and reopen MagicDesk.
5. In Phone Control Panel choose **Desktop → System**, select a display and press **Start desktop**.

Each display can run its own Desktop. Select another display and start there
without closing an existing workspace. **Show desktop** returns to the selected workspace, keeping its managed
freeform tasks and demoting managed fullscreen tasks on that display.

**Settings > Desktop > Try to become the Home app** controls whether Desktop
requests a temporary HOME role. If MagicDesk acquires it, it retains it until
the last Desktop closes. On a phone Desktop with that role, HOME reveals the taskbar without
replacing the foreground application. A Desktop can also run without the role;
HOME then stays with the phone's launcher. Without a phone Desktop, MagicDesk's
phone Start defaults to independent fullscreen launches. Each Start's Recent
history follows its selected destination and launch mode; Running applications
lists live tasks when access is available.
Start on each display is independent.
The control panel's **Apps** opens fullscreen Start, even without Desktop. Its
**Running applications** tab can move a specific task to the selected destination.
Every Start has its own launch-display choice; changing it does not switch input
or start a Desktop.

The revealed taskbar remains available while its Start or another panel is open.
An outside touch dismisses the temporary reveal.

**Settings > Desktop > New windows fullscreen on phone** makes fullscreen the
default for new phone Desktop windows. Explicit launch choices and saved window
mode or geometry take precedence; existing windows and other displays are unchanged.

**Settings > Session** has independent options for **Keep phone screen on**,
**Keep session active** (CPU wake lock), and **Disable adaptive brightness**.
They apply while any Desktop is running, including phone and simulated sessions.
Screen retention does not override explicit screen-off or lock. Disabling adaptive
brightness preserves the current brightness and still allows manual adjustment;
automatic mode is restored after the last Desktop closes unless the user changed
the mode meanwhile. These options are off by default.

**Settings > Appearance > System theme during Desktop** offers **Do not change**,
**Light** and **Dark**. It applies immediately to the whole Android system while
any Desktop is running. The previous theme returns after the last session closes,
unless it was changed in Android settings meanwhile. This is a session override,
not a separate theme for each display.

Notification-listener access is optional. Grant it only when MagicDesk's
notification center and popups are wanted.

## Customize Appearance

Open **Settings > Appearance**, choose **Global defaults** or **Current
workspace** when available, then **Choose theme**. Preview a
[built-in layout](appearance.md#native-appearance) and select **Keep changes**,
or cancel to restore the previous appearance.

Adjust panel edges, dimensions and components, Start's layout, colors, background
opacity and optional system blur. Use **Edit configuration** for the full JSON
document, or import a JSON/ZIP theme through Android's document picker. This
requires neither Termux nor shell access. Built-in tool styles apply without
Desktop; Desktop panels and wallpaper appear in an active workspace. Themes
affect MagicDesk, not other apps' content. MagicDesk publishes its window palette
to Android's native captions; the firmware controls their actual rendering.

**Use global defaults** removes the current workspace's overrides. Global changes
otherwise flow to workspaces that have not overridden those properties.
**Animate wallpaper** controls animated images, silent videos and AGSL shaders;
when paused, they display their poster. System power-saving and reduced-motion
policy also pause playback. Optional shader device signals collect only when
explicitly requested by a playing theme; CPU needs existing shell access.

See [Native Appearance](appearance.md) for composition, resources, wallpaper
selection, schema and automation. This is separate from **System theme during
Desktop**, which temporarily changes Android's own light/dark preference.

## Close, Exit And Recovery

**Close desktop** closes the selected workspace, releases input if it still owns
the selection, and restores its other session-owned changes. Surviving managed
applications become independent fullscreen tasks on the same display. Only loss
of that display returns them to phone fullscreen. It records the workspace for a later session, restoring
only tasks that are still alive. It keeps independent tools, retained terminals
and owned displays available. Other Desktops keep running; only closing the last
one returns HOME to its previous role state.

**Exit MagicDesk** also clears that live workspace record, closes built-in
windows, ends retained terminal and graphical sessions, removes owned displays and
stops the app process after cleanup. Neither action deletes Desktop files.
Reopening applies pending integration-package and privilege settings; Close
Desktop does not restart the app or apply those startup choices.

Unexpected display loss runs the same session cleanup. After process loss,
startup recovery relinquishes stale MagicDesk HOME ownership before waiting
for the privileged service. Inactive Desktop hosts are not offered as launchers.
The regular MagicDesk launcher remains eligible if you enabled **Settings >
Android system > List MagicDesk as a Home app**; Android keeps your selection.
When there was no explicit HOME holder at session start, Android may show its
launcher chooser again; MagicDesk does not choose a replacement on the user's behalf.

Tapping the persistent notification's **MagicDesk** name and status opens
**Control Panel**. Its compact view provides **Console** and **Black screen**
icons, with no expansion required.
**Open touchpad** appears as a third icon when an external input target and its
pointer transport are ready, including manual display control without Desktop.
Each icon first brings Control Panel to the phone foreground. Console and
touchpad actions dismiss its previous dialogs without closing terminal sessions.
**Console** resumes the most recently focused retained terminal on the phone,
without creating another PTY or changing its executor. If none remains, it opens
the existing **New session** chooser. **Black screen** enters the keep-awake mode
described below. **Open touchpad** opens the existing phone touchpad for the
current input target after bringing the panel forward. Touchpad also remains
available from the panel.

The **Black screen (keep awake)** icon beside Console in Control Panel keeps
the phone awake with a black screen at minimum window brightness. Touches are
ignored; press and release either volume button to exit without changing volume.
Entering from the notification or MCP returns to the previously foreground
application on volume-key exit; entering from Control Panel stays in the panel.
The return action exists only in memory: after an APK update restores black
mode, exiting stays in Control Panel. Leaving the panel also ends the mode,
without switching applications. It needs no Shizuku,
root or Desktop, including when using Termux or PRoot. System brightness and
screen-timeout settings are unchanged. This is not a lock screen: Android's
navigation and power button remain available. It prevents ordinary screen-off
sleep, not every vendor restriction or process termination; the display remains
powered and battery consumption is higher than with the screen off.

**Settings > Console > Volume keys enable black screen** optionally makes a
volume-button press and release enter this mode from a phone console. Another
press and release returns to the same console, retaining its PTY and programs.
This is off by default and applies equally to User, Shell and Termux sessions;
console windows on external displays keep normal volume-key behavior.

Long-press the same icon for **Turn off the physical panel**, available with
privileged access and supported Android display-power commands. This switches
off the panel while holding CPU work awake; it needs neither Desktop nor an
external display. Wake the phone with its power button to release the override.
Normal exit and loss of the controlling connection also restore display power.
Unlike the black-screen mode, this does not keep a foreground window active;
firmware may still restrict individual background applications. Nubia work
hints provide optional additional protection, not a prerequisite.

Tap the Console icon for terminal sessions; long-press it for **Linux graphics**
and its retained X11/Wayland sessions. Neither manager starts a Linux distribution
merely by opening it.

## Scale And Output

**Quick controls**, opened by the taskbar sliders icon, exposes display density,
audio, pointer speed and available hardware controls. Its gear opens **MagicDesk
settings**; **Android sound settings** opens the separate Android page.
Physical output resolution/refresh is selected with the target screen in Phone
Control Panel, before starting Desktop, and depends on Android and available
platform/SoC capabilities.
**System/native** relinquishes MagicDesk's forced output selection.

To scale one Android app, long-press it in **Applications** on the phone and
choose **Interface scale**, or choose **App scale** in its Desktop context menu.
Select **Custom** and adjust the slider (50%-200%). Lower values make its UI
more compact; higher values enlarge it. **System** restores inherited density.
Use **Settings > Application profiles** to revisit saved custom profiles.
The preference applies to managed Desktop tasks and to
[Android apps inside Linux](graphics.md#android-windows-in-linux), including
open windows. It does not change the app's ordinary phone interface. See
[Per-app DPI](../README.md#per-app-dpi) for behavior across window modes.

Desktop files are shared across displays. Window sizes and launch modes are
remembered separately for the phone and each display profile.

Right-click the taskbar or desktop and choose **Window layouts** to tile
windows, save their positions under a name or restore floating windows.
Applying a saved layout moves matching open windows only. It skips closed
applications and ambiguous matches, such as two windows of the same app.
See [window layout](window-layout.md).

**Pin to Start** puts an application first within its group in Apps. This
is independent of pinning it to the taskbar and does not change search order.

The optional **Settings > Android system** desktop-mode switch changes Android's
own external-display policy. It is not a MagicDesk session requirement and may
add system decorations. Follow its reconnect/restart guidance; Close does not
toggle it.

To disable Android phantom-process monitoring for Termux and Linux programs,
use **Settings > Android system > Disable child process restrictions**. Changing
it from MagicDesk requires the authorized Shell service, but not Desktop.
Without Shell, tap **Process limit** to open Android's developer options and
look for the switch, if offered by the firmware. This is a
system-wide, persistent setting, not protection from low-memory kills or
manufacturer battery restrictions. MagicDesk does not change it automatically.

## Automation

Enable loopback MCP in Settings for a local client. For another machine, choose
direct LAN access or [pair over SSH](remote-mcp.md). Each transport has its own
credentials and permissions. Keep the connection details private.

MCP does not require Desktop to be active. Its state reports missing service
prerequisites, and its entire command catalog remains visible when grants
change. Direct LAN access uses unencrypted HTTP: use only a trusted network
or a protected tunnel.

For remote file transfer, recoverable APK updates, exact self-test run tracking
and client reconnection, follow [Automation](automation.md).

## Updates And Removal

Development builds are published at the stable
[development link](https://github.com/mekhontsev/magicdesk/releases/tag/development)
with their commit, checksum and CI run. They use the release certificate but
contain unreleased changes.

Close Desktop before installing an APK. Terminal retention does not survive
package replacement. MCP's explicit APK-update protocol retains its installer
operation identity; a dropped connection is not a reason to submit the update
again.

Before uninstalling, close Desktop and remove owned displays. If Device Setup
changed system configuration, use **Device setup > Restore defaults** and
follow its reboot guidance before uninstalling.

Restore defaults removes desktop-windowing overrides, including the Android
external desktop-mode override, and resets primary-display size, density and
scaling overrides. It restores system defaults, not an
arbitrary earlier installation's values. Android cannot run that cleanup after
removing the package; reinstall and authorize MagicDesk if it is needed.
Tools-only use does not require Desktop provisioning or its reset procedure.

## Problems

After reproducing a problem, [create a Diagnostics report](compatibility.md#creating-a-report)
and attach it to a [GitHub issue](https://github.com/mekhontsev/magicdesk/issues)
with the exact steps. Reports omit user files, account data, notification
contents and the installed-app catalog. Logs can contain filenames and package
names, and app crash messages and stacks can include paths, URLs or other
sensitive details. Review the report before posting.

Desktop self-tests require an awake, unlocked Android 15+ phone, no other
Desktop session, and no user interaction during the run. Their guard/report
window shows progress and can stop the exact run. They do not validate
independent tools on Android 11-14. See the [validation plan](testing-backlog.md).
