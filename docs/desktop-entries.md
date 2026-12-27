# Desktop Entry Files

MagicDesk reads `.desktop` files from `/storage/emulated/<userId>/Desktop` and from
directories opened in built-in Files. It supports a bounded subset of the
[freedesktop Desktop Entry specification](https://specifications.freedesktop.org/desktop-entry/latest/)
for folder links, web links, Android applications, Android-shell commands,
Termux commands and Linux launch recipes.

- [Command entries](#command-entries)
- [Recent Launches](#recent-launches)
- [Execution Status](#execution-status)
- [Android applications](#android-applications)
- [Android Launcher Exports](#android-launcher-exports)
- [Window modes](#window-modes)
- [Launch precedence](#launch-precedence)

## Command entries

The smallest executable entry is:

```ini
[Desktop Entry]
Type=Application
Name=List processes
Exec=ps -A
Terminal=true
```

The built-in **New command app** editor creates this same format from the
Desktop or Files background menu and from the Console toolbar. Creating an app
from Console preselects that Console's User, Shell or Termux backend and its
current directory. An executable file or shell script can prefill the editor
through **Add as terminal app**. Ordinary command entries are stored under
`/storage/emulated/<userId>/Desktop` and appear in Start. Linux launchers use the save
locations described below; all remain editable Desktop Entry files.

To browse installed PRoot applications, open the **Apps** source picker and
choose **PRoot**, then one distribution. MagicDesk reads its
applications and desktop sessions through an isolated login as the default
guest user. This uses Bash, find, awk and base64 inside the guest. Browsing
does not create shortcuts or grant command access. Use the editor to save a
custom launcher, choose a different user or change the command.

Select **Linux (Termux)** to create a guest launcher. **PRoot** lists installed
proot-distro environments only when selected, through the configured Termux
application's `RUN_COMMAND` service. **Custom script (chroot or other)** instead
accepts the absolute path of an executable entry script. **Linux (Shell)**
uses the same script contract through the authorized command service;
**Linux (User)** uses MagicDesk's app UID without that service. All offer
**Terminal** (an empty command opens the guest login shell), **Graphical application**,
or **Linux desktop**, with an X11/Wayland protocol selector for graphics.
Enter a command already installed in that environment.
The optional working directory is inside Linux, not Android or Termux.
**Allow control of MagicDesk and Android** explicitly enables the shared
[command channel](automation.md#linux-command-access) for guest-runtime and PRoot
recipes. Terminal, individual application and whole-desktop presentations use the
same option, for X11 and Wayland alike. The recipe contains only the opt-in and
dynamic client mapping, never a saved credential. Native Termux commands may use
`magicdesk-connect -- COMMAND ARG...` directly. Prepared entry scripts own their
client mapping instead of receiving an assumed rootfs layout from the picker.
**Linux user** optionally selects an existing guest account through `--user`;
leave it empty for the launcher's default (`root` inside PRoot, not Android root). No
account is created and no password is stored in the launcher.

Termux Linux entries are saved in the selected Termux environment's
`${XDG_DATA_HOME:-$HOME/.local/share}/applications/magicdesk-NAME.desktop`,
so the editor and shared launch services need Termux integration, not MagicDesk's
shell/root service or Desktop. A custom chroot script may separately require
root authorization for its own setup and entry. User and Shell Linux entries
are saved as ordinary Desktop files, without Termux. These custom entries need
shell file access to save, independently of their launch executor. An XKB
directory from the prepared environment can override the built-in keyboard data.
Start refreshes after saving; Recent retains the launch recipe and its selected
executor, including the package identity for Termux. Identical saves do not
create duplicates, and a different entry with the same name is not overwritten.
These launchers use ordinary
`Exec`, `Terminal`, `X-MagicDesk-Graphics` and `X-MagicDesk-GraphicsMode`;
PRoot and custom scripts use their selected executor, not a separate command backend.

**Shroot** selects a named environment or an explicitly prepared
store through the selected User or Shell executor. Each has its own library.
Identical distribution names do not identify the same installation. Shroot shares
the terminal/application/desktop, user and directory controls. Named environments
also publish installed application entries to Start; see
[Shroot environments](shroot.md#named-environments). The selected store
identity belongs to the recipe, not to a global current distribution.
For managed Shroot entries, **Launch options** can override the recipe's user
and the [environment defaults](shroot.md#systemd-openrc-and-runit). The
resolved account and service startup are part of the command checked for
graphical reuse and display auto-launch approval. The `X-MagicDesk-Shroot*`
fields describe the saved recipe. Replacing `Exec` in a text editor makes it
an ordinary command; MagicDesk does not parse shell code to infer a recipe.

Long-press or right-click a user-created Termux shortcut in Start and select
**Delete shortcut**. Confirmation removes the `.desktop` file and its entries
in both Recent histories, not the installed program, distribution or running
sessions. Package-installed Termux launchers do not offer this action.

For PRoot, the installed `proot-distro` must support `list --quiet` and `login --isolated`.
Graphical launches need `dbus-run-session` in the guest. The PRoot adapter passes
its allocated `DISPLAY`, binds the session's private Xauthority and shares the
X11 socket via `--shared-tmp`. Wayland instead binds its private runtime directory
at `/tmp/magicdesk-wayland` and supplies an absolute guest `WAYLAND_DISPLAY`.
Each graphical launch gets its own D-Bus session
and temporary `XDG_RUNTIME_DIR`. This is not a security sandbox. Arbitrary
Android file arguments are not mapped into the guest; the editor hides file
associations for these recipes. PRoot and prepared entry scripts retain their
external distribution setup. Shroot supplies its own environment catalog and
installed-application discovery through the [guest runtime](shroot.md).

### Custom Linux Entry Scripts

Audio is independent of the selected graphics protocol. When
`MAGICDESK_AUDIO_PIPEWIRE` and `MAGICDESK_AUDIO_PULSE` are present, an entry script
can bind these socket paths into its guest and set `PIPEWIRE_REMOTE` and
`PULSE_SERVER=unix:PATH` to the guest paths. Preserve the two `MAGICDESK_AUDIO_*`
guest paths for nested desktop sessions. Shroot's CLI supplies abstract-socket
routes itself. See [Linux audio](audio.md) and the prepared chroot example.

The script is an entry adapter for an already prepared environment, not a
container installer. It runs as the selected User, Shell or Termux identity and
receives:

```text
/absolute/entry-script [--user NAME] [--work-dir /guest/path] [-- PROGRAM ARG...]
```

Options are omitted when their fields are empty. A terminal with no command
omits `-- PROGRAM ARG...`; the script should enter the guest's login shell.
Otherwise, run the supplied argv inside the guest without reparsing or joining
it as shell text. A terminal command uses `/bin/sh -lc`. For graphics,
`/tmp/magicdesk-guest-files --session PROTOCOL --files --` prepares the
login environment, temporary runtime directory and D-Bus session. The final
command uses `/bin/sh -c` so it inherits those settings. Forward the whole
argument vector, including any settings helper.

For X11, the script inherits the dynamically allocated `DISPLAY` and private
`XAUTHORITY`, `MAGICDESK_X11_RUNTIME` and `MAGICDESK_X11_TMPDIR`. It must expose the X socket and authorization file to the guest,
adjusting guest paths if necessary, and preserve those values across any
explicit privilege change. Do not use a fixed display number or disable X
authentication. The script owns mounting, root authorization and matching
cleanup; retain the launched process lifetime rather than detaching it.
Graphical Linux scripts must also bind `MAGICDESK_GUEST_FILES_HELPER` at
`/tmp/magicdesk-guest-files`, bind their protocol's runtime directory at
`/tmp/magicdesk-x11` or `/tmp/magicdesk-wayland`, and pass `MAGICDESK_GUEST_FILES_SOCKET` and
`MAGICDESK_GUEST_FILES_TOKEN` to the supplied guest command. Start that command
after selecting the guest user. The helper reads exported files with the same
credentials as the application; imports use the session's shared content
directory. The Linux editor emits `X-MagicDesk-FileEnvironment`, an explicit
environment/user identity retained in Recent and used to isolate launch correlation.
This is a MagicDesk desktop-entry extension, not a freedesktop standard key.

The [guest runtime](shroot.md) uses ordinary User or Shell entries with a
prepared store owned by that executor. Its X11 and Wayland recipes declare
`X-MagicDesk-GraphicsConnection=routed`: explicit guest addresses connect through
the captured executor's admission endpoint, without requiring an app-private
host path inside that namespace. `inherited` selects a single Wayland connection.
The default `auto` mode retains the selected executor's ordinary transport.
Connection choice, file-environment identity and executor authority are separate;
neither key requests root or starts a Desktop session.

Individual-application recipes also use the [Linux appearance](linux-appearance.md)
helper. When `MAGICDESK_APPEARANCE_HELPER` is present, bind it at
`/tmp/magicdesk-linux-settings` and forward `MAGICDESK_APPEARANCE_SOCKET` and
`MAGICDESK_APPEARANCE_TOKEN` to the guest command. Whole Linux desktop recipes
keep their own settings provider.

Wayland scripts inherit `WAYLAND_DISPLAY` and `MAGICDESK_WAYLAND_RUNTIME` and
must expose the corresponding socket at the absolute guest `WAYLAND_DISPLAY`.
Named sockets are available through Termux or the explicitly selected root
executor's [Wayland broker](wayland.md#root-guest-connections). UID-2000 shell
clients use the single-connection FD path unless the recipe selects the explicit
guest-runtime routes described above. The chroot example below supports
both X11 and Wayland, without changing the compositor's app UID.

MagicDesk does not implicitly switch its privileged backend, mount a rootfs,
or store passwords. Interactive authentication can use terminal mode; graphical
entry scripts must arrange authorization without a terminal prompt.

See [`chroot-entry.sh`](../scripts/examples/chroot-entry.sh) for a root-only
prepared-rootfs example with launch-scoped mounts. MagicDesk never acquires root
on an individual recipe's behalf. Both PRoot and chroot use this guest file
contract; ordinary Termux applications do not need it.

Fixed-purpose scripts can be used directly as ordinary User, Shell or Termux command
entries, with optional X11 or Wayland presentation. They need the option/argv contract only
to use the Linux editor's shared user, directory and command fields.

`Exec` is limited to 4096 characters and cannot contain a NUL character. `%%`
represents a literal percent sign. MagicDesk expands these standard field
codes:

- `%f` and `%u`: the first supplied local file or URI.
- `%F` and `%U`: every supplied local file or URI as separate arguments.
- `%c`: the entry's display name.
- `%i`: `--icon` followed by the configured icon, when present.
- `%k`: the absolute path of the `.desktop` file, when known.

Files can be supplied by dropping one or more Desktop or Files items onto an
executable `.desktop` item containing `%f`, `%F`, `%u`, or `%U`. If an entry is
opened normally without supplied files, those file and URI fields are removed.
Expanded values are shell-quoted individually. Multi-value codes must occupy a
complete argument. Unknown codes, malformed quoting, and an expanded command
over the size limit reject that launch.

An executable entry placed directly in `/storage/emulated/<userId>/Desktop` can also
act as an **Open with** target. It must accept at least one file or URI field
code and declare the standard semicolon-separated `MimeType` list:

```ini
[Desktop Entry]
Type=Application
Name=View text
Icon=utilities-terminal
Exec=/system/bin/cat %f
MimeType=text/plain;application/json;
Terminal=true
```

Exact MIME types, major-type wildcards such as `image/*`, and `*/*` are
supported. Matching is case-insensitive. Entries without `MimeType` do not
clutter the chooser. A command selected this way is a one-time launch target;
the chooser's **Always** action remains limited to Android activities because
it writes Android's real preferred-handler record rather than a MagicDesk-only
association.

Non-graphical commands without field codes use raw shell syntax by default,
including pipes, redirections and command separators. `X-MagicDesk-ExecSyntax=argv`
selects literal arguments; graphical presentation always uses that argument mode.
A literal percent must be written as `%%` in either mode.

`Terminal` selects how the command is presented:

- `Terminal=true` opens MagicDesk Console using the selected User, Shell or
  Termux PTY transport.
- Missing or false `Terminal` starts graphical presentation when configured, otherwise
  runs the command in the background. Launch completion or failure is reported
  through the calling UI or automation result.

An entry without an explicit backend uses Shell, the authorized command service:

```ini
X-MagicDesk-ExecBackend=shell
```

Select `X-MagicDesk-ExecBackend=app` for User execution without privileged access.
User and Shell run MagicDesk's bundled mksh with `-c`, under the app UID or
active service identity respectively. Each retains its own HOME, tools and Linux
library; a failed command never switches backend. This entry-level default is
independent of the saved executor selected for new interactive consoles.
With `Terminal=true`, the command opens in MagicDesk Console. Background commands use
the same interpreter without interactive history or terminal startup hooks.
The Android tool directory's `sh` and `mksh` names select this executable;
explicit interpreter paths and script shebangs are not rewritten. Guest Linux
and Termux retain their own shells.

The standard optional `Path` field selects an absolute working directory:

```ini
Path=/storage/emulated/0/project
```

For User and Shell it becomes Console's initial directory or a checked
`cd` before a background command. For the Termux backend it is passed as the
working directory of Termux's `RUN_COMMAND` request. A relative or malformed
path invalidates the entry.

The optional Termux backend is selected explicitly:

```ini
X-MagicDesk-ExecBackend=termux
```

It runs `Exec` through Termux's documented `RUN_COMMAND` service and
`bash -lc`, using the Termux home directory and installed Termux packages.
Termux must be installed, external app commands must be enabled in Termux, and
the `RUN_COMMAND` permission must be granted to MagicDesk. With
`Terminal=true`, MagicDesk opens a new Termux-backed Console and owns that PTY
as a retained terminal session. Closing its window detaches the view; explicit
session termination closes the PTY. Desktop Entry command tracking does not own
that lifetime.

Graphical protocol and presentation are independent of the command executor:

```ini
[Desktop Entry]
Type=Application
Name=Firefox (Termux)
Exec=firefox %u
Terminal=false
X-MagicDesk-ExecBackend=termux
X-MagicDesk-Graphics=x11
X-MagicDesk-GraphicsMode=application
```

It starts an authenticated, independently owned X server and presents client
windows through the ordinary Android launcher. Start also discovers installed
Termux `.desktop` entries automatically. The standalone Termux:X11 APK is not
required. Graphical recipes follow desktop-entry argument expansion even without
field codes; shell constructs require explicit `sh -c`. Non-graphical entries
may also select literal argv with `X-MagicDesk-ExecSyntax=argv`. `Terminal=true`
omits graphical options and selects the executor's Console path. To override
the built-in XKB data, set `X-MagicDesk-KeyboardDirectory=/host/path/to/X11/xkb`. See
[Embedded X11](x11.md) for retention, multiple windows and container commands.

For a complete Linux desktop, use `X-MagicDesk-GraphicsMode=desktop` instead of
`application`, which presents individual client windows. X11 Desktop mode presents
the whole X screen. Wayland Desktop mode hosts a nested compositor's toplevel;
the command must select its Wayland backend and a supported renderer. Run the
desktop in the foreground, not as a background job. Closing the Android viewer
retains the session; logging out ends it once the command and clients exit.
The PRoot editor generates this recipe for installed `proot-distro` environments.
For custom proot/chroot setups, use an explicit `Exec` script exposing the
supplied protocol endpoint and, for X11, authorization to the guest. MagicDesk does not infer
which guest application or desktop command to start.

`X-MagicDesk-Graphics=wayland` selects the embedded Wayland compositor.
`application` is the default graphical mode. Start,
Recent, recipe identity and Android placement use the same owners as X11;
ordinary installed Termux graphical entries default to X11 unless they explicitly
select another protocol. The command editor offers **Termux graphics** with an
X11/Wayland selector. Toolkit-specific command arguments belong in `Exec`.
The Linux editor generates Wayland PRoot bindings and guest file access using
the same recipe model. See [Wayland](wayland.md) for current scope.
These `X-MagicDesk-*` keys are application extensions, not standard freedesktop keys.

## Recent Launches

Every Start has one context-sensitive Recent section. Two private directories,
`files/recent/desktop/` and `files/recent/independent/`, hold global histories for
managed and ordinary launches, respectively. The selected destination and launch
mode determine which is shown: Auto uses Desktop history only if that destination
has a Desktop; Independent always uses ordinary history. The host window, shell
availability and a Desktop running on another display do not select the history.
Android applications, built-in tools, commands and X11/Wayland recipes use this same
Desktop Entry format, plus `X-MagicDesk-LastUsed` (Unix milliseconds),
`X-MagicDesk-Source` (the original entry path for field expansion), and
`X-MagicDesk-TermuxPackage` when a Termux execution environment is required.
This is separate from the user's desktop folder. Android entries retain their
profile identity, not an unqualified package name.

Each history keeps the latest 24 distinct recipes, one file per semantic launch identity.
Repeated use updates that file and ordering; renamed/copied launchers do not
create duplicates unless they change the effective command. Runtime task IDs,
graphical session IDs, display selection and New window requests are not history keys.
Search also includes remembered recipes from the selected history absent from
the installed catalogs. Built-in tools retain reusable launches; Shell Console
and Termux Console are distinct. Session attachments do not retain transient
terminal IDs, and graphical hosts remember the actual command/application, not a generic
viewer. One-shot prompts and shell infrastructure are excluded.
Fullscreen Start's separate Running section remains based on live Android tasks,
not persisted history, and reports unavailable access explicitly.

## Execution Status

Unknown backend names invalidate the entry instead of executing the command in
an unintended environment.

Backend availability and capabilities are reported in Diagnostics. MagicDesk
assigns a stable bounded session ID to each command and records its latest
`preparing`, `running`, `delegated`, `finished`, or `failed` state. `delegated`
means that Console or an external backend accepted the command but does not
provide a completion event to the launch tracker. This state is diagnostic:
Console still owns its PTY, while MagicDesk does not claim ownership of
independently running background Termux commands.

## Android applications

MagicDesk-created generic Android application shortcuts contain a complete
serialized Intent and an `am start` representation:

```ini
[Desktop Entry]
Type=Application
Name=Example
Icon=com.example.application
Exec=/system/bin/am start --user current "intent:#Intent;component=com.example.application/.MainActivity;end"
X-MagicDesk-Package=com.example.application
X-MagicDesk-AppIdentity=0|com.example.application
X-MagicDesk-Activity=com.example.application.MainActivity
X-MagicDesk-Action=android.intent.action.MAIN
X-MagicDesk-Intent=intent:#Intent;component=com.example.application/.MainActivity;end
X-MagicDesk-WindowMode=windowed
```

The serial in `X-MagicDesk-AppIdentity` identifies an Android profile, not a
display or a runtime user id. The example uses serial 0; generated entries use
the actual resolved serial. The Desktop folder itself stays shared, and file
positions remain path-based. MagicDesk launches in the current Android profile.
An explicit unavailable profile fails before launch or Exec fallback. A portable
entry without this field is resolved in the current context.

Unless `X-MagicDesk-Default=true` explicitly requests the package's current
default launcher activity, `X-MagicDesk-Intent` takes priority and `Exec` is
only a portable fallback. MagicDesk never invokes both. The Intent path is
preferred for Android applications because it preserves extras, categories,
flags, and components while allowing MagicDesk to coordinate the destination
display and window transition.

An application action published through Android's shortcut service uses a
typed reference instead:

```ini
[Desktop Entry]
Type=Application
Name=Compose
Icon=com.example.mail
X-MagicDesk-Package=com.example.mail
X-MagicDesk-AppShortcut=compose
X-MagicDesk-WindowMode=auto
```

MagicDesk resolves `X-MagicDesk-AppShortcut` from the current published
shortcut list each time it is opened. It stores neither the shortcut's private
Intent nor a guessed `am start` fallback. If the publisher removes or disables
that id, the entry remains on disk but launch fails cleanly.

A hand-written shell command may use normal `am start` command-line options,
including `-n` for a component, `-a` for an action, `-d` for a data URI, `-t`
for a MIME type, `-c` for a category, `-f` for Intent flags, and extras such as
`--es`, `--ei`, and `--ez`:

```ini
[Desktop Entry]
Type=Application
Name=Open example URL
Exec=/system/bin/am start --user current -a android.intent.action.VIEW -d 'https://example.com/'
Terminal=false
```

This raw shell form follows Android's `am` behavior and does not by itself
provide MagicDesk with structured launch metadata or a dynamic destination
display. Use a MagicDesk-generated shortcut or `X-MagicDesk-Intent` when native
desktop window placement matters.

## Android Launcher Exports

Long-press a saved Linux application in **Apps** or right-click it in **Start**.
The two Android destinations have different lifetimes:

- **Add to Home screen** asks the current Android launcher to pin a shortcut.
  This option appears when the launcher supports pinning. Remove the shortcut
  on the home screen.
- **Install launcher APK** creates a separate app drawer entry. MagicDesk
  builds and signs a small APK locally. Android confirms installation and
  uninstallation. Clearing MagicDesk's application data removes APK
  authorization; recreate the export afterward.

Both retain the entry's source, profile and executor identity. MagicDesk reads
the current entry on each launch and uses the display where Android opened the
launcher. Deleting the source makes it unavailable. Removing either launcher
leaves the source intact. Caller extras cannot substitute a different command.
Neither path grants the external `RUN_COMMAND` permission or requires MCP, HOME
or Desktop. See [external command access](run-command.md) for apps that need
to submit their own commands.

## Window modes

`X-MagicDesk-WindowMode` accepts:

- `auto`: restore the application's remembered MagicDesk mode and bounds.
- `windowed`: request a freeform window.
- `fullscreen`: request a true fullscreen task.

Unknown or missing values use `auto`. Window modes apply to an Android target
or to the Android host created for a graphical recipe. Independent placement
defaults to fullscreen; an explicit Window selection can request freeform
without Desktop when Shell and the firmware support it. Stock Nubia windowing
requires managed Desktop.
They do not alter a generic background shell process. Start's explicit mode
selection can override the recipe's default for that launch.

## Launch precedence

For `Type=Application`, MagicDesk resolves one launch path in this order:

1. The package's default Android launch when `X-MagicDesk-Default=true`.
2. The published action identified by `X-MagicDesk-AppShortcut`.
3. `X-MagicDesk-Intent`, when present and valid.
4. `Exec` through `X-MagicDesk-ExecBackend`, defaulting to `shell`.

Only the fourth path executes a command. If it also specifies
`X-MagicDesk-Package`, MagicDesk prepares the Android task first, then runs
the command as written. A default launcher, app shortcut or Intent takes
precedence over `Exec`, even when the entry includes a portable `am start`
fallback. Failure of the selected action does not trigger a second launch.
