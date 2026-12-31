# Workstation Tools

Files, Console, Termux and X11/Wayland sessions are shared tools, not
Desktop-owned services.
The APK baseline is Android 11; managed Desktop requires Android 15. Independent launches default
to fullscreen on the phone or selected display. The launcher's explicit
[window mode](desktop-entries.md#window-modes) can request freeform where the
firmware supports it; an active Desktop manages windows on its own display. Service requirements and
unverified API boundaries are in [Runtime API levels](runtime-api-levels.md).
Implementation boundaries are in [Architecture](architecture.md).

- [Desktop Workspace](#desktop-workspace)
- [Files](#files)
- [Desktop Entry Files](#desktop-entry-files)
- [Console](#console)
- [Termux](#termux)
- [Linux Applications And Desktops](#linux-applications-and-desktops)
- [Task Manager And Desktop Controls](#task-manager-and-desktop-controls)
- [Window And Input Behavior](#window-and-input-behavior)
- [Settings](#settings)

## Desktop Workspace

`/storage/emulated/<userId>/Desktop` is the normal desktop filesystem. Files and
folders created there are visible as desktop items and can be opened, renamed,
deleted, moved, or dragged to compatible application windows.

Desktop layout and per-display configuration are stored atomically in:

```text
/storage/emulated/<userId>/Desktop/.magicdesk/desktop.json
```

An optional shared wallpaper media file is stored beside that file. Theme
documents, workspace appearance overrides and imported bundles use app-private
storage instead. The hidden `.magicdesk` directory is not rendered as a desktop item. Application runtime
state, diagnostics, recent applications, and Android widget bindings remain
outside the Desktop directory.

Desktop files, pins, shortcuts and managed application history are shared
across displays. Each logical workspace has its own Android widget host and
bindings; closing another workspace does not stop its widget updates. File
layout is shared, while widget placements refer to their own IDs. Display
configuration and DPI belong to each display's profile, independently of which
output currently shows it.

Application identities and saved app state include an Android profile serial.
Only the current profile is supported. The Desktop folder is
one shared workspace, not a directory per application profile.

The desktop supports:

- freely positioned files, folders, shortcuts, and Android widgets;
- native global drag and drop;
- folder, web, Android application, and command `.desktop` entries;
- shared file activation and context menus with built-in Files;
- bundled or custom static, animated-image, video and AGSL wallpaper through
  the shared [appearance system](appearance.md).

Use **Set as desktop wallpaper** in Files for images, animated WebP/GIF or
MP4/WebM video. This changes the shared Desktop media file. A workspace's
effective theme wallpaper or shader takes precedence over that file.
**Use MagicDesk wallpaper** clears the current appearance scope's wallpaper and
shader selection and removes the shared media file, revealing the bundled
background. Other workspaces keep their own theme selections. **Wallpaper fit**
in Settings > Appearance or the desktop context menu switches the effective
alignment between cover (fill and crop) and contain (whole source centered)
for that scope. These actions do
not change the phone's system wallpaper. See [wallpaper selection](appearance.md#wallpaper-selection).

## Files

Built-in Files browses the filesystem visible to MagicDesk's authorized shell
identity. It supports:

- path and parent navigation;
- list and grid presentation;
- hidden files, sorting, filtering, and recursive name search;
- multi-selection, including `Ctrl` and `Shift` selection;
- create, rename, permanent delete, copy, cut, and paste;
- file properties with actual owner, mode, size, and timestamps;
- live directory updates and multiple independent Files windows;
- Android global drag and drop between Files, Desktop, and compatible apps;
- external editors and an in-window **Open with** chooser;
- user-confirmed APK installation or update.

Desktop and Files share one process-local, generation-safe copy/cut operation
buffer and the same item context-menu implementation. A bounded selection of
ordinary readable files is also published to Android's system clipboard as
temporary read-only content URIs, and Files or Desktop can import URI items
copied by another Android application. Directories, symbolic links, and large
selections remain internal because Android has no portable directory-clipboard
contract. Hold `Ctrl` when starting an internal drag to copy instead of move.
Conflicting copies receive a numeric suffix rather than silently replacing
existing data.

On Android 11-14, local-only drags such as directories stay in their source window.
Android 15+ permits those selections to cross MagicDesk windows using the
same-application drag flag. Exportable file-URI drags have their own grant path.

Desktop **Paste** and Files **Paste** also accept Android clipboard content.
Provider URI items are copied into the selected folder; plain text is saved as
a UTF-8 text file. The Desktop context menu can explicitly open a clipboard
file or web link and can share the current text/files through Android's chooser.
These actions inspect the clipboard only when invoked and do not maintain a
clipboard listener or history.

Android's share sheet exposes **Save to MagicDesk Desktop**. The receiver asks
for confirmation, then materializes shared provider content or text in the
Desktop folder while incoming URI permissions remain valid.

Long-running shell copy, move, and delete operations outlive their initiating
Files window. Reopening Files reconnects to their progress and cancellation
state.

Files uses Android's system default application when one exists. Its **Open
with** dialog can write the same system preferred-handler record. Executable
`.desktop` entries may also appear as one-time handlers when their standard
`MimeType` list matches the selected file.

Files shares an individual selection with another Android application through
a temporary content URI. The receiving application does not inherit
MagicDesk's shell identity or unrestricted filesystem access.

## Desktop Entry Files

MagicDesk supports a bounded freedesktop-compatible `.desktop` subset for:

- folders and web links;
- Android applications and published shortcuts;
- Android shell commands;
- Termux commands;
- embedded X11 and Wayland applications and whole Linux desktops;
- composite Android viewer and external-process launches.

Entries can select a working directory, launch mode, execution backend, MIME
types, and standard file arguments such as `%f`, `%F`, `%u`, and `%U`.
Dropping files onto a compatible executable entry supplies those arguments.

**New command app** is available from the Desktop and Files background menus
and from the Console toolbar. The Console variant preserves that terminal's
backend and current working directory. Executable files and shell scripts also
offer **Add as terminal app** in the shared file context menu. Ordinary command
entries are `Type=Application` files under the Desktop directory.

Linux recipes can use Shroot through User or Shell, Termux/proot-distro, or a
custom entry script through the selected executor. Termux Linux recipes are
saved in its user applications directory; other custom recipes use Desktop. See
[Desktop Entry files](desktop-entries.md#command-entries) for requirements.

Command applications from the Desktop directory appear in Start and Start
search. A file-argument field enables drag-and-drop. Combining it with a
matching `MimeType` list also exposes the same entry in Files' **Open with**
chooser, so all three launch surfaces share one descriptor and one launch
pipeline.

See [Desktop Entry files](desktop-entries.md) for the complete field contract,
launch precedence, validation, and examples.

## Console

Open [MagicDesk Console](getting-started.md#open-the-android-shell-console)
through **Terminal sessions > New session**. Choose **User** for MagicDesk's app
UID, **Shell** for the authorized command service, or **Termux** for the selected
Termux package. **Shroot environments** lists Linux libraries by executor;
**Debian (Shell)** remains a Shell environment even when the service has root rights.

Every retained Console session owns an independent process attached to a real
pseudo-terminal. A window is its optional presentation, not its lifetime owner.
Closing an ordinary window detaches it; **Terminal sessions** can reattach the
same PTY.
The control panel's terminal button, **Apps > Terminal sessions** and console
toolbars share one picker. A console can switch sessions in its existing window
without restarting a PTY. Moving an attachment between windows leaves the former
window ready for another selection.
**End session**, shell exit, transport failure or runtime exit terminates it.
Sessions survive Close Desktop but not MagicDesk process death or APK replacement.
Closing a managed Termux tmux window ends only its client PTY, while tmux
retains its session and programs. A [Shroot tmux client](terminal-integration.md#sessions)
retains its PTY when hidden.
User and Shell run the bundled mksh under their selected identities;
Termux runs the user's configured Termux shell and installed tools. All provide:

- ANSI and true-color output;
- scrollback and alternate-screen applications;
- direct hardware and software keyboard input;
- terminal mouse reporting;
- text selection, copy, and paste;
- live terminal resize;
- `Tab`, `Ctrl+C`, and other normal terminal keys;
- [session file browsing](terminal-integration.md#interaction) under the
  terminal's executor. Shell uses Files; User, Termux and explicitly selected
  Shroot environments use a read-only browser.

The paperclip opens **Session files**: import copies of files, folders, camera
photos or clipboard files, then insert their shell-quoted paths without executing
a command. Delete copies individually or let session termination remove them;
closing only the window retains them. Supported Shroot/PRoot launchers expose
the same session directory in the guest. Existing guests and remote shells do
not gain access automatically; see [session files](terminal-integration.md#session-files)
for limits and custom-wrapper integration.

User and Shell save command history in `$XDG_STATE_HOME/shell_history`
(`$MAGICDESK_ROOT/files/state/shell_history`) for recall in new sessions with Up/Down or
`fc -l`. App, shell and root identities have separate data roots and histories.
The shell retains 2000 commands for recall and compacts its history
when opening it; the file is not a fixed-size quota during an active session.
This stores commands, not program output or answers typed into an installer.
Secrets written directly in a command can be saved. `unset HISTFILE` disables
disk history for that shell. Termux and guest Linux use their own shell histories.
Background Android commands use the same mksh, without interactive history.
Within MagicDesk's Android environment, `sh`, `mksh` and `$SHELL` select that
bundled interpreter. Explicit paths such as `/system/bin/sh` and script shebangs
are not rewritten. Termux and guest Linux keep their own default shells.

The shared renderer also supports Nerd Font glyphs, clickable links, shell-marked
command history, static Sixel/Kitty images and fractional local-history scrolling.
See [Terminal integration](terminal-integration.md) for protocols, touch selection,
image export and the limits of smooth scrolling inside terminal applications.
Default foreground, background and cursor colors follow the host's resolved
light/dark mode. Explicit terminal palette overrides and application-selected
colors retain their protocol meaning; theme-aware applications can subscribe
to mode changes.

Swipe with one finger or use the mouse wheel to scroll. In the ordinary shell,
this reads scrollback; in a mouse-aware application such as tmux, it sends wheel
events rather than dragging a selection. Alternate-screen applications without
mouse reporting receive arrow keys. Hold a finger before dragging to select
text locally, then use Copy. Hardware mouse selection keeps its normal meaning.
Shift+mouse wheel and Shift+PageUp/PageDown read the Console's own scrollback
without sending input to the terminal application.

**Settings > Console > Default font size** chooses the size for new windows,
from 8 to 40 sp (14 sp by default). An existing window keeps its own size; use
its **Font size** toolbar action, pinch with two fingers, or hold Ctrl while
scrolling the mouse wheel. Reset in the window's size dialog selects the current
default. The override survives Activity recreation and does not change other
windows or stored defaults. Fonts use Android's sp conversion, including the
current display density and accessibility text scaling. A change resizes the
existing terminal grid and PTY without restarting shell or tmux.

All Console backends use Android's system text
clipboard. Clipboard contents are read only for an explicit Paste action; no
background synchronization or clipboard history is maintained.

The collapse button hides the Console toolbar for that window. A compact
restore button remains at the terminal's top-right corner; a newly opened
Console starts with its toolbar visible. `Ctrl+Shift+M` toggles the same toolbar,
following the Konsole menu-bar convention.

Files and Desktop items can be dropped onto Console to insert safely quoted
paths at the command cursor. A selected output path opens in the terminal's
own file browser.

User and Shell PTYs, background Desktop Entries and MCP commands share one
sanitized execution profile, with `HOME`, `PATH`, temporary and XDG directories
resolved for the captured identity. The actual UID and permissions are shown
in Console and Diagnostics.

The explicit **Run script** context action opens Console and submits the quoted
command once its PTY is ready. Ordinary file opening uses the selected handler
and does not execute the script through this action.

## Termux

**Settings > Integrations** accepts a compatible Termux application's package
name, defaulting to `com.termux`. The Shizuku manager package is configurable in
the same section. Both choices apply only after restarting the MagicDesk
process; saving a choice does not switch active connections or terminals.
There is no built-in list of forks. A Termux fork must retain the standard
`RUN_COMMAND` protocol and a supported service permission. Changing the package
name cannot make an incompatible command API compatible.

When Termux is installed and external application commands are enabled,
MagicDesk can open an independent Termux-backed Console at the current Files
directory. It uses the same renderer, input, resize, selection, drag-and-drop,
current-directory tracking, task lifecycle, and MCP `terminal.*` operations as
the Android-shell Console. Multiple sessions own independent shells; closing a
window detaches only its presentation.

When the optional `tmux` package is installed inside Termux, **Terminal sessions**
combines retained terminals and tmux sessions in one list, without duplicating
a session for its attached MagicDesk client. The same picker appears in the
control panel's Apps launcher, Start context menu and console toolbars. Opening
the picker creates no PTY; choose an existing session or explicitly create a new
one. On the phone, Running includes open Console windows even though Console
has no ordinary launcher entry, and returns to the selected existing task.
Closing or detaching a managed
tmux window disconnects only its client; reopening attaches to the retained session.
Explicit termination of a tmux session affects all its windows and clients and
asks for confirmation. Discovery is on demand, not an idle background query.
Ordinary Termux app tabs are not PTY streams exposed by the command API and are
not shown in this list.

For Termux-backed windows, Open tasks identifies the current PTY foreground
program, such as `mc` or `nvim`, and uses a sanitized OSC terminal title as
additional context. The same shell PID, foreground PID/process group,
executable, title, and derived task label are available to MCP terminal status.

MagicDesk asks Termux's `RUN_COMMAND` service to launch the PTY relay directly
from the installed MagicDesk APK's native library directory. The relay runs
under the Termux UID and connects back over authenticated loopback. MagicDesk neither
copies Termux executables into the APK nor reads the Termux application's PTY
registry. Session pickers, Task Manager and automation query tmux's own registry
on demand.
Directories under Termux's private home cannot be opened in Files when the
authorized Android shell identity cannot read them.

A `.desktop` entry can run a command through Termux or combine it with an
Android application launch. The entry owns its command; MagicDesk does not
replace it with a package-specific startup or reconnect script. See
[Desktop Entry files](desktop-entries.md).

## Linux Applications And Desktops

MagicDesk embeds an X11 server and a Wayland compositor with shared Android
hosting, input and rendering. No companion display-server APK is required.
Installed Termux graphical applications with launchable `.desktop` entries
appear in Start and default to X11; custom recipes can select either protocol.
They can open as independent applications or managed Desktop windows with native
Android captions. **Linux graphics** manages both protocols, runs commands,
opens whole Linux desktops and selects clients through **Application windows**.
X11 desktop mode presents a whole X screen; Wayland desktop mode presents a
nested compositor using its Wayland backend.

Focused Linux windows exchange text, HTML, PNG images and files with Android's
clipboard. Copy drag-and-drop works between compatible Android and Linux windows,
including separate sessions. Termux-hosted file exchange uses its UID.
Shell-hosted servers run under MagicDesk's app UID and exchange files only
through their explicit shared content directory. Prepared chroots can use
Shell/root launchers without Termux; the existing service must have UID 0.
Shroot runs prepared Linux and OCI environments through User or Shell,
without requiring Android root or Termux. User also needs no privileged service. Its installed apps
join Start's Linux catalog and use these same graphical services. See
[Shroot setup](getting-started.md#install-linux-with-shroot).
Desktop is not a prerequisite. See [Embedded X11](x11.md) and [Embedded Wayland](wayland.md)
for setup, shared interface scaling, session lifetime, container examples and
transfer limits. In managed Desktop, supported child windows can extend beyond
their parent's task; independent hosts use in-window composition. **Shell
workspace** explicitly binds a session's panels/backgrounds to an existing
Desktop through the [shared shell layout](shell-layout.md).

## Task Manager And Desktop Controls

The desktop taskbar and Start menu operate on real Android tasks. Additional
items remain reachable through an icon-and-name overflow list when the taskbar
is full.

Start provides application, file, MagicDesk setting, and desktop-action
search. Application context menus expose supported Android shortcuts, launch
modes, new-window requests, Android application information, pinning, and
`.desktop` shortcut creation.

While another display has Desktop but the phone does not, phone HOME embeds
the same Start content and defaults to ordinary phone fullscreen launches.
Recent selects the global managed or independent launch history according to
the destination and launch mode. Both include Android apps, built-in tools and
command and graphical recipes. Running applications is a separate live-task view.
Every Start surface offers the same destination, managed/independent placement
and new-window controls. Independent tasks stay outside Desktop's Alt+Tab and
taskbar, and can be selected from the control panel's display row actions.
In **Independent applications**, closing a Linux application window requests
closure from its client. Closing a whole-desktop viewer leaves its session running.

Task Manager provides:

- Android tasks, retained terminals, tmux and X11/Wayland sessions in Applications;
- process trees with name, CPU, RSS memory and PID sorting, plus a Termux filter
  that also includes processes started outside MagicDesk;
- exact-task focus/close and explicit session termination through their owners;
- explicit package force-stop and identity-checked process TERM/KILL;
- a lifecycle-bound application log viewer filtered by Android UID.

In **Processes**, **End process** and **Force kill process** signal only the
selected PID. **Force stop app** stops the entire Android package named in
the confirmation, even if it has several processes. It is offered only for
an unambiguous package owner in the current profile, not for shared UIDs.

Application rows can be sorted by name, CPU and memory too. CPU uses 100 percent
per core for a process/session; RSS can include shared memory. Unknown samples
are not reported as zero. X11/Wayland session figures cover the server, while client
processes remain visible in Processes. Resource sampling stops when the tool
is no longer visible; Task Manager does not require Desktop.
Each graphical row groups the session's Android hosts without duplicate Android
rows. A retained session without a host can reopen its whole-desktop viewer or
a mapped application window. Closing a viewer and ending its session are separate
actions; force-close is offered only by hosts that support it.

The desktop also integrates:

- Tasks and Show Desktop views;
- notification center, actions, dismissal, and transient popups;
- calendar and battery panels;
- physical keyboard-layout state;
- selected-display screenshots and recording;
- media volume and connected audio-output selection;
- phone touchpad and text input;
- optional platform hardware controls such as charging separation, fan, pump,
  and temperature readings.

A screenshot captures the selected workspace, including a virtual display,
and saves a PNG in Pictures/Screenshots. Video recording requires a physical
compositor output; it does not substitute the phone screen for a virtual workspace.
Recording supports `Auto`, `Microphone`, and `No audio`. Auto uses a declared
platform internal-audio backend when available and otherwise records video
without sound.

## Window And Input Behavior

Applications remain native Android tasks. MagicDesk can launch them windowed
or fullscreen, snap them, restore remembered freeform bounds, switch exact
tasks with `Alt+Tab`, and preserve live layouts across desktop sessions.

On every platform, input control associates physical device locations with a
selected display, independently of Desktop. Android delivers the original events,
including repeat, modifiers, layouts, hover and right click. Desktop selects
input after preparation; closing a workspace releases it only if that workspace
still owns the selection. A key-only Accessibility filter handles shortcuts
when the selected display has a prepared Desktop. **Release input** restores
the prior Android routing rather than forcing display 0.

The phone touchpad uses one virtual relative mouse, with Android acceleration.
The user's normal phone IME connects directly to the external editor through
Android's display IME policy. MagicDesk does not select another IME or relay
editor text. Layout cycling uses Android's physical-layout mappings and enabled
IME subtypes; shortcut filtering does not depend on a particular keyboard app.
**Show keyboard on app display** in Settings or the taskbar context menu requests
the keyboard on the editor's display instead of the phone. Support depends on
Android and the selected IME. The setting is available with shell access even
without Desktop. Placement failure is reported separately and leaves a working
touchpad and physical input active; live changes do not restart routing.
Android 14 additionally requires the routed screen to match the shared system
pointer target and expose an input viewport; see [input prerequisites](runtime-api-levels.md#release-specific-behavior).
Clicking bare Desktop requests keyboard dismissal
without making the Desktop host focusable.

## Settings

The Settings window controls persistent MagicDesk behavior, including:

- taskbar auto-hide;
- native appearance, panel composition, Start layout and per-workspace overrides;
- theme JSON/ZIP import/export, live preview and wallpaper animation;
- single-click file activation;
- automatic phone-touchpad startup;
- phone-screen retention, a session CPU wake lock and adaptive-brightness control;
- a temporary system-wide light/dark theme during Desktop;
- fullscreen defaults for new phone Desktop windows;
- remembered application launch mode;
- application-specific interface scale;
- local, LAN and [remote MCP](remote-mcp.md), with separate credentials and grants;
- common compatibility policies and the optional Android system desktop-mode
  setting.

Settings has section dividers and a persistent section-navigation menu.
Phone Control Panel keeps Settings in its header, followed by status, integration
summaries, the display table and its selected-display actions. Shared Wireless,
Create display and input/power controls follow; Exit requires confirmation.
**Apps** in the selected-display actions opens the common launcher for independent
tools too. The display section uses public inventory without shell access;
interactive launches use Android's app-specific display permission checks.
Privileged actions retain their slots and are disabled until access is ready.
**Process limit** appears beside the current status, or below it when space
is tight. Tap it to inspect Android's child-process restrictions. **Access**,
**Termux** and **Desktop** have a separate row of setup/status controls.
Desktop shows the default for new workspaces. Tap it to choose the window
manager and check readiness. MagicDesk needs Shell access; System also checks
Android version, device setup and pending reboot. **Limited** identifies
configured windowing without an advertised framework Desktop provider; it is
separate from missing setup. Access reports
the connected service identity; Termux distinguishes missing prerequisites from
Available, Checking, Ready and Check failed, with details in its dialog. Available
confirms the service and Android permission, not command execution. A one-shot
asynchronous check runs on the first resumed MagicDesk UI with prerequisites met;
Ready confirms the command/result connection for this process. A timeout leaves
Available. This can start Termux's service, but never opens its window or a PTY.
There is no automatic retry on panel refresh or after a failed check. The dialog can request permission, copy a
repeatable external-command setup command, open the selected Termux package and
explicitly retry the same check. Closing the dialog does not discard its result.
Termux availability is independent of shell access.

The taskbar sliders icon opens **Quick controls**, a content-sized popup on the
inward side of its owning panel, with audio, interface scale, pointer speed, and
available hardware controls. Its gear opens MagicDesk settings; the explicitly labelled Android
sound action opens Android's settings. Physical output mode belongs to the
selected screen in Phone Control Panel before Desktop startup, not to global
preferences.
