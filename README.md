# MagicDesk

**An open-source Android workstation.**

Run Linux apps in Android windows or open Android apps inside a Linux desktop.
Work on your phone, an external monitor, or a computer connected through scrcpy.
MagicDesk runs on **ARM64 devices with Android 11 or later**.

- **[Install Linux](#install-linux)** from Phone Control Panel. Run individual
  apps or a whole desktop without Shizuku, root or a VM. The bundled Shroot
  needs a [Linux 5.4+ host kernel](docs/shroot.md#requirements).
- **[Open Android apps inside Linux](#android-apps-in-linux)** from a desktop
  hosted by MagicDesk, including a native Termux desktop. You choose and
  approve each app on Android.
- **[Open a windowed desktop](#windowed-desktop)** on Android 11+ or
  **[start managed Desktop](docs/getting-started.md#prepare-and-start-desktop)**
  on Android 15+ to use native Android windows across displays.
- **[Create a capsule](#linux-and-native-capsules)** to give a Linux distribution
  or a native terminal its own Android app, UID and private files.

Both Android desktop modes and Android windows inside Linux need the
[privileged service](#shizuku-or-direct-root). Linux sessions under **User**
or **Termux** do not.

[Latest release](https://github.com/mekhontsev/magicdesk/releases/latest) |
[Development APK](https://github.com/mekhontsev/magicdesk/releases/download/development/MagicDesk-development.apk) |
[Getting started](docs/getting-started.md) |
[Documentation](docs/README.md)

[Reddit r/MagicDesk](https://www.reddit.com/r/MagicDesk/) |
[Telegram community](https://t.me/magicdesk_android)

This README describes the selected branch. The stable APK may not include every
feature below; use its release notes for that version and the development APK
to try unreleased changes. See [downloads and channels](#downloads).

[Desktop](#native-android-desktop) |
[Terminals and tools](#tools-without-desktop) |
[Linux and Shroot](#linux-applications) |
[Displays](#displays-and-portable-workspaces) |
[Setup](#requirements-and-setup) |
[Support](#community-and-support)

[Watch the demo (1080p60)](https://youtu.be/zAHU_0M1ShU): Android and Linux apps
running locally on a REDMAGIC phone over HDMI, including Freeciv from
Ubuntu/PRoot and a full Xfce desktop.

![MagicDesk with native application windows and the calendar panel](docs/images/magicdesk-desktop.png)

## One Connected Workspace

- **Independent screens:** keep separate workspaces on the phone, external and
  virtual displays, each with its own applications, Start and taskbar.
- **Android and Linux together:** native Android tasks, individual X11/Wayland
  applications, whole Linux desktops and terminals share the workspace.
- **Tools without Desktop:** open Files, Start, terminals and Linux applications
  as ordinary Android windows without replacing your launcher or setting up
  managed Desktop.
- **Shared content:** use a real Desktop folder, clipboard, drag and drop,
  Android sharing and MIME-aware command launchers.
- **Customization:** per-app scale, native JSON themes, configurable panels,
  wallpapers and optional Linux shell components.
- **Automation:** the built-in CLI and authorized MCP clients use the same
  services as the interactive UI.

## Native Android Desktop

Both desktop modes use real Android tasks. With **System** selected, Android
and WMShell own their rendering, native captions, input and lifecycle.
Shared Android mechanisms provide the core;
focused firmware and SoC adapters add optional capabilities.

Resize, snap, maximize, restore and move tasks between displays. True fullscreen
is separate from a maximized window. Taskbar, overview and Alt+Tab switch exact
tasks without recreating Activities. Start includes search, pins, app actions,
widgets, notifications, media controls and capture tools.

Every Start has a destination selector: **Current** launches on its own screen.
Choose app-default placement, **Window**, **Fullscreen**, or an explicitly
independent application. **Apps** opens the same Start without Desktop.
Windowed launch without Desktop requires Shell access and supporting firmware;
stock Nubia windowing requires managed Desktop. Opening an app does not
redirect mouse or keyboard input.

### Windowed desktop

In the control panel, tap **Desktop** and choose **MagicDesk**.
Select a display and press
**Start desktop** or **Start portable desktop**. On Android 11–14,
MagicDesk is the only window manager, so there is no selector. MagicDesk
draws its own window frames instead of using Android freeform. This opens one ordinary
Activity, without replacing HOME or provisioning managed Desktop. It uses
the same wallpaper, theme, widgets, Desktop folder, Start and taskbar.
Launch Android apps or X11 and Wayland entries from Start. Drag a title to
move a window, drag its lower corner to resize it, or use **Arrange**. Back
leaves fullscreen first. Long-press Start and choose **Close desktop** to exit.

Available from Android 11. Each window uses a private virtual display.
Moving an existing single-instance task requires confirmation. Closing the
window returns a borrowed task to its original display; minimizing keeps
the task. This mode needs the privileged
service and firmware support for virtual displays and input. Some apps reject
secondary displays or show [protected screens](docs/getting-started.md#windowed-desktop)
as black. Keyboard shortcuts work on events
Android delivers to the host. Native task areas, saved WMShell layouts and
cross-display window moves remain features of managed Desktop.

To use MagicDesk as your regular launcher, open **Settings > Android system**,
enable **List MagicDesk as a Home app**, then **Choose default Home app**.
Registration alone does not change your launcher. Home returns to an existing
Desktop on that screen. Otherwise it opens the **Start menu** by default.
Choose **Home when no Desktop is open > Desktop** to start a workspace with
its taskbar on that screen instead. Start remains available without Desktop access.
While registered, MagicDesk leaves launcher selection to Android, even when
a Desktop starts or closes.

**Settings > Desktop > Try to become the Home app** is on by default. If disabled,
or Android refuses HOME, Desktop uses an ordinary fullscreen host and system
Home/Recents stay with the phone's launcher. When HOME is acquired, MagicDesk
restores the previous role after the last Desktop closes. **Close desktop** releases
surviving applications as independent fullscreen tasks on the same live display; it does not remove that
display or end retained terminals and graphics sessions. A disconnected direct
display returns its tasks to the phone.

![MagicDesk with overlapping Termux and Firefox windows](docs/images/magicdesk-multitasking.png)

### Per-App DPI

Choose **App scale** in an application's Desktop context menu, or long-press
the Android app in **Applications** on the phone and choose **Interface scale**.
Select **Custom** (50% to 200%) or **System** to inherit the display density.
Saved profiles also appear in **Settings > Application profiles**.

The same profile applies to [Android windows inside Linux](docs/graphics.md#android-windows-in-linux),
even without MagicDesk Desktop. It adjusts that app relative to its X11 or
Wayland window, leaving the Linux desktop and other apps alone.

Linux launchers expose **Interface scale** directly in their context menu for
User, Shell and Termux execution, with the same setting in **Linux graphics**.
Their scale also applies without managed Desktop.

The Android preference follows managed windows through snap, maximize and fullscreen.
Returning to ordinary phone use removes the active override but retains the
saved preference. This changes Android density, not monitor resolution, and
cannot create a layout the application does not implement.

## Native Appearance

Choose a bundled style in **Settings > Appearance**, then keep or cancel its
live preview. Configure panels, floating docks, Start layout, colors, fonts,
transparency, blur and motion, with optional per-workspace overrides.

Wallpapers support static images, animated WebP/GIF, silent video and configurable
AGSL shaders, with selectable cover or contain alignment. Import/export themes
as JSON or resource ZIPs. Styles apply to
MagicDesk, not third-party applications; Linux light/dark propagation and the
temporary Android-wide Desktop theme are separate controls.

The interface supports eight languages. **App language** changes MagicDesk's
language without changing Linux applications.

See [appearance and theme format](docs/appearance.md) and
[Linux appearance](docs/linux-appearance.md).

## Tools Without Desktop

Use **Apps** in Phone Control Panel to open tools on the phone or another allowed
display. The terminal button beside Settings opens the shared session picker;
**Apps > Terminal sessions** uses Start's selected destination.
See [User and Shell console commands](docs/getting-started.md#user-and-shell-console-commands) for the tools in those consoles.

### Files And Content

Files supports multiple windows, search, selection, copy, move, rename, delete,
properties, file handlers and Android document import under the selected shell
identity. The default Desktop folder is the `Desktop` directory in the app's Android profile (for example, `/storage/emulated/0/Desktop` for user 0).

External applications receive scoped content-URI grants for selected files,
never the shell identity. Files, terminals, Desktop and Android sharing use the
same content model. Support for [work profiles and Private Space](docs/compatibility.md#known-limitations)
is limited.

### A Full Terminal, With Or Without Desktop

Interactive PTYs support editors, file managers and CLI tools, with ANSI colors,
scrollback, alternate screens and terminal mouse reporting. **User** (MagicDesk's
app UID), **Shell** (the authorized service) and **Termux** sessions share the
renderer, controls and automation API.

![Terminal graphics and the shared CLI](docs/images/magicdesk-terminal.png)

- Bundled JetBrains Mono Nerd Font, per-window size, pinch and Ctrl+wheel zoom.
- Static Sixel and inline Kitty graphics, including placeholders through tmux.
- Clickable links, titles, notifications, progress and OSC-marked command output.
- Persistent User/Shell command recall through bundled upstream mksh.
- Built-in [SSH client and key generator](docs/automation.md#ssh-client) in User and Shell.
- Touch scrolling, selection handles, Android keyboard resizing and paragraph copy.
- One picker for retained User/Shell/Termux PTYs and discovered tmux sessions.
- Optional [auto-replies](docs/terminal-integration.md#auto-replies) for trusted
  prompts in a terminal or a specific tmux pane.
- Session files and folders from Android Share, the picker, camera or clipboard, with
  quoted paths for shell and supported guest sessions. Delete copies individually
  or end their session to remove them together.
- A text editor in the paperclip menu: insert text or attach it as a UTF-8 file.

Closing an ordinary terminal window detaches it; explicitly ending the session
terminates its programs. Closing a managed tmux window releases its client, not
the tmux server. Local PTYs do not survive MagicDesk process death or APK
replacement; independently running tmux sessions can be attached again.

Termux windows use Termux's own UID, packages and shell. Termux is optional for
ordinary Console, and MagicDesk cannot import an existing Termux tab's PTY.

![Independent Termux terminals](docs/images/magicdesk-termux-windows.png)

See [terminal integration](docs/terminal-integration.md) for protocols, history,
image support and session lifetime.

### Task Manager

**Applications** groups Android tasks, retained terminals, tmux and X11/Wayland
sessions. **Processes** shows CPU, resident memory, process trees and filtering.
Return to a window or end a session explicitly. Graphics sessions remain listed
without a viewer; their resource figures describe the server, not every guest
process. Available details depend on the service's actual permissions.

## Linux Applications

The embedded X11 server and Wayland compositor host individual applications or
whole desktops. Programs can come from Termux, Shroot, PRoot or a prepared
chroot. No separate Termux:X11 APK is needed.

![GIMP, Firefox and Task Manager](docs/images/magicdesk-x11.png)

### Linux With Shroot

Use a **User** console to run Linux under MagicDesk's own Android UID, without
Shizuku, Android root, Termux or a VM. A **Shell** console uses the authorized
command service, normally UID 2000. Each has its own library of distributions.
MagicDesk supplies the terminal, graphics, audio, Android file access,
[USB device sharing](docs/shroot.md#usb-devices) and
[hardware video decoding](#hardware-video-decoding).
[Shroot](https://github.com/mekhontsev/shroot) runs the Linux programs.

In **User** mode, you can run Chromium with its sandbox enabled or host
Linux services such as k3s.

Environments under one Android UID are not a security boundary for untrusted
code. To give a distribution its own Android UID, create a
[Linux Capsule](#linux-and-native-capsules).

#### Install Linux

Open **Install Linux** in Phone Control Panel. Choose **MagicDesk user**,
a distribution and either **Linux apps** for individual windows or a full
desktop such as Xfce. Tap **Install**. See the [installation guide](docs/getting-started.md#install-linux-with-shroot)
for other options.

**From the console:** tap the terminal icon beside **Settings** and select
**New session > User** or **Shell**. Run the same [ShrootKit](https://github.com/mekhontsev/shrootkit)
installer in that console, outside Linux:

```sh
curl -fL --proto '=https' -o ~/shrootkit https://github.com/mekhontsev/shrootkit/releases/latest/download/shrootkit &&
    sh ~/shrootkit
```

ShrootKit updates independently of the APK. Repeat just the `curl` command
to refresh the installer without changing any installed environments.

The same [installer works with standalone Shroot](docs/shroot.md#linux-installer)
in Termux or on ARM64 Linux. There it uses the host's `curl` and Shroot library,
not MagicDesk's User or Shell library.

**First launch:** once installation finishes, open your program or desktop from
**Apps**. For a login shell, open **Terminal sessions > New session > Shroot
environments**, select the environment and choose **New session**.

To choose a **Linux user** or **Start system services** (systemd, OpenRC or
runit), select the environment and open **Environment defaults**. For a
terminal override, choose **Terminal launch options**. For an app or desktop,
long-press its entry in **Apps** and choose **Launch options**. These choices
apply to new sessions. See [services and containers](docs/shroot.md#services-and-containers).

If Linux processes unexpectedly disappear, tap **Process limit** in Phone
Control Panel to check whether Android restricts child processes.

Recipes include Debian, Ubuntu, Alpine, Fedora, Arch Linux ARM, openSUSE,
openKylin, Deepin, Manjaro ARM, Void, Armtix, NixOS and SteamOS ARM64.
See the [installer guide](docs/shroot.md#linux-installer) for desktop choices,
image sources, graphics and network settings.

**Update an existing environment:** updating the APK does not replace
`shrootkit-init` inside Linux. After refreshing the installer, run these
commands in the **User** or **Shell** console that owns the environment:

```sh
shroot list
sh ~/shrootkit --name debian --resume
```

Replace `debian` with the name shown by `shroot list`. Resume refreshes the
recipe's helpers and reruns package setup without importing a new root filesystem.
Omit `--gui` to keep the installed desktop. Use the same command to
[resume an interrupted installation](docs/shroot.md#resume-an-interrupted-installation).

For a Kubernetes lab, run a [k3s server](docs/shroot.md#k3s) and an agent
in separate Linux environments on the same phone.
For other workloads, see [what Shroot runs](https://github.com/mekhontsev/shroot#what-it-runs).

### Installed Apps In Start

Start discovers installed `.desktop` files; no manual shortcut is needed when
a package supplies one. Shroot entries come from registered environments.
For Termux applications, enable Termux external commands, grant MagicDesk
`RUN_COMMAND`, and install `xkeyboard-config` plus your graphical applications.
Use **Refresh** after installing packages.

Tap the active **Apps** tab to browse by source, such as Android, Termux or
Linux. For a native Termux desktop, choose **Termux** and open a session such as
**Xfce Session**. To browse a proot-distro installation, choose **PRoot** and
select its name. Only that distribution is queried, on demand.

Search follows the selected source. Switch sources to reuse the query, or
choose **All apps** for the combined catalog without starting PRoot guests.

Choose the destination and window mode as for Android applications. Launching an
existing entry returns to its window; **New window**, at the end of the context
menu, requests another instance for the selected Open action only,
subject to the application's rules.

X11 and Wayland share Android clipboard/file exchange, audio, interface scaling
and window hosting. Supported dialogs and popups can extend beyond their parent
in managed Desktop. An individual application's normal close preserves save
confirmation; force close is separate.

See [desktop entries](docs/desktop-entries.md), [audio](docs/audio.md),
[X11](docs/x11.md) and [Wayland](docs/wayland.md).

### Whole Linux Desktops

**Linux graphics** manages retained sessions and their viewers. X11 hosts a
window manager and screen; Wayland hosts a nested compositor. Closing a desktop
viewer retains the Linux session; **Stop** ends it. When a Linux desktop lives on
a virtual display, return through its display viewer in Android Recents rather
than a duplicate internal graphics window. Retained sessions are not saved
across MagicDesk process death or a phone reboot.

For a whole Linux desktop outside managed Desktop, select its display with
**Control input**. With MagicDesk's Accessibility key filter enabled, physical
keyboard chords such as **Alt+Tab**, **Alt+F4** and **Super/Win** go to Linux.
**Ctrl+Alt+Tab** remains the host display switch; power and volume remain Android
controls. Individual Linux windows inside managed Desktop keep MagicDesk's
window shortcuts.

**New command app** can create application, terminal or desktop launchers for
Termux/PRoot, Shroot, or an explicitly prepared root chroot. Custom entry scripts
must preserve the graphical and content-bridge contract.
See [custom launchers](docs/desktop-entries.md#custom-linux-entry-scripts).

### Using Your Existing Desktop Mode

Keep Samsung DeX or another compatible Android desktop shell and use MagicDesk
for Termux terminals and Linux applications. Open MagicDesk on that display,
choose **Apps**, and keep **Current** as the destination. Do not start MagicDesk
Desktop for this workflow. Android's host desktop manages the ordinary windows;
compatibility still depends on its display and input policy.

### Android Apps In Linux

In a full X11 or Wayland desktop hosted by MagicDesk, search the Linux menu
for **Android Apps** or run `magicdesk-android` in its terminal. You can also
give a package name, for example `magicdesk-android --fullscreen org.telegram.messenger`.
Approve the app in the MagicDesk viewer. Linux manages its window; Android
runs the app. Resizing changes the space available to the app. Press **F11**
to toggle fullscreen.

Copy and paste text between Linux and Android. To open a Linux file in an
Android app, drop it on the app's window and confirm in the viewer. MagicDesk
offers a copy to that app, not to an arbitrary field under the pointer.
In the other direction, drag a file or text out of an Android app that
supports cross-app dragging. Release it over a Linux drop target and confirm
the copy in the viewer. Files are copied into the Linux session.

To find apps by name in the Linux menu, enable sharing app names and icons
in **Settings → Linux graphics** before starting the desktop. This does not
grant access to any window.

If the app cannot open another instance, MagicDesk offers to move its existing
window. Closing the Linux window returns a borrowed task to Android. Closing
the whole viewer instead leaves the session running.

This works with native Termux desktops as well as Linux guests. It requires a
connected privileged service and firmware that allows private virtual displays,
task placement and input. Only use it with a desktop you trust.
See [how to open a window](docs/getting-started.md#open-android-apps-in-linux)
and [requirements and limits](docs/graphics.md#android-windows-in-linux).

### Linux Apps In Your Android Launcher

In **Apps** or Desktop's **Start**, long-press or right-click an installed Linux
application such as Mousepad, GIMP or Firefox:

- **Add to Home screen** pins a shortcut through your Android launcher, if
  supported. There is no APK to install.
- **Install launcher APK** adds an entry to the Android **app drawer**.
  MagicDesk builds and signs the small APK locally; Android confirms installation.

Both open the current Linux application without copying it or its environment.

Available on Android 11+ without managed Desktop. Ordinary Termux-hosted apps
need neither root nor Shizuku, and no MCP server is required. Other environments
retain their normal execution requirements.

Removing the shortcut or uninstalling the launcher APK leaves the Linux
application installed. If its source entry is removed, neither can open it.
See [Android launcher exports](docs/desktop-entries.md#android-launcher-exports).

### Linux And Native Capsules

A **Linux Capsule** is a distribution you can install, launch and uninstall
like any other Android app. Its APK provides the Shroot runtime and terminal;
on first launch it imports the distribution into the app's private storage. It uses the
phone's kernel and runs without MagicDesk, Shizuku or Android root.

Open **Terminal sessions > New session > Shroot environments**:

- For a [Linux Capsule](docs/capsules.md#create-a-linux-capsule), select a
  **User** or **Shell** environment and choose **Install Linux as an application**. MagicDesk
  supplies the initial backup. The original environment stays independent.
- For a [Native Capsule](docs/capsules.md#create-a-native-capsule), choose
  **Capsules > New Native capsule**. It includes mksh, curl and ssh, and runs
  compatible Android ARM64 programs without a distribution.

Either type can [move to another device](docs/capsules.md#data-and-updates)
with its signed APK, settings and data.

Android's UID, SELinux and seccomp protections apply to the Linux processes.
Even guest root cannot access another package's private data by default: this
is the real [Android application sandbox](https://source.android.com/docs/security/app-sandbox),
not merely Shroot's emulated guest permissions. Files and optional audio/graphics
connections require explicit grants; clients sharing an X11 server still share
its display authority.

In a Linux Capsule, choose a terminal, [desktop or graphical application](docs/capsules.md#startup)
on startup. Graphics use an approved MagicDesk connection. Open the viewer
from the capsule and return to the same terminal without ending Linux.
You can also [request Android apps](docs/capsules.md#optional-magicdesk-connection)
from a capsule's Linux desktop. Approve each app in the viewer.

For example, give a Linux image converter read-only access to a folder of photos
and write access to a separate output folder. It can read the originals and
write thumbnails that you can open directly in Android. The originals stay
read-only in Linux; there is nothing to import or export.

Use [**Shared folders**](docs/capsules.md#shared-folders) in a Linux
Capsule or a MagicDesk **User** or **Shell** environment. Connect Android
folders under `/mnt/android`, or make a Linux folder available in Android's
file picker. Two capsules can share a project this way without MagicDesk
running. Each side chooses its own access, read-only by default.
For a one-time copy, use Android **Share** and select the capsule.
You can save files or text without publishing any folder.

Linux applications can talk directly to **USB hardware** through standard
`libusb`, without Android-specific changes. Even a standalone Linux Capsule
could run tools for microcontroller programmers, software-defined radios,
lab instruments or specialized game controllers, depending on device support.

Open **USB devices** in a [Linux Capsule](docs/capsules.md#usb-devices) or
[Shroot environment](docs/shroot.md#usb-devices) to share selected models or
all devices authorized by Android. Each capsule needs its own permission.
The selection applies to new terminal and graphical sessions. You can plug
and unplug devices while Linux is running.

An APK for offline work can be built **without Android network permissions**.
For a network-enabled environment, [network settings](docs/capsules.md#network-access)
can publish a Linux service on the phone or explicitly allow other devices to connect.

See the [capsule guide](docs/capsules.md) for installation, backup and
updates, temporary web access, and optional MCP automation using the guest's AT-SPI2 bus.

### Linux Graphics Acceleration

ShrootKit can build Mesa inside Linux for **Adreno** (Turnip with KGSL) or
**Mali** (PanVK with Kbase). Choose `--gpu auto` to probe the available
hardware, or request `--gpu turnip` or `--gpu panvk` explicitly.
Depending on the desktop profile, the recipe also builds compatible KWin
or Weston components. Zink supplies OpenGL
over Vulkan; the embedded X11/Wayland host presents the result through Android. This does
not replace Android's graphics driver or require managed Desktop.

For Shroot X11 and Wayland sessions, **Settings > Linux graphics** offers **System
Vulkan (Venus)**. It uses the Android GPU driver without building a private Mesa.
Leave it off to keep the distribution's graphics profile.

Software rendering remains available. GPU admission uses capability probes,
not just the GPU name or kernel version. An APK update does not rebuild an
installed environment's Mesa: use the installer's resume option when updating
that stack. Hardware composition, video decoding and game compatibility are
separate capabilities. See [GPU setup](docs/shroot.md#graphics-drivers) and
[graphics integration](docs/graphics.md).

Flatpak and Snap GPU integration reuses that Mesa through local driver
extensions. An incompatible Flatpak runtime may need an explicitly requested
SDK build; the installer does not automatically build a second Mesa.
See [Flatpak GPU drivers](docs/graphics.md#flatpak-gpu-drivers).

Shroot graphical sessions also receive supported Android gamepads, including
buttons, axes, hotplug and rumble, through a launch-scoped bridge. Input follows
the focused host window. See [gamepad support and limits](docs/gamepads.md).

### Hardware Video Decoding

MagicDesk connects **VA-API** in Shroot to Android's MediaCodec so Linux
apps such as FFmpeg can use the phone's hardware video decoders. Compatible
builds of Firefox and Chromium can use the same driver with their sandboxes
enabled and no special launch flags.

ShrootKit installs the VA-API driver with **Turnip** or **PanVK**. To
[update an existing environment](#install-linux), run ShrootKit with
`--resume --gpu turnip` or `--resume --gpu panvk`. Updating the APK alone
does not install the driver.

**Settings > Linux graphics > Hardware video decoding for Shroot** is on by
default for User and Shell. Each Linux Capsule has its own switch under
**Linux settings**. Changes apply to new sessions. Support for VP9, H.264,
HEVC and AV1 depends on the device, application and
[video profile](docs/graphics.md#video-decoding).

### Linux Shell Components

An explicitly bound graphical session can contribute X11 dock/desktop windows
or Wayland layer-shell panels to a managed Desktop. Supported panels share work
areas and can control managed Android/Linux tasks through foreign-toplevel
management. **Separate** releases the binding without stopping the session.

Whole Linux desktops keep their panels inside their viewer. See
[shell layout](docs/shell-layout.md) and the
[Waybar example](scripts/examples/waybar/README.md).

## Shizuku Or Direct Root

Use [Shizuku or Shevery](docs/getting-started.md#privileged-service) to start
the privileged service without rooting the device. MagicDesk selects the first
installed manager in **Settings > Integrations** at startup. It does not switch
providers during a session.

On rooted devices, **Privileged service > Root (su)** starts the same service.
**Limits > Maximum access** controls what it can use:

- **Shell** (default) limits even a root-backed service to UID 2000.
- **Root** allows UID 0 only if the provider already has it.
- **App only** skips privileged startup. Authorized Termux tools still work.

Backend, package-list and limit changes apply on the next app start. See
[privilege boundaries](docs/privilege-modes.md).

## MagicDesk On A Computer With scrcpy

Create a MagicDesk virtual display, then view that existing display from a
computer with scrcpy. Replace `3` with its displayed ID:

```sh
scrcpy --display-id=3 --mouse-bind=++++ --shortcut-mod=rctrl
```

Applications still run on Android; scrcpy supplies video/input and has its own
connection requirements. This also works with independent tools without Desktop.
See [display setup](docs/getting-started.md#choose-or-create-a-display).

## Displays And Portable Workspaces

Phone Control Panel lists physical, wireless and owned virtual displays.
Displays, viewers and Desktop sessions have independent lifetimes.

### Portable Workspaces And Parking

Either **System** or **MagicDesk** can run directly on a display or on a
retained virtual display shown through a fullscreen viewer. **Desktop** at the
top of the control panel sets the default for new workspaces on all displays.
Each display row shows the actual window manager of its active desktop.
Changing the default leaves running and parked workspaces intact.

Choose **Start portable desktop** on the connected output. Disconnecting
the monitor or choosing **Stop showing** parks that live workspace without
moving or relaunching its applications. Reconnect and use **Show another
display...**, or select **Resume parked workspace** in **Settings → Session →
When an external display connects** to return it automatically to the same
output. **Control input** separately selects the source for phone-connected
keyboards and mice.

Parking is not persistence across app death. Do not use **Close desktop**,
**Remove display** or **Exit MagicDesk** to park a workspace.

### Viewing And Switching Screens

**Show another display...** shows a retained source on an output.
**Display Viewer** can also open as an ordinary application window.
With the Accessibility key filter active, **Ctrl+Alt+Tab** switches picture and
input together without moving applications. Ordinary viewer opening does not
claim input.

| Action | What remains |
| --- | --- |
| Close viewer / Stop showing | Source display, applications and Desktop |
| Close Desktop | Display, retained services and surviving independent app tasks |
| Remove owned display | Other displays and their sessions |
| Exit MagicDesk | Saved files/settings; owned live services and displays end |

Physical and foreign displays are never removed by MagicDesk. See
[getting started](docs/getting-started.md#choose-or-create-a-display).

## Automation

The optional MCP server and built-in `magicdesk` CLI share the UI's services:
state/events, display and window control, Android actions, terminals, graphics,
files, clipboard, themes, dialogs, notifications, APK updates and self-tests.
They work independently of Desktop where the operation permits it.

Linux sessions also expose [semantic UI automation](docs/automation.md#linux-scope)
through AT-SPI2, [typed D-Bus access](docs/automation.md#typed-d-bus), exact-argument
application launches and persistent guest consoles. Native Termux, Shroot and
PRoot use the same interface where guest services support it. Accessibility
activation has a separate opt-in; application flags remain explicit, and
application sandboxes are not disabled.

MCP is disabled by default. Local access, direct LAN access and
[remote access over SSH](docs/remote-mcp.md) have separate credentials and
grants. The full command catalog remains discoverable even when a
service is unavailable. The CLI needs neither an enabled MCP server nor Python.
Android App Functions and the external command API are separate opt-ins.

See [automation](docs/automation.md) and [external commands](docs/run-command.md).

## Downloads

- [Stable releases](https://github.com/mekhontsev/magicdesk/releases/latest):
  numbered APKs and their version-specific notes.
- [Development APK](https://github.com/mekhontsev/magicdesk/releases/download/development/MagicDesk-development.apk):
  rolling `develop` build published after required CI passes. It uses the same
  package and signing key as the stable build, so it updates the installed
  MagicDesk rather than installing a separate application. It can be less stable.

Development and external PRs target `develop`; verified releases use `main`.
See [contribution workflow](CONTRIBUTING.md#branches-and-releases).

## Requirements And Setup

| Use | Additional requirements |
| --- | --- |
| User console, settings, appearance and display inventory | Ordinary app access; no Shizuku, root or Shroot required |
| Termux terminals and graphics | Termux external commands, `RUN_COMMAND`; graphics also need XKB data |
| Files, Shell console, privileged capture and actions | Authorized shell/root service and operation-specific capabilities |
| Linux environments with Shroot | [Kernel and executor requirements](docs/shroot.md#requirements). User needs only app access; Shell needs the privileged service. |
| Android windows inside Linux | Full desktop session, visible viewer, privileged service and user approval |
| Windowed desktop | Privileged service, private virtual displays and input; no freeform requirement |
| Managed Desktop | Android 15+, privileged service, setup and working framework windowing |
| External output | Hardware/firmware exposing a usable Android secondary display |

Install the APK, open Phone Control Panel and configure only the integrations
you need. Use **Apps** or the terminal picker for independent tools. For managed
Desktop, complete **Settings > Device setup**, choose **Desktop → System**,
select the display and press **Start desktop**. Reboot only if setup requests
it, and restart Shizuku afterward.

Follow [Getting started](docs/getting-started.md) for the complete sequence.
On Android 11-14, use **Apps** for independent tools or
**[Windowed desktop](#windowed-desktop)** for a shared workspace.
See [device compatibility](docs/compatibility.md)
and [requirements by Android version](docs/runtime-api-levels.md#supported-contract).

## Input And Optional Features

**Control input** routes physical Android keyboards, mice and external
touchscreens independently of Desktop. Android retains layouts, repeat,
pointer acceleration, hover and multitouch. Touchscreens must be recognized
by Android; the phone's built-in touchscreen keeps its own routing.
The optional phone touchpad supplies a relative mouse; the normal Android IME
handles text. **Show keyboard on app display** requests the IME beside the app,
subject to firmware and keyboard support.

Desktop shortcuts and independent Linux-desktop key forwarding use the shared
key-only Accessibility service while their selected input target is active.
Android 14 external mouse routing needs a usable input viewport and matching
system pointer target; a visible cast display alone does not prove input support.

Phone-screen power, output timing, charge separation, cooling and recording audio
are separately probed optional capabilities. Their absence does not disable
unrelated tools.

## Keyboard Shortcuts

| Shortcut | Action during Desktop |
| --- | --- |
| `Win+D` | Show desktop / restore its previous layout |
| `Win+Up` | True fullscreen |
| `Win+Down` | Restore; press again to minimize |
| `Win+Left` / `Win+Right` | Snap to a half |
| Hold `Win` after Left/Right, then `Up` / `Down` | Corner, half or opposite corner |
| `Alt+Tab` / `Alt+Shift+Tab` | Switch exact tasks |
| `Ctrl+Alt+Tab` | Switch displayed screen and input |
| `Alt+F4` | Close active task |
| `Win+Backspace` | Android Back |
| `Win+L` | Lock phone |
| `Win+N` / `Win+Q` | Notifications / Quick controls |
| `Win+I` | Settings |
| `Win+Print Screen` | Screenshot |
| `Win+Shift+Print Screen` | Start/stop recording |
| `Ctrl+Space` | Next configured hardware-keyboard layout |
| `Win+/` | All shortcuts |

Pointer equivalents are available in taskbar/window context menus and Quick
controls. These are managed Desktop bindings; an independently controlled
[whole Linux desktop](#whole-linux-desktops) receives its own window shortcuts.

## Security

Use [private security reporting](https://github.com/mekhontsev/magicdesk/security/advisories/new)
for vulnerabilities instead of public issues or community chats.

Files and shell commands retain the selected service identity; Termux retains
its own. MagicDesk does not patch SystemUI or install a kernel module.
Shell and input automation grants allow broad control, not a category-isolated
sandbox. Accepted work may continue after a grant is revoked.

The direct LAN listener uses HTTP without TLS. Keep it on a trusted network
or VPN. For off-site access use [remote MCP over SSH](docs/remote-mcp.md),
which verifies the paired phone's TLS certificate. Do not expose the LAN
listener to the Internet. External command access has its own opt-in and
Android permission. Grant it only to trusted applications.

See [Security](SECURITY.md) and [Privilege boundaries](docs/privilege-modes.md).

## Community And Support

Use [r/MagicDesk](https://www.reddit.com/r/MagicDesk/) and
[Telegram](https://t.me/magicdesk_android) for discussions and user setups.
For reproducible defects, [open a GitHub issue](https://github.com/mekhontsev/magicdesk/issues)
with exact steps and a [Diagnostics report](docs/compatibility.md#creating-a-report).

## Diagnostics And Development

Reports omit user files, account data, notification contents and the installed
app catalog, but logs can contain filenames and package names. Review before
sending. Interactive self-tests certify their exact scenarios, not every firmware.

Build prerequisites and device checks are in [Contributing](CONTRIBUTING.md).
From a fresh clone:

```sh
git submodule update --init --recursive
./gradlew verifyDevelopment
```

When developing Shroot in `native/shroot`, build directly with Gradle; updating
the submodule would switch that checkout back to MagicDesk's recorded revision.

Native helpers currently target ARM64. Host builds do not replace device checks.

> Development uses iterative AI-assisted implementation and hands-on device
> testing. Independent review is especially important for privileged integration.
> See the [device-porting workflow](docs/ai-assisted-device-porting.md).

## Documentation

The [documentation index](docs/README.md) separates user guides, interfaces,
architecture and verification. Start with:

- [Getting started](docs/getting-started.md) and [workstation tools](docs/workstation-tools.md)
- [Linux installation and Shroot](docs/shroot.md)
- [Linux and Native Capsules](docs/capsules.md)
- [Terminal integration](docs/terminal-integration.md)
- [X11](docs/x11.md), [Wayland](docs/wayland.md) and [graphics](docs/graphics.md)
- [Automation](docs/automation.md) and [desktop entries](docs/desktop-entries.md)
- [Architecture](docs/architecture.md) and [compatibility](docs/compatibility.md)
- [Device coverage](docs/testing-backlog.md) and [Linux integration checks](tests/shroot/README.md)

## Project

- Author: [Dmitry Mekhontsev](https://github.com/mekhontsev)
- Package: `io.github.mekhontsev.magicdesk`
- Minimum APK SDK: 30; managed Desktop: 35; target SDK: 37
- License: [GNU GPLv3](LICENSE); see [licensing](docs/licensing.md) and
  [third-party notices](THIRD_PARTY_NOTICES.md).
