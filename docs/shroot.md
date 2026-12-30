# Linux in MagicDesk

Install an ARM64 Linux distribution, open its terminal, or run its applications
and desktop in Android windows. MagicDesk provides the console, launchers,
display and audio. [ShrootKit](https://github.com/mekhontsev/shrootkit) installs
the distribution. [Shroot](https://github.com/mekhontsev/shroot) runs its
programs on the phone's kernel. You do not need Termux, a VM or managed Desktop.

- [Install Linux](#linux-installer) or [resume an existing installation](#resume-an-interrupted-installation).
- [Open a terminal](#named-environments), [launch a graphical desktop](#graphical-connections) or [boot system services](#systemd-openrc-and-runit).
- [Connect Android folders or back up Linux](#android-folders-and-backups).
- [Open Android apps inside Linux](getting-started.md#open-android-apps-in-linux) or [install Linux as a separate Android app](capsules.md).

## Requirements

MagicDesk requires Android 11 or later. The bundled Shroot runs on ARM64
with Linux 5.4 or later. The selected executor must have access to the
[required kernel operations](https://github.com/mekhontsev/shroot/blob/v1.3.0/kernel-compatibility.md).
To check your device, run `shroot --probe` in the
[MagicDesk Console](getting-started.md#open-the-android-shell-console) you
intend to use. A managed Desktop is optional and requires Android 15 or later.

Choose an executor when opening the console:

| Console | When to choose it | Default Linux library |
| --- | --- | --- |
| **User** | Run under MagicDesk's own Android UID. No Shizuku or root required. | `$MAGICDESK_ROOT/linux` in MagicDesk's private app data |
| **Shell** | Use the configured privileged service. Normally Android Shell (UID 2000); called **Shell** even when the service runs as root. | `/data/local/tmp/magicdesk/linux` for UID 2000; `/data/local/tmp/magicdesk/root/linux` for UID 0 |

Install, resume and manage the distribution from the **same executor**. Two
environments called `debian` under User and Shell are independent. The picker
labels them accordingly; MagicDesk does not silently switch identity.

## Native Programs

Each executor and [Native Capsule](capsules.md#startup) has a separate
`$MAGICDESK_ROOT`. Its `native/home` is `$HOME`, its `native/usr` is `$PREFIX`
and `$PREFIX/bin` is on PATH after the bundled and Android tools. MagicDesk
keeps the distribution library in a separate `linux/` directory.

From **User** or **Shell**, run a trusted program in your console home:

```sh
chmod +x ./tool
./tool
```

In **User**, the bundled shell starts executable programs owned by the app
in its private data directory under Shroot's `--host` mode. This also works
for commands found through `PATH`. The target of a symbolic link matters:
Android commands and packaged tools such as `curl` still run directly.
In **Shell**, Android handles ordinary program launches directly by default. Neither
console puts the entire session under supervision.

Native Capsules use the same automatic launch path as **User**. Select
**Native Full** for a session or set `MAGICDESK_HOST=full` for one command.
Only MagicDesk consoles include the distribution management command.

To choose explicitly in **User** or **Shell**:

```sh
shroot exec --host=direct ./probe --verbose
shroot exec --host ./tool
shroot exec --host=full ./tool
MAGICDESK_HOST=full ./tool
```

For a standalone probe, `--host=direct` loads one ELF without a supervisor
or Shroot syscall interception. Android handles subsequent program launches
and `/proc/self/exe` identifies the loader. Use this to test a new binary
under the console's actual policy without updating the APK.

The program runs with that console's Android UID and access to its data.
It needs execute permission and a compatible ARM64 ELF. Use a static binary
or one built for Android with dependencies available on the device.
The APK does not supply a distribution libc. To select an installed loader
for an exact ELF interpreter name throughout a program tree:

```sh
shroot exec --host --interpreter /lib/ld-linux-aarch64.so.1 "$PREFIX/lib/ld-linux-aarch64.so.1" ./tool
```

Native packages can install `$PREFIX/etc/shroot/interpreters`: one absolute
ELF interpreter name, a tab and a prefix-relative loader per line. Empty lines
and lines beginning with `#` are ignored. Use at most 16 distinct names. Open
a new shell to load changes. An invalid file disables automatic private
launches until corrected; the shell and packaged tools remain available.
Registered loaders enable supervised private
launches in Shell too. They do not supply dependencies, virtualize Linux
paths or override Android restrictions. Use a distribution for software
that requires those paths or services.

The two supervised modes follow child launches and require the kernel support described
above. Use `--host` for ordinary tools: Android handles file operations
directly, and `/proc/self/exe` identifies the bootstrap. Choose `--host=full` if
the program itself starts Shroot or needs its own process image in proc.
Both keep the console's working directory and host files. Neither opens
a distribution, changes other commands in the session or isolates untrusted code.

For automation, [transfer the file](automation.md#file-transfers-and-updates)
using the same host console session that will run it. An upload alone
does not grant execute permission.

## Linux installer

Choose **Install Linux** in Phone Control Panel, Start or the console's
environment picker. The [wizard](getting-started.md#install-linux-with-shroot)
downloads the [latest ShrootKit release](https://github.com/mekhontsev/shrootkit/releases/latest)
and offers the distributions and desktop profiles it supports. Closing the
window does not stop installation.

For options outside the wizard, run the same installer in **MagicDesk Console**,
outside Linux. With standalone Shroot, use the Termux or ARM64 Linux host shell:

```sh
curl -fL --proto '=https' -o ~/shrootkit https://github.com/mekhontsev/shrootkit/releases/latest/download/shrootkit &&
    sh ~/shrootkit
```

Download first rather than piping the script into `sh`: the installer reads
your answers from the terminal.

The installer uses the library shown by `shroot --print-library`. User and
Shell consoles identify themselves with `MAGICDESK_CONSOLE=1`. Opening Termux
through MagicDesk does not change its installer host or library. Recipe
archives are verified before replacing files in `--downloads`; OCI images
are fetched by Shroot. DNS defaults to the Android network in MagicDesk and the
host's `resolv.conf` in standalone Shroot (`$PREFIX/etc/resolv.conf` in Termux).
Use `--dns preserve` to keep the image's resolver settings.

Choose a distribution, an environment name and a GUI profile. Run
`sh ~/shrootkit --list` for the current combinations by distribution,
or `--help` for noninteractive options. A recipe prepares Linux packages,
guest helpers and launchers; it does not open the desktop or boot system
services during installation.

Recipes are available for Debian, Ubuntu, Alpine, Fedora, Arch Linux ARM,
openSUSE, openKylin, Deepin, Manjaro ARM, Void, Armtix, [NixOS](#nixos)
and [SteamOS](#steamos-recovery-image).

| Goal | GUI profile |
| --- | --- |
| Terminal only | `none` |
| Individual windows | `apps`: Mousepad, Thunar and Xfce Terminal |
| Whole desktop | `xfce` for X11; `weston` for Wayland with Xwayland |
| KDE Plasma | `plasma` on Debian, Ubuntu 26.04 LTS, NixOS and SteamOS. Nested Wayland and X11 are separate sessions. The installer offers the X11 session only where the distribution still ships it. |
| Nested GNOME Shell | `gnome` on Fedora and Ubuntu 26.04 LTS. Enable **Start system services** in Launch options. This uses [GNOME Shell's nested development kit](https://github.com/GNOME/gnome-shell/blob/gnome-50/docs/building-and-running.md#running-a-nested-instance), not a full login session. Start it as an ordinary Linux user. |

[Plasma 6.8](https://kde.org/announcements/plasma/6/6.8.0/) supports X11
applications but not an X11 desktop session. Its stock KWin needs a compatible
render device for nested Wayland. On Fedora, Arch and Tumbleweed, install
individual KDE applications with the package manager. These recipes do not
offer a Plasma desktop.

For example, to install Debian with Xfce:

```sh
sh ~/shrootkit --distro debian --name work --gui xfce
```

Use `--protocol x11|wayland|both` for individual application entries; this
does not change the desktop's protocol. With `--resume --gui keep`, omitting
the option keeps the existing entries; specifying it changes only entries for
installer-managed apps. It does not add a GUI to a console installation.
New environments use the host's locale and time zone when available: Android
settings in MagicDesk and Termux, Linux settings on an ARM64 Linux host.
The font default follows the selected locale
(CJK fonts for Chinese, Japanese and Korean); SteamOS keeps its supplied fonts.
When first adding Plasma, the recipe disables automatic guest locking unless
the guest already configures it. Resuming an installed desktop does not change
its lock settings. Android's lock and the user's KDE settings are unchanged.
`--create-user NAME` creates a guest account with a **locked** password. To
use it for a desktop that locks, set its password inside Linux as guest root
with `passwd NAME`, then choose that user in [Launch options](#systemd-openrc-and-runit).
In the graphical installer, **Use this account by default** selects the new
account for MagicDesk launches only after installation succeeds. Creating an
account does not grant passwordless sudo or change an existing session.

**DNS** in the wizard's **Settings** step applies to a new Linux environment,
not the Android connection used to download ShrootKit or the image.
**Current network** (`--dns auto`) copies the executor's Android DNS addresses
once; it does not follow later Wi-Fi or VPN changes. Android Private DNS cannot
be copied this way. **Keep image DNS** (`--dns preserve`) keeps the image's
resolver, which must work on your network. **Manual** accepts one to three
comma-separated IPv4 or IPv6 addresses. No public resolver is selected for you.

If preflight fails before the environment is created, change **DNS** on the
error screen and choose **Retry**. Continuing an existing installation keeps
its resolver. To refresh an inactive environment after changing
networks, use `magicdesk linux dns work system --replace` in its MagicDesk Console.
On an IPv4-only network, Void's package downloads can be limited to IPv4 with
`FORCE_IPV4=1 sh ~/shrootkit --distro void`.

### Resume An Interrupted Installation

If the wizard offers **Retry**, it can [resume a partial installation](architecture-services.md#linux-installer)
when the installer reports it is safe to do so. To resume manually, use the
saved installer in the original console. To refresh the recipes first,
repeat the [download command](#linux-installer). Replace `work` with the
environment name shown by `shroot list`:

```sh
shroot list
sh ~/shrootkit --name work --resume
```

Resume detects the installed distribution, reruns package setup and refreshes
recipe-owned helpers (including `shrootkit-init`) and launchers. It does not
redownload the rootfs, replace user launchers or reset the saved DNS. Package
setup may still need network access. Do not pass `--image` or `--dns` with
`--resume`. Resume does not upgrade the distribution to another release.
For example, to add Plasma
on Debian with [automatic GPU selection](#graphics-drivers), run
`sh ~/shrootkit --name work --resume --gui plasma --gpu auto`.

Closing a console **window** retains the PTY: reopen **Terminal sessions** to
return to the running installer. **End session**, process death or APK
replacement ends the PTY; use `--resume` in a new console in that case.

### NixOS

```sh
sh ~/shrootkit --distro nixos --name nixos --gpu software
sh ~/shrootkit --name nixos --resume --package ripgrep
```

The recipe imports the NixOS 26.11 ARM64 LXC image, registers the Nix store and prepares a
system generation with `nixos-rebuild boot`; this does **not** boot PID 1.
Plasma is the default desktop. Software graphics uses the distribution's Mesa.
KWin versions with QPainter can use the packaged compositor for software rendering;
OpenGL-only versions need the nested Wayland adaptation even for llvmpipe.
Packages absent from the binary cache may need compilation.
With `--gpu auto`, `turnip` or `panvk`, the installer runs Vulkan enumeration with
the candidate driver's own profile before selecting the generation. Only
`auto` falls back to software if the GPU is unavailable. A build or download
failure leaves the existing generation selected.

Edit `/etc/nixos/configuration.nix` for your settings. The installer owns
`/etc/nixos/magicdesk.nix`. If your existing configuration does not import
`./magicdesk.nix`, the installer asks you to add it rather than rewriting your
configuration. Resume accepts Nixpkgs attribute names and retains the saved
protocol and build-job count unless overridden. Manage old Nix generations
with Nix tools; `--cache clean` is not Nix garbage collection.

### SteamOS Recovery Image

```sh
sh ~/shrootkit --distro steamos --name steamos --yes
```

Allow **about 35 GB free** during conversion and import. The recipe uses
Valve's **ARM64 Steam Frame** recovery image, not the x86 Steam Deck image. It
does not mount or flash any Android partition. By default it keeps the supplied
applications, updates packages from Valve's configured repositories and adds
Plasma launchers with automatic GPU selection. After setup, refresh **Apps**
and select **Plasma Desktop (wayland)** or **Steam**.

`shroot login steamos` opens the supplied `steamos` account; use
`shroot login steamos --user root` for guest administration. For an x86 Linux
game using Valve's FEX tool, set Steam's **Properties > General > Launch
Options** to `magicdesk-steam-game %command%`. This selects the prepared
graphics environment without replacing Valve's files. It is not a guarantee
for every game or Proton configuration.

Verified downloads remain in `~/downloads` unless you choose `--downloads DIR`.
If conversion fails, the console prints the retained work directory. If the
environment was imported but package or graphics setup failed, use
`sh ~/shrootkit --name steamos --resume --gui plasma --gpu auto`.

### Graphics Drivers

To change the graphics profile of an existing environment, run
`sh ~/shrootkit --name work --resume --gpu auto` in its original console.
Replace `work` with the environment name and `auto` with the desired mode:

| Mode | Selection |
| --- | --- |
| `auto` | Try Adreno first, then Mali if KGSL is inaccessible. Use software if neither device is accessible or the selected driver fails Vulkan enumeration. |
| `turnip` | Adreno with access to `/dev/kgsl-3d0` (KGSL). |
| `panvk` | Mali with access to `/dev/mali0` (Kbase). |
| `software` | Use the distribution's software renderer. |
| `keep` | Keep the installed driver. |

SteamOS defaults to `auto`. Explicit hardware requests fail instead of
switching drivers. Download and build failures are always reported.
See [ShrootKit's graphics profiles](https://github.com/mekhontsev/shrootkit#graphics-profiles)
for driver sources and verification status.

For X11 and Wayland, MagicDesk can instead use [Android's system Vulkan driver through
Venus](graphics.md#renderer-and-gpu-settings) without rebuilding the distribution.

Allow several GB for a driver build. `--jobs N` controls parallelism for Mesa,
KWin, Weston and Nix builds (1–8, default 4). A failed build retains the previous
profile; successful changes apply to **new** launches. Turnip and PanVK build
private Mesa libraries inside Linux without replacing Android's drivers.
Flatpak and Snap use their own graphics packages; see
[Flatpak GPU drivers](graphics.md#flatpak-gpu-drivers) and
[Snap GPU drivers](graphics.md#snap-gpu-drivers).

## Named Environments

Choose **Terminal sessions > New session > Shroot environments**, select the distribution,
then **New session** to open a Linux login shell. If Termux integration is
enabled and standalone Shroot is installed there, the picker can also ask
Termux to open its own environments without copying them into MagicDesk.

Choose **Environment defaults** in the same menu to set the Linux user and
whether new sessions should [start system services](#systemd-openrc-and-runit).
MagicDesk saves these choices for the selected executor and store, not for
every distribution with the same name. They do not change manual `shroot`
commands, installation or maintenance.

Alternatively, in **MagicDesk Console**:

```sh
shroot list
magicdesk linux inspect work
shroot login work
```

Run Linux commands such as `apt` in that login shell. Use `exit` to return to
MagicDesk Console. To run a single command instead, use
`shroot exec work /usr/bin/id`. Each launch starts its own process tree.
For `exec`, `run` and `login`, put launch options before the program. After
the program name, arguments belong to the program. Use `--` to end options
explicitly, for example before a program name starting with a dash.
Use `magicdesk linux launches work` to list active IDs and `magicdesk linux stop work ID` to
cancel one. Stopping a launch does not remove the environment.

**Shroot environments** shows environments with
active launches first. The green dot and number count live Shroot launches,
not windows or processes. Reopen the picker to refresh the snapshot.

For a live view, select
the environment, then **Running launches > [launch] > Visualize**. This action
appears for launches that advertise activity support. It opens a separate
window using the same executor. No Desktop, guest package or restart is needed.
The page uses the system WebView offline. Pause freezes the view, not Linux.
Switching to a console keeps observation active without drawing in the
background. Returning restores the last 20 seconds of history. Close the
viewer to release the observer without stopping Linux.

Each view covers one supervisor, not inferred nesting levels. The five rings,
outside in, show ptrace, seccomp notifications, shared-memory requests and
replies, and file worker activity. The central **SVC** count and white ticks
track new site publications during observation. The waves represent activity
in each sample, not reconstructed paths of individual calls. The table shows
the last contributing thread ID, totals since attachment (**Σ**) and rates
over the last second (**Δ/s**). **FS** is mean
elapsed time per worker step, not end-to-end syscall latency. Select a row to
toggle its contribution to the drawing and the 20-second history.

To record instead, use the owning console (one observer per launch):

```sh
store=$(shroot path work)
shroot launches "$store"
shroot observe "$store" LAUNCH_ID > activity.jsonl
```

Replace `LAUNCH_ID` with the full ID. Stop recording with Ctrl+C. Open the
standalone [viewer](../app/src/main/assets/shroot-activity.html) as a local
HTML file and select the recording for playback.

`shroot` uses the same native commands in User, Shell and standalone Termux.
`shroot list` returns JSON; `shroot path work` prints only the store path.
When creating a Linux shortcut, select **Shroot** and choose the installed
environment from the list, or select **Enter environment path** and enter
the absolute path printed by `shroot path work` in the owning executor.
Both choices launch the same instance with the same settings.
Use `magicdesk linux --help` for Android-specific commands in a User or Shell
console. These use the calling console's identity, not a global selected guest.
Normal launches still attach the folders and services selected for that store.
Plain `shroot install` preserves the image's resolver by default. ShrootKit
requests Android DNS explicitly and installs it before publishing the new name.

`shroot --print-library` shows where the selected executor stores Linux.
Start discovers applications from that executor's default library; pointing a
CLI command at a different directory does not register it in Apps. For
manual image installs, offline imports and the full command reference, see
[Shroot environment libraries](https://github.com/mekhontsev/shroot/blob/main/library.md)
and [images and attachments](https://github.com/mekhontsev/shroot/blob/main/images.md).

### USB Devices

In **Terminal sessions > New session > Shroot environments**, choose a distribution
and open **USB devices**. The setting applies to new launches of this
environment, including graphical applications, desktops and services.

- Leave everything unchecked to disable USB sharing (the default).
- Select models by vendor and product ID to share authorized devices of those
  models. This includes identical units, not just one bus address.
- Select **All authorized devices** to include any model, including devices
  authorized after launch.

The saved selection is not an Android permission. Use **Grant access** for
a connected device if needed, including after reconnection. Android can
require consent again. A running session with a matching selection sees
devices appear and disappear without restarting. Check discovery with
`lsusb`. Android supplies read/write handles; a program requiring a strictly
read-only handle cannot use that grant.

Requires USB host support. For Termux, launch a new Shroot session from
MagicDesk with a standalone Shroot that supports `--usb-provider`. Starting
the CLI outside MagicDesk does not use these settings.
[Linux Capsules](capsules.md#usb-devices) manage their own selection
and Android permissions.

### Android Folders And Backups

Choose **Shared folders** on a User or Shell environment in **Shroot environments**.
**Connect Android folder** mounts a selection under `/mnt/android` in new
sessions. **Share Linux folder** makes an existing Linux directory available
in Android's file picker. Shell folders need the original command service
identity; User folders do not. **Phone storage (/sdcard)** is a separate,
optional native mount of the current profile's shared storage. See
[Shared folders](capsules.md#shared-folders)
for access modes, revocation and sharing between capsules.

If you may need to roll back MagicDesk, back up the distribution **before
updating**. The first launch upgrades supported storage metadata in place
when needed. An older engine may not read the upgraded store. If the upgrade
reports a busy store, stop other sessions using it or its shared base and retry.

To move or back up a distribution, stop its launches first. In the owning
MagicDesk Console, use a destination writable by that executor:

```sh
shroot backup work ~/work.tar.zst
shroot restore ~/work.tar.zst --name restored
```

MagicDesk releases idle Android file-picker helpers for that environment before
backup, APK export, removal, offline DNS changes or `shroot maintain STORE`.
You do not need to unpublish folders. Let active file operations finish and
close editors before backing up. Already opened file descriptors remain valid.

To bring an environment from Termux, run the backup in Termux, transfer the
archive to a location readable by the chosen MagicDesk executor, then run
`shroot restore` in its **User** or **Shell** console with that path.

The same archive can be loaded as a Linux ARM64 image with
`docker load -i work.tar.zst`. It preserves guest files and metadata, not
externally mounted Android folders or their access grants. Do not copy individual files out of the backing
store as though it were a rootfs. To install the environment as an independent
APK with its own Android UID, see [Linux Capsules](capsules.md).

### Android Command Access

Ordinary launches do not give guest programs access to MagicDesk commands.
To enable the [command channel](automation.md#linux-command-access) for one launch:

```sh
shroot exec work --magicdesk magicdesk get_state
```

For automation from outside Linux, MCP's `guest.list` and `guest.inspect`
describe installed environments; `guest.launches` and `guest.stop` address
running launches. Disconnecting the client does not stop its work.

## Graphical Connections

1. In Control Panel, select the destination display and open **Apps**. Press
   **Refresh** after installing a distribution or changing its packages.
2. Choose an application to open an individual window, or an entry such as
   **Xfce Desktop** or **Plasma Desktop (wayland)** for a whole desktop in one
   viewer. You do not have to start an X server or compositor on Android by hand.
3. To reopen a retained desktop, open its viewer from **Linux graphics**.
   Closing the viewer does not log out Linux; use the desktop's logout action
   to end the session.

MagicDesk supplies the authenticated X11 or Wayland connection, audio and
focused [gamepad input](gamepads.md). Linux supplies the applications,
session D-Bus and desktop packages. The selected executor admits connections
from its own UID and hands the connected sockets to MagicDesk; the X11 server
or Wayland compositor does not need the Shell executor's privileges. For display and audio setup, see
[X11](x11.md), [Wayland](wayland.md) and [Linux audio](audio.md). A separate
Linux Capsule connects through [Connect to MagicDesk](capsules.md#optional-magicdesk-connection).

To launch a graphical application from the command line, open a terminal
inside the Linux desktop. A separate `shroot login` shell does not inherit
the desktop's X11 or Wayland connection.

## Services And Containers

### Systemd, OpenRC and runit

By default, MagicDesk starts the program directly as the image's configured
user. Set **Environment defaults** under **New session > Shroot environments**
after selecting the environment. To override just one launch entry:

- For the console, choose **Terminal launch options** in that same menu.
- For an application or desktop, long-press its entry in **Apps** and choose
  **Launch options**.

The two settings inherit independently:

- **Linux user** selects the account for the program, desktop or terminal.
  Leave it blank to inherit, or enter a name or UID, optionally with a group
  (for example `alice` or `1000:1000`). This does not change the Android UID.
  For a Plasma desktop that locks, choose an account whose password you know.
- **Start system services** boots the installed systemd, OpenRC or runit, then
  runs the program as the chosen user. For example, enable it on the Ubuntu
  Xfce entry to use Snap services from that desktop. **Do not start services**
  selects a direct launch even when the environment default is to boot.
  It does not stop any running services.

Changes apply to the **next new session**. Reopening
a window or attaching to tmux does not apply them. Start a service boot in an
idle environment; a second entry does not join an existing init session.
The boot uses a private guest network by default; a saved offline or bridge
policy still applies. When the selected program exits, its service boot shuts down.

For a booted root console, first enter the guest from MagicDesk Console:

```sh
shroot login work --user 0:0 --network routed
```

Then, **inside Linux**:

```sh
exec shrootkit-init
```

If the helper is missing, [resume the recipe](#resume-an-interrupted-installation)
in the original MagicDesk Console. The distribution must supply its init
packages (for example `systemd-sysv` and `dbus` on Debian, or `openrc` and
`openrc-init` on Alpine). Installed services and their data persist across
boots. Shut down **inside the booted guest** with `systemctl poweroff`,
`openrc-shutdown --poweroff now` or `runit-init 0`, respectively. Exiting the
root console alone restarts its shell; it does not power off Linux or Android.

### Network Modes

For an ordinary terminal or application, select its User or Shell environment
in **Shroot environments > Network**. Choose Android networking, no external
network, or port forwarding. For example, forward phone port 8080 to guest port
80 to reach a guest web server. UI rules listen on phone loopback unless you
allow connections from other devices. Saving changes affects new launches only.
See [network access](capsules.md#network-access) for Android permissions.

For guests that configure their own network topology, such as Docker or k3s,
use an explicit routed launch as above. For CLI port syntax, addresses, VPNs
and TUN/TAP support, see [Shroot networking](https://github.com/mekhontsev/shroot/blob/main/networking.md).

### Docker And Podman

Install the engine and its guest-side dependencies **inside Linux**. A routed
service boot prepares the private runtime filesystems needed by container
engines. For Docker's nftables backend, install the distribution's `nftables`
package so the daemon can find `nft`. In SteamOS with Docker already running,
try an ARM64 Alpine container:

```sh
docker run --rm -it --platform linux/arm64 alpine sh
```

Guest root is not Android root. For rootless Podman, configure the guest
account's subordinate IDs and install the UID-map helpers and `slirp4netns`.

### K3s

Boot Debian or Alpine with [`shrootkit-init`](#systemd-openrc-and-runit) and
`--network routed`. In the **booted guest root console**, make sure `curl` is
installed (`apt install curl` on Debian or `apk add curl` on Alpine), then install k3s:

```sh
curl -fL https://get.k3s.io -o /tmp/install-k3s.sh
sh /tmp/install-k3s.sh server
k3s kubectl get nodes
k3s kubectl get pods -A
```

On later boots, start the same environment and init session. Its enabled
systemd/OpenRC service reuses the datastore, credentials and local volumes;
do not reinstall k3s. Check `systemctl status k3s` or `rc-service k3s status`.

## Boundaries

Use trusted images. Linux guest root can administer its distribution, but
cannot grant itself additional Android permissions. Environments sharing an
Android executor are **not a security boundary for mutually untrusted code**.
A [Linux Capsule](capsules.md) gives one distribution an independent
Android app UID. Neither mode uses a VM or a separate kernel. Android can
still stop processes; see **Process limit** in Control Panel before starting
a desktop or long-running service.

## Coverage And Limits

A distribution recipe is not a guarantee that every application, GPU or
desktop service works. Software rendering, a successful hardware probe and
actual accelerated output are distinct results. A headless browser test does
not check presentation, input or sound. Keep the browser sandbox enabled.

See [what Shroot runs](https://github.com/mekhontsev/shroot#what-it-runs) for
workload examples. To check the installed APK, follow the
[installer and environment workflows](../tests/shroot/recipe-workflows.md).
