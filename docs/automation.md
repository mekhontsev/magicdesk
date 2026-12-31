# MagicDesk Automation

MagicDesk exposes shared services and managed Desktop through one typed action
boundary with three adapters:

- a Model Context Protocol (MCP) server with loopback, optional LAN and [remote SSH access](remote-mcp.md);
- the built-in `magicdesk` CLI for MagicDesk-launched shells and scripts;
- Android App Functions for authorized system agents on Android 16 and newer.

All adapters use production services and controllers. Automation does not
implement a second desktop policy or a parallel task observer. The APK baseline
is Android 11; managed Desktop and its self-tests require Android 15. Server
availability, service prerequisites and client grants are independent checks.
See [Runtime API levels](runtime-api-levels.md) for the validation boundary.

The separate Android [RUN_COMMAND API](run-command.md) allows authorized apps
to launch User, Shell, Termux and Shroot commands through the same execution, terminal
and graphics services. It has its own Android permission and local opt-in;
it does not consume MCP grants or expose the automation tool catalog.

| Task | Reference |
| --- | --- |
| Connect and authorize a client | [MCP server](#local-mcp-server), [permissions](#permissions), [security boundary](#security-boundary) |
| Run commands from a script or Android agent | [Built-in CLI](#built-in-cli), [dialogs and notifications](#script-dialogs-and-notifications), [App Functions](#android-app-functions) |
| Inspect state and wait for an operation | [Result contract](#result-contract), [observation](#state-and-observation), [events and waits](#events-and-waits) |
| Choose a display or control a tool | [Display preparation](#display-preparation), [tool commands](#control-and-tool-commands), [appearance](#appearance) |
| Inspect and drive applications | [Semantic UI automation](#semantic-ui-automation), [Linux scope](#linux-scope), [typed D-Bus](#typed-d-bus) |
| Transfer files or update the app | [File transfers and updates](#file-transfers-and-updates), [Android integration](#android-integration) |
| Run a desktop self-test | [Self-tests](#self-tests) |

## Appearance

Native [appearance](appearance.md) has shared schema, validation, read/apply,
preview/confirm/cancel, preset and reset operations. Version 6 describes light/dark
mode and per-tone palettes, semantic control styles, 1-4 native panels on any edge,
and shared background opacity and blur, with optional
per-panel overrides, Start composition, media and AGSL wallpaper resources, motion
and opt-in device-signal bindings. Optional `workspaceKey` selects a stable workspace
identity, not a display ID or live residency ID; omission selects global defaults.
Use `workspace:phone` or `workspace:` followed by the workspace target's nonempty
`output.profileKey`, as described in the [appearance reference](appearance.md#automation).
Workspace documents are sparse patches over global defaults, with whole-array
replacement. Resetting a workspace removes its override. Read results include
the effective/committed documents, patches, known override keys and preview ID.
`signalSources` reports process-wide active appearance-data subscriptions with
`source`, `subscribers`, `available` and normalized `value` (null when unavailable).
It reads cached values without initializing or sampling any source; it is not
restricted to the queried workspace. See [device signals](appearance.md#device-signals).
Confirm/cancel use the exact preview ID and the same scope. The JSON Schema is
also available at `magicdesk://appearance/schema`. These operations use
app-private state without Desktop or shell prerequisites; mutations require control.

`appearance.themes` reads the bundled theme catalog. Each entry contains `id`,
localized `name` and a normalized complete `document`, ready for
`appearance.preview` in either scope. Choosing a catalog entry uses the same
preview/confirm/cancel workflow as any other document, not a separate apply API.

`appearance.import` reads a verified ordinary shell-readable `path`, accepts
`format` (`zip` by default, or `json`), and returns an unconfirmed preview. It
requires both **control** and **files_read**. A changed appearance revision
rejects a delayed import. `appearance.export` takes an existing `directory`,
optional filename `name` and `format`, requires **files_write**, and returns the
actual newly created `path` for `files.download_begin`. Filename collisions
choose an available name without overwriting existing files. File operations
reuse the shared Files service and its availability checks, not Desktop.
ZIP carries the current effective document and referenced validated resources;
JSON carries the global document or selected sparse patch. Binary resources
never travel inline in the MCP configuration document.
`appearance.prune` explicitly removes unused app-private bundles with control
permission; current, committed, preview and staged resources remain protected by
the shared appearance store. It returns removed digests and count.

## Local MCP Server

The MCP server is disabled by default. Enable **Local MCP automation server**
under **Settings > Automation**. It exists only while the MagicDesk runtime is
alive and listens on the literal loopback endpoint:

```text
http://127.0.0.1:8765/mcp
```

Every request requires the generated bearer token. **Copy MCP connection**
copies the endpoint, authorization header, and ADB forwarding command.
**Replace MCP access token** immediately invalidates existing clients.
Diagnostics includes server state and counters but never the token.

For a client on a connected computer:

```sh
adb forward tcp:8765 tcp:8765
```

Configure Streamable HTTP at `http://127.0.0.1:8765/mcp` with:

```text
Authorization: Bearer <token copied from MagicDesk Settings>
```

A direct stateless protocol check is:

```sh
curl -sS http://127.0.0.1:8765/mcp \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $MAGICDESK_TOKEN" \
  --data '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"manual-check","version":"1"}}}'
```

The server supports MCP `initialize`, `ping`, `tools/list`, `tools/call`,
`resources/list`, and `resources/read`. It does not require an MCP session ID.
After an APK update adds commands, refresh the client's tool catalog or reconnect
the client if it caches discovery. Keep the existing endpoint and token.

### Direct Network Access

**MCP access over local network** is opt-in. Select a currently available private IPv4
interface and a port from 1024 through 65535. The server binds that concrete
address, never a wildcard. Interface changes use network callbacks, not a
background polling loop. An unavailable interface leaves network access stopped
and visible in settings; the loopback listener remains independent.

On Android 17 / API 37+, enabling network MCP also requests
[`ACCESS_LOCAL_NETWORK`](https://developer.android.com/privacy-and-security/local-network-permission)
from Android. This app permission is separate from MCP command grants and the
privileged service identity. Denial leaves the network listener stopped with an
explicit settings error; local MCP, CLI and Termux loopback channels remain
available. Saved network configuration is retained. Configure network access
again to request permission, or grant it in Android app permissions and return
to Settings. Reconciliation closes a listener whose permission is absent, and
network authentication rechecks permission on each request. No permission
dialog is opened during background startup, update or reconnection.

The network token and permission set are separate from the local ones. Rotating
one token does not change the other. Requests without a browser Origin header
are accepted with the correct token; browser requests must use the exact bound
origin. Tokens never appear in diagnostics or the public state projection.

This transport is **unencrypted HTTP**. Use only a controlled test network or a
protected VPN; do not forward its port to the internet. A private address alone
does not provide encryption or make other users of the LAN trustworthy.

File transfer and update clients can use `scripts/mcp-client.py` without ADB.
Supply the token through `MAGICDESK_TOKEN` or `--token-file`, not command-line
arguments. Non-loopback HTTP requires `--allow-plaintext-network` explicitly.

### Remote Access Over SSH

[Remote MCP access](remote-mcp.md) connects out to an SSH server. It does not
enable LAN access or forward the local MCP listener. The controller checks the
phone certificate before transmitting credentials, including when both peers
use the same SSH server. The phone needs no additional app or SSH server.

### Starting After a Phone Reboot

After a reboot, open MagicDesk once from its launcher. There is no automatic
boot receiver. If enabled, the MCP server starts before the privileged-service
compatibility audit. Starting the server does not start Desktop, input,
task observation or vendor runtime components.
An automation client can therefore connect first; after the privileged service connects, the
same process exposes newly available shell services without replacing the MCP
connection. Desktop still requires an explicit session start and its own setup.

`get_state.shell` reports the active and configured startup backend.
`get_state.limits` reports the access ceiling, Termux/Desktop switches and whether
an app restart is needed.
`shell.uid` is the verified command service identity, not the Shizuku server's
identity; an unconnected service reports an unknown UID. Backend selection does
not alter MCP grants or the tool catalog.

### Replacing the APK

For updates initiated through `app.update`, a short-lived privileged worker waits
for Android's installation result independently of the old application process.
It writes a bounded durable receipt before asking the new process to restart
enabled automation. Background recovery uses a privileged provider call,
without switching away from the current app. Restoring the black panel or
falling back when that call is unavailable uses an installer-only Activity
with no window or Recents entry.
If phone keep-awake or black-screen mode was active at handoff, the worker
bridges replacement with a bounded wake lock. The new process retains the
original phone lease ID and expiration, and restores black mode through Control
Panel. Its previous-app return action is not persisted: volume-key exit after
replacement stays in the panel. The bridge is released after acknowledgement of the new lease and/or
drawn black window, or after a bounded failure deadline. It does not enable
previously inactive modes, wake/unlock a manually locked phone, or restore
virtual displays. This is a one-update handoff, not a startup preference.
During replacement, Android may briefly reveal the underlying application,
which can restore its keyboard. The bridge preserves wakefulness, not continuous
ownership of the screen; restored black mode hides the keyboard again.
This does not rely on delivery of the package-replaced
broadcast and adds no continuously running updater. The normal privileged command
service retains its original lifetime. Neither the worker nor the new runtime
opens desktop or takes HOME, and disabled automation remains disabled.

For APK replacements performed by other installers, the manifest receiver for Android's protected
`MY_PACKAGE_REPLACED` event restores enabled automation. It starts the existing
foreground service without opening an Activity, starting desktop, or taking
HOME. Disabled automation stays disabled. This applies to local, network and
remote access. Clients reconnect with their existing configuration;
the server cannot reload a client's cached tool schemas for it.

Firmware autostart restrictions can suppress that broadcast. If it is blocked,
open MagicDesk normally to restore the same endpoint. Installation may have
succeeded even when reconnect expires. An update permission explicitly
authorizes the one-operation worker, not persistent monitoring, boot autostart,
or changes to the device's battery and autostart settings.

## Permissions

`tools/list` always returns the full catalog, including commands that are not
currently permitted. Every description names its required permission. The
listener checks its current permission set on every invocation, before calling
the shared backend. Disallowed calls return `TOOL_DISABLED` with the missing
permission and `local`, `network` or `remote` scope. Changing permissions does not change
the catalog and does not require restarting the AI session.

All three scopes default to authenticated observation only: device/runtime state,
task and application lists, diagnostic reports, and bounded event traces.
These observations can contain application names and are not anonymous data.
Each listener independently grants:

- `control`: desktop, application, window and semantic UI actions;
- `input_tests`: accessibility actions, synthetic input, awake leases, self-tests
  and package force-stop;
- `linux_accessibility`: explicit activation of Linux accessibility and
  screen-reader status through `ui.prepare`, disabled by default;
- `content`: UI inspection/text/waits, Linux session discovery, capture,
  clipboard, notification contents, Activity results and
  script dialogs/notifications (including their user responses);
- `files_read`: filesystem listing and downloads;
- `files_write`: uploads, creation and replacement;
- `shell`: shell/terminal/tmux, Linux session inspection/launch, raw D-Bus access
  guest management, graphical session startup, command execution and stop,
  and background Intent/desktop-entry commands;
- `update`: replacement of the MagicDesk APK.

These are command capabilities, not isolated sandboxes: shell, input, UI control,
and code replacement can have broad effects or reach other application features.
Grant them only to trusted clients. Revocation applies to subsequent calls;
already accepted operations may finish. Disabling MCP resets permissions and
disables network and remote access. Command sessions belong to the shared runtime,
not a listener; explicit session close or runtime exit releases them.
Tokens remain private and stable.

Linux accessibility activation is separate from launching a program with
accessibility flags. The checkbox neither rewrites commands nor restarts apps.
`linux.launch` and raw `dbus.*` require `shell`; clients with this broad grant can
also configure accessibility themselves. `linux_accessibility` is not a
confinement boundary against an authorized shell.

## Built-In CLI

New MagicDesk Console and Termux Console shells provide `magicdesk` in `PATH`.
It also works in child shell scripts and MagicDesk-launched background commands.
The [User and Shell consoles](getting-started.md#user-and-shell-console-commands)
use MagicDesk's bundled mksh; Termux is optional. The CLI needs
neither Python nor an enabled MCP server or MCP token setup. Application commands
use the inherited local channel, not a network MCP connection.

### HTTP Requests

User and Shell consoles include `curl` for HTTP and HTTPS. It runs as the
calling UID without an app command channel. It verifies HTTPS against Android's
system CA directory; use `--cacert FILE` for a private CA. This build supports
HTTP/1.1, including JSON requests, but not HTTP/2 or multipart form uploads.
Run `curl -V` for its protocols and features. Termux and Linux guests keep their own tools.

```sh
curl -I https://example.org/
curl -fsS http://127.0.0.1:8080/health
```

The [Linux installer](shroot.md#linux-installer) verifies recipe archives
before replacing their cached copies. A plain `curl -o FILE` does not provide
that guarantee.

### SSH Client

User and Shell include the Dropbear SSH client and key generator. They run as
the current console identity, not as the remote MCP transport. The APK does
not start an SSH server. Termux and Linux sessions use their own clients.

```sh
ssh user@host
mkdir -p "$HOME/.ssh"
dropbearkey -t ed25519 -f "$HOME/.ssh/id_dropbear"
dropbearkey -y -f "$HOME/.ssh/id_dropbear"
ssh -i "$HOME/.ssh/id_dropbear" user@host
```

Verify the host fingerprint on first login. Install only the public key on the
server. Use `ssh -h` for supported options: this is not OpenSSH and its key
format and configuration options differ. Console keys and known hosts are
separate from the phone's [remote MCP identity](remote-mcp.md).

### Application Commands

```sh
magicdesk --help
magicdesk list_tasks --help
magicdesk list_tasks --displayId 0 --limit 20
magicdesk terminal.list
magicdesk terminal.open --backend shell --placement display --displayId 0
magicdesk wait_for_state --condition desktop_inactive --timeoutMillis 1000
magicdesk list_tasks --args '{"displayId":0,"limit":20}'
magicdesk list_tasks --args @request.json
magicdesk close_desktop --dry-run
```

Application command names and argument names match the shared catalog exactly. Boolean
options accept `--includeReport`, `--includeReport=true` or
`--includeReport false`. Objects and arrays use JSON. `--args -` reads one JSON
object from stdin; it cannot be mixed with named arguments. `COMMAND --schema`
prints the command descriptor. `--dry-run` checks the request against that
schema, including nested fields and mutually exclusive targets, without executing
it. It does not establish that a session exists or permission will be granted.
The Android Java entry point can inspect help/schema offline;
the small Linux client gets them from the running app's shared parser.

Stdout contains the shared `success`, `message`, `data`, `error` JSON result;
captures additionally carry an `image` object with `mimeType` and base64 `data`.
CLI diagnostics go to stderr. Exit status is 0 for a successful operation, 1
for an operation failure, 2 for invalid arguments and 3 for a transport failure.
A successful observation can still have `matched=false`. Acceptance is not
completion; use the ordinary observation commands and exact operation/run IDs.
There are no automatic command retries after a lost response.

`--field data.requestId` selects a dotted object field from a successful result.
Strings are printed unquoted; numbers, booleans, null, objects and arrays keep
their JSON representation. This works in ordinary `sh` without an external
JSON parser. Missing fields and operation failures return exit status 1 with
the full response on stderr. Invalid field syntax is rejected before execution;
field selection never retries the command. It cannot be combined with `--dry-run`.

The entry script invokes the Java CLI from the same APK using Android
`app_process`. It inherits a private local command channel from the shell launch,
not privileges from the APK. Existing shells must be reopened after upgrading
or restarting the runtime. The entry script contains no secret, and running it
from an unrelated app does not grant access. Shell descendants are trusted as
part of the user's command environment; do not pass it to untrusted code.

### Linux Command Access

`magicdesk-connect -- COMMAND ARG...` delegates the same command interface to
one invocation in a MagicDesk-prepared shell or native Termux environment.
It keeps the program's UID, terminal and process group. The wrapper owns a
temporary key until that invocation exits; its descendants inherit that key.
For supervised guest trees, `shroot exec NAME --magicdesk PROGRAM`
retains access for the whole tree. Neither option enables MCP or opens an
externally reachable listener.

The packaged static `MAGICDESK_COMMAND_CLIENT` runs inside glibc/musl guests
without Android Java, Binder or a host `/system` bind. Guest execution exposes
it read-only as `/run/magicdesk/magicdesk` and prepends that directory to PATH.
Login profiles may replace PATH; the absolute name remains available. The
shortcut editor's **Allow control of MagicDesk and Android** option creates
the corresponding terminal/X11/Wayland recipe. For PRoot it wraps the invocation
with `magicdesk-connect`, binds the client at `/usr/local/bin/magicdesk` and
passes only the delegated endpoint/build into the guest. Prepared entry scripts
can use the same wrapper and explicitly map the client themselves.

The client transports argv, stdout, stderr and exit status; command definitions
and parsing remain in the APK. `--args @file` and `--args -` read the calling
Linux environment's file/stdin, not an Android host pathname. Lost results are
never replayed. Shortcuts, client files and images contain no channel secrets.

Each launch owns its headless `console.*` sessions. Those close when its key is
revoked and cannot address another launch's or MCP's consoles. To invoke Android
commands, open a console, execute `am`, `pm` or a shell script there, and close it.
The command service keeps its already-selected identity; virtual guest root does
not grant Android root. The scoped console does not export the base CLI key.
Explicit persistent resources, such as terminals or displays, retain their
ordinary independent lifetimes; revoking a channel does not undo completed actions.

Channel registration does not require shell access. Without it, ordinary
app/Termux operations remain usable and privileged commands fail through their
normal prerequisite checks. Losing a captured shell service invalidates command
access but does not terminate the wrapped Termux/PRoot application. Reopen the
invocation after runtime restart or executor replacement. This is integration
for trusted programs, not confinement or a per-command permission sandbox.

## Script Dialogs And Notifications

Four shared commands let scripts communicate with a user without Desktop or
Termux. MCP requires `content` for all four, including creation and cancellation.
The CLI uses its existing inherited command channel. Background dialog placement
uses the shared privileged launcher; notification publication and result handling
use ordinary app APIs. Android notification permission and channel settings still
apply and are never silently changed.

- `dialog.show`: `text`, `confirm` or `choice`; choice supports single or multiple
  selection. `displayId` defaults to 0. An active Desktop uses its normal managed
  placement; otherwise this is an ordinary Android dialog Activity. No HOME or
  Desktop is acquired. Dialogs are not application-launcher entries or restored
  windows. Back, outside dismissal and task close cancel the request.
- `notification.post`: title, message and up to three `{id,label,reply}` actions.
  `reply:true` collects an inline text response. Tapping the body returns the
  reserved `actionId:"open"`; a button returns its own ID, and a reply includes
  `text`. Swiping away cancels. The first answer completes the request and removes
  the notification. Buttons publish data, not stored shell commands or privileged
  callbacks; the waiting script decides what to do next under its own authority.
  Script and terminal message channels are also included in MagicDesk's
  notification center and `list_notifications`; runtime status notifications
  remain excluded. Inline replies use Android's notification UI.
- `interaction.result`: read by exact `requestId`, optionally event-wait for
  `waitMillis` (0-30000). Reads do not consume the response. A wait ending with
  `state:"pending"` is not an answer and does not close the UI.
- `interaction.close`: cancel a pending request. Repeating it cannot overwrite a
  completed response. Closing an unknown request still returns `not_found`.

Creation returns acceptance with a generated `requestId`, not proof of visible
UI or a user answer. Do not replay creation after a lost response. States are
`pending`, `completed`, `cancelled`, `expired`, `failed` and `not_found`.
`presented` means the dialog resumed or Android accepted the notification;
another window, DND or lock-screen policy may still obscure it. An asynchronous
presentation failure is recorded as `failed` with `failure` detail.

Requests live for `lifetimeMillis` (1000-86400000, default one hour). One-shot
expiration closes their UI independently of result waits. The registry retains
up to 64 requests and admits at most 16 pending interactions; pending entries
are never evicted to admit more work. Completed entries may be evicted by newer
requests. Runtime exit cancels pending work. Process restart loses responses;
old notifications are removed when the interaction service next initializes.
`not_found` never proves that a user accepted or cancelled a request. Repeated
reads are safe only while that exact result remains retained. Text is bounded
to 8192 characters; replies are not copied into the diagnostics event journal.

Example for an ordinary MagicDesk shell, with no `jq` or Python:

```sh
request=$(magicdesk dialog.show --type text --title 'Archive name' \
    --initialText backup --field data.requestId) || exit 1
trap 'magicdesk interaction.close --requestId "$request" >/dev/null' EXIT
while :; do
    state=$(magicdesk interaction.result --requestId "$request" \
        --waitMillis 30000 --field data.state) || exit 1
    [ "$state" = pending ] || break
done
[ "$state" = completed ] || exit 1
name=$(magicdesk interaction.result --requestId "$request" --field data.result.text) || exit 1
printf 'Chosen name: %s\n' "$name"
```

The loop repeats a bounded event wait, not state polling. Validate user input
for its intended use and quote it as data; never evaluate it as shell code.

```sh
magicdesk notification.post --title 'Build finished' --message 'APK is ready' \
    --actions '[{"id":"files","label":"Open folder"},{"id":"answer","label":"Reply","reply":true}]'
```

Use the returned request ID with the same result wait. Only after a
`completed` result with `actionId:"files"` should the script call `open_file`
or open Files. Notification clicks themselves do not launch an application.

## Result Contract

Every `tools/call` result has a per-tool output schema and this common envelope:

```json
{
  "success": true,
  "message": "condition matched",
  "data": {},
  "error": null
}
```

Failures retain the same shape. `error.code` is stable and machine-readable,
`error.retryable` indicates whether a later state change can help, and
`error.observation` contains the last relevant state. Invalid filters and
cursors are tool failures rather than transport-level JSON-RPC exceptions.

When a command has a specific next observation, read `data.followUp` (or
`error.observation.followUp` on an uncertain outcome). Invoke its `tool`
with its `arguments` under that tool's normal permissions. A `kind` of
`result` follows a specific attempt, such as an APK update or Activity result.
`state` checks a condition: for example, seeing an app's UI on a display
does not prove a new task was created. Add a more specific UI selector when
you need to confirm a particular screen. A follow-up never repeats the action.

`OUTCOME_UNKNOWN` means a dispatched action has no confirmed completion, for
example because its callback wait expired or was interrupted. This is not
cancellation or proof of failure. Its observation contains
`completionConfirmed=false`, `operationMayContinue=true`, and `safeToRetry`.
Do not automatically replay creation, launch, Close Desktop, task toggles or UI
actions: inspect their state first. Repeating Close Desktop can target a newly
started workspace. Terminal-launch uncertainty retains `terminalId` for
`terminal.status`/`terminal.list`; application observations retain known task
or display identity. A transport disconnect is likewise not cancellation.

`remove_display` is safe to repeat with the **same** `displayId` and `uniqueId`.
Concurrent requests join the original cleanup; an absent display succeeds
without doing anything. A live display with a different identity is rejected,
as are live displays not owned by MagicDesk and built-in displays. Successful
release may precede Android's display-removal publication; use
`wait_for_state(condition="display_absent", displayId=...)` to observe it.
The 20-second callback deadline does not cancel removal, and its
`OUTCOME_UNKNOWN` explicitly permits an identical retry. Do not substitute a
new display's identity when retrying an old operation.

## State and Observation

The MCP catalog exposes unqualified tool names such as `get_state`; clients
add the configured server name, so documentation uses `magicdesk.get_state`.

Use `get_diagnostics` with `{"section":"performance"}` to see the live
display IDs, SystemPerformanceHinter sessions and their display presence.
An unavailable snapshot is not an empty list. `transitions` reads the WMShell
queue independently. `services` returns the capability summary. `displays`,
`input`, `graphics`, `capture` and `events` build just that part of the report.
Omit `section` for the full automation report. The initial stderr of a failed
Linux window launch is reserved for the local Diagnostics screen and its exports.

`get_state.services` reports independent prerequisites, including `terminal`
and `graphics` (available through User without a privileged service), and
`desktop` (API 35+, shell/root access, configured windowing and no pending
Android restart). Each launch additionally checks its selected executor;
service availability never authorizes a silent switch to User.
Desktop readiness uses the shared read-only setup observation, not process-local
startup authorization. Its missing reasons distinguish `desktop_setup_checking`,
`desktop_setup_unknown`, `desktop_setup` and `device_restart`. These are not
client grants or successful windowing probes; the normal start path still checks setup.
`desktop.shellMode` separately reports `native` (WMShell advertises desktopmode),
`basic` (valid WMShell help without that provider), or `unknown` (not observed).
This is the same observation used for the panel's Limited/Unverified status,
not an additional service prerequisite or a guarantee of native caption behavior.
X11 and Wayland startup additionally validate the selected executor and keyboard data.
Local interactive launch without shell does not imply that background
MCP placement or global task observation is available.

Normal read tools include:

- `magicdesk.get_state`: workspaces, shared HOME lease, shell, platform, runtime, MagicDesk-owned UI,
  actual focused input windows, and system error dialogs;
- `magicdesk.list_displays`: display modes, dimensions, density, and work area;
- `magicdesk.list_tasks`: task focus, visibility, bounds, display, native and
  normalized window modes, rendered-window state, process health, and blocking
  system dialogs;
- `magicdesk.list_apps`: launchable Android activities;
- `magicdesk.get_app_presentation`: saved System or Custom interface scale and
  the density resolved for the active desktop display;
- `magicdesk.list_ui_elements`: live MagicDesk controls with stable semantic
  ids, roles, labels, state, supported actions, and display-coordinate bounds;
- `magicdesk.get_events`, `magicdesk.get_diagnostics`, and
  `magicdesk.get_self_test`;
- `magicdesk.capture_screenshot` and `magicdesk.sample_pixels`;
- `magicdesk.get_recording_status`.

Diagnostics separate `Compatibility defaults`, `Compatibility overrides`,
`Compatibility next session`, and `Compatibility active session`. Missing
overrides follow platform recommendations; `inactive` means no leased session.
Input diagnostics report direct physical-device routing, the virtual phone
pointer, and the key-only shortcut filter separately. The routing snapshot
includes owned ports, active associations, and missing or unexpected routes.
Changing a compatibility preference affects the next session, not current
ownership or pending cleanup. Native pointer statistics and routing snapshots
are collected on demand, without another periodic query.

Display-power diagnostics distinguish command declarations
(`display.power_off`, `display.power_restore`) from the active phone-screen
guard and its protected UIDs. On Nubia, `vendor.cpu_freezer` checks the actual
protection interface. These probes change neither display power nor UID state.

The `Windowing policy` report line separates shared focus verification,
optional stale-focus repair, and secondary display freeform-default preparation.
Disabling repair does not remove the workspace command's input postcondition.

Task and application lists accept filters plus `limit` and `cursor`. Returned
pages contain `count`, `total`, and a nullable `nextCursor`.

Each `get_state.workspaces[]` record has a local `ui` snapshot of the taskbar,
Start, popup, wallpaper and desktop plane. `get_state.runtime` reports the
shared touchpad and control-panel visibility. Bounds are included for surfaces
owned by each desktop host. Screenshot capture returns PNG bytes as MCP image content and
does not create a file. Pixel sampling reads up to 64 coordinates in one shell
capture operation and returns exact ARGB and component values.

`get_state.graphics[]` and `graphics.list` expose the same retained X11/Wayland
sessions: identity, lifecycle, native windows, Android hosts and shell binding.
Native `windowId` is scoped to `sessionId`; it is not an Android `taskId`,
`displayId`, workspace residency ID or shell `surfaceId`.
Windows report title, app identity, role, parent, dimensions, constraints,
fullscreen and maximization requests. Constraints include paired base/increment/
aspect resize rules. `interaction` carries the native request revision, pending
activation/minimization action and attention; Android focus/concealment remain
host observations, not inferred from request acceptance.
`actual=null` means unavailable, not false.
Requested state is not proof of a completed Android transition.
`protocolDetails` preserves protocol-specific information: X11 session display,
DPI and file environment, and each X window's instance/class and host
management. Tokens, Xauthority cookies and startup commands are omitted.
`executor`, `executorUid` and `serverUid` distinguish command identity from
the server: User and Shell sessions run their display server as the ordinary app UID.
Launch a User or Shell Linux `.desktop` recipe with `launch_desktop_entry`, or pass an
entry script as `terminal.open`'s shell command for a terminal-only chroot.
Neither route requires Desktop or a separate container-management MCP API.
`runtime.graphicalSessions` counts
both protocols. The **Linux graphics** built-in uses ordinary tool placement and
remains available without Desktop. `services.graphics` describes executor
availability; individual protocols still validate their launch requirements.
`list_desktop_entries` exposes each recipe's `graphics` selection as
`{protocol: x11|wayland, mode: application|desktop}`, or `null` for a non-graphical
command. `launch_desktop_entry` uses that selection through Start's shared launch
coordinator, including recipe reuse and `instance=new`. Acceptance is not a mapped
client window; observe the graphical catalog and Android task separately.

`graphics.set_scale(sessionId, scalePercent)` sets the Linux interface scale
for either protocol, from 50 to 200; 100 restores automatic host scaling.
It requires `control`, not Desktop or shell access. The common session fields
`scalePercent` and `scalePersistent` report the selected percentage and whether
the session has a launcher profile. Saved changes apply to matching live sessions
and subsequent launches. Ad-hoc sessions are adjusted independently without
saving a profile. X11 publishes settings/DPI; Wayland updates host output scale,
constraints and dependent placement. Client settings can override toolkit behavior
or require a restart; command acceptance is not proof of client relayout.

`graphics.inspect_window` reads one live window family by `sessionId` and native
`windowId` from that catalog. It requires `content`, not Desktop or shell access.
`limit` is 1..256 (default 256). The selected window comes first, followed by
related dialogs, popups and real children, including unmapped/InputOnly windows.
For X11, each entry exposes `parentId`, `transientFor`, `clientLeader`, title, type, bounds,
mapping flags and exact keyboard focus. `parentId` is actual X ancestry, not
the dialog's transient relationship. This is not a toolkit accessibility tree:
buttons and text fields need not have separate X windows.

X11 bounds use X-root pixels, not Android pixels. `mapped` and `realized` do not
prove that a window is unobscured. The separate `focus` record retains an exact
XID even outside the returned family, or reports `none`, `pointer_root` or
`unknown`. Missing windows return `found=false`; bounded traversal reports
`truncated=true`, never a silently complete tree. XIDs can be reused after a
window is destroyed, so do not retain them as persistent identities.

Wayland inspection reports owner surfaces, popups and subsurfaces, including
related child toplevels. `ownerWindowId` identifies each toplevel's local origin;
these bounds are not global desktop coordinates. Surface IDs last only for the
session. `nativeAtomic` states whether the native family came from one event-loop
snapshot; related Wayland toplevels can require separate snapshots.

`hosts` identifies Android `taskId`/`displayId`, native `windowId` (zero for an
X11 whole-desktop viewer; the nested compositor toplevel for Wayland), focus,
attachment and aspect-fit `content.bounds` in
Android display pixels. `managed` and `workspaceId` link hosts to managed tasks;
an unavailable ownership observation reports `managed=null`. `state` is confirmed
managed-task state or null, never a reconstruction from the client's request.
Inspection also returns the session's current `catalog` of native toplevels.
Host observations follow the native snapshot (`atomicWithHosts=false`); a task
screenshot is another observation, not an atomic capture. Attachment does not
prove rendered or unobscured pixels. Display bounds are not task-local crop
coordinates. Inspection never focuses, moves, resizes, acquires an output
or subscribes to polling. Connection closure and protocol reply deadlines fail
pending reads; repeating a read has no window side effects.

```json
{"sessionId":"session-from-get-state", "windowId":2097153, "limit":128}
```

`inspect_workspace(workspaceId)` reads the existing shell model: output, work
and panel areas, resolved surfaces, logical layers, keyboard policy, paint and
layout input bounds, edge reservations and managed tasks. External surfaces
carry their `sessionId` and binding-local `localId`; MagicDesk surfaces have no
Linux session. `layerPresented` is shell policy, not proof of visible pixels.
`tasksKnown=false` makes retained task state unavailable for assertions.
Inspection never starts Desktop or adds another framework task observer.

`wait_for_state` supports `graphics_ready`, `graphics_session_absent`,
`graphics_window_present/absent`, `graphics_host_attached`,
`graphics_window_state`, `shell_surface_present/absent` and `task_state`.
They wait on existing catalog, host and workspace events, not periodic queries.
Window absence means destruction or the end of its exact owning session, not
unmapping. Session absence also has its own condition. Omit `windowId` from `graphics_window_present` to await the first
mapped client without guessing its identity. Set `parentWindowId=0` to wait
for a mapped window with no parent, even if a child maps first. A positive
`parentWindowId` restricts this presence wait to directly related catalog windows in the same
session, for example a file dialog whose ID is not yet known. It uses the shared
published parent relationship, not toolkit widgets or recursive descendants;
an optional `windowId` further restricts the match. It observes only the shared
toplevel catalog: X11 transients exposed solely by `graphics.inspect_window`
family inspection are outside this wait's coverage.
`graphics_family_present/absent` instead inspect the selected native family on
its protocol event loop, triggered by existing family-change notifications.
They require `sessionId`, positive owner `windowId`, and `memberId` or
`memberType` (or both). Optional `memberParentId` matches the direct native
transient/surface parent. Types are those returned by `graphics.inspect_window`,
including X11 `dialog` and Wayland `popup`/`subsurface`; they are not widget roles.
Presence requires a mapped match. Absence requires no mapped match in a complete,
non-truncated inspection, or the end of the exact session. Inspection failures
are errors, not absence. These conditions additionally require `content`
permission, checked again before returning a potentially long-running result.
An optional `windowTitle` filters mapped catalog entries by their exact client
title (at most 4096 characters), together with the other selectors. Title changes
use existing catalog events; they do not certify document contents or rendered
pixels. These require their own observations.
For host/state conditions, zero
selects a whole-desktop viewer. Shell-surface conditions require a live workspace and match mapped
surfaces. State predicates require `state` and `enabled`; unknown state never
satisfies a negative assertion. Select `taskId` when a native window has several
hosts. A wait timeout does not cancel a dispatched mutation.

`get_state.windows` distinguishes Android's focused application record from
the actual focused input window on each display. This matters when a crash,
ANR, permission, or other system-owned window is above an application whose
task still looks active. Each task's `health` reports whether its application
window is rendered, whether it owns input focus, whether a replacement process
is alive, and whether a system dialog blocks it. Process failures come from the
existing shell task observer; input-window state is read through the shell
service and does not create another observer.

Semantic UI elements are registered by the controllers that own their real
Android `View` objects. For example, `taskbar.start`, `panel.start`,
`start.tab.apps`, and `open_tasks.task.<taskId>` identify controls without
screen coordinates. `magicdesk.invoke_ui_action` accepts an id returned by
`list_ui_elements` and one of that element's advertised actions. It calls the
same click or context-menu listener as user input; MCP does not contain a
parallel menu policy.

`list_ui_elements` also exposes visible fullscreen Start, including HOME and the
independent Apps screen. Its `start.*` IDs are local to that window;
`start.display` chooses its launch destination (initially **Current**).
The action's `displayId` addresses the window containing the control, not the
selected launch destination. Phone HOME
actions are `phone.controls`, `phone.touchpad` and `phone.close_desktop`.
The registry is removed when that Start stops; this does not create another
desktop session or a background UI observer.
A visible registered Start remains addressable when keyboard focus is on another
display. Within one display, a focused registered window takes priority; multiple
unfocused registered windows are not selected arbitrarily.

## Display Preparation

`get_state.workspaces` contains one record per admitted workspace. Each record
has a residency `id`, `engine`, `displayId`, `outputDisplayId`, `active`, `starting`,
`hostTaskId`, `controlsInput`, and its local `ui` snapshot. A MagicDesk workspace
exists for the lifetime of its window host. For System, the IDs remain
available during preparation before host registration. The residency ID survives
host recreation, not Close. A `target` contains `workspaceDisplayId` and an
`output` object with `displayId`, `kind`, `profileKey`, and `activationSource`.
The workspace target retains a direct binding to its Android display. A portable
workspace uses a separate Viewer presentation edge to another output; that edge
appears in `presentations`, not as a mutation of the workspace target.
Output kinds are `built_in`, `wired`, `wireless`, and `simulated`; the `phone`
launch/self-test target still means the system default display.
`get_state.homeLease` reports shared phase, closing display, membership and
`homeRole` (false for an ordinary host without launcher-role ownership);
it is not a fresh Android role-holder query. `get_state.inputControl` independently reports
`requestedDisplayId`, `readyDisplayId`, `transitioning` and `error`, including
manual control without Desktop or on a different display.
`inputControl.keyboardPlacement` reports the last placement operation, not
keyboard visibility. With no external target or no result yet it contains only
`status: "inactive"`. Otherwise it includes `displayId`, `requested`, `observed`,
`observedCode` and `error`:

- `applied`: the observed policy matches the request (`local` or `fallback_display`).
- `different`: Android returned another known policy, including `hide`.
- `unknown`: Android returned an unrecognized `observedCode`; `observed` is `unknown`.
- `failed`: the operation failed. `error` gives the reason, `observed` is
  `unknown` and `observedCode` is null.

These results do not invalidate `input_ready` or `pointer_ready`.
Launch, task, UI and injected-input commands continue to address logical Android
displays. Viewer presentation bindings are separate from these task targets.

`list_displays` publishes source, uniqueId, dimensions, densityDpi,
defaultDisplay, builtIn, canHostDesktop, requiresPortableDesktop, owned and canRemove. Default-display
identity is separate from built-in topology; additional built-in panels remain
ineligible for Desktop until verified. These are live display identities, not
desktop-session records. A wireless connection may already be listed before
MagicDesk starts on it.

`name` is the user-facing label, preferring Android's product name for external
devices when available. `systemName` retains the unmodified Android display
name. Product labels do not affect display identity or saved profile keys.

Without privileged access, `list_displays` still supplies the public inventory
and exact selection addresses. `identityScope=connection` means the `uniqueId`
expires on disconnect or MagicDesk process restart, rather than identifying a
physical monitor. Transport can be `unknown`; `builtIn`, `profileKey`,
`originProfileKey` and `profile` are null when unavailable. Privileged inventory
uses `identityScope=system`. UI-driven ordinary launches can use public Activity
options without shell; background MCP launches still require the privileged
launcher. Discovery does not authorize input injection, capture, trusted display
creation or task transfer.

`profileKey` identifies each display's own settings; `originProfileKey` identifies
the transitive creation origin and does not follow Viewer attachment. `profile`
contains explicit saved `densityDpi` and virtual creation `width`/`height`, with
null for unspecified values. The top-level dimensions/density remain live Android
state. A child profile can be changed without writing to the originating profile.

Display metadata also reports `alwaysUnlocked` (Android's actual keyguard-exempt
flag), `secure` (Android's output capability) and
`protectedContent` (the protection policy of a MagicDesk-owned virtual source).
`list_displays.canCreateProtectedDisplay` reports the current privileged service's
secure-output permission: true/false, or null when unavailable/unknown.
`protectedDisplayPermissionError` contains any permission-query failure.
`canCreateAlwaysUnlockedDisplay` and `alwaysUnlockedPermissionError` report the
independent keyguard-exempt creation permission using the same unknown/error contract.

`canHostDesktop=false` rejects only direct managed Desktop startup, not ordinary
tool placement or Viewer output. In particular, untrusted public displays may
accept a privileged Viewer launch but cannot host organizer-created task areas.
`start_desktop(displayId=..., engine="system")` uses the portable launcher when
`requiresPortableDesktop=true`; `portable=true` explicitly requests it on other
outputs and requires `displayId`. It keeps the existing output Viewer, otherwise selects
an unassigned owned virtual source of the same resolution with the fewest managed
applications (ties: matching origin, then lowest ID), or creates one. Existing
DPI/origin are preserved. A new source uses the output's explicit saved DPI, or
the same resolution-based density recommendation as direct external Desktop
(1920x1080 defaults to 160 DPI); explicit System uses the output's live density.
Portable completion returns the logical source as `id`
and the requested output as `outputDisplayId`, plus `portable=true`. Desktop
startup and visible Viewer attachment complete before success; a wait timeout
does not cancel either. Inspect `workspaces` and `presentations` after uncertainty.
Input and subsequent Desktop commands address the source, not the output. The
explicit creation/start/`open_builtin(builtin="display_viewer")` workflow remains available.
Viewer launch and attachment errors remain authoritative.

`send_key` and `input.key_chord` address the logical Android display. A visible
fullscreen **output** binding presents its source; address that source ID for
keyboard input. A hidden or windowed Viewer does not reserve the display for
keyboard addressing. Commands neither acquire focus nor redirect keys.

- `create_display(width, height, densityDpi, type, protectedContent, alwaysUnlocked, sourceDisplayId, sourceUniqueId)` creates a `virtual`
  (headless, default) or `overlay` (phone preview) display without starting HOME.
  All parameters are optional. Without a reference the defaults are 1920x1080
  at 160 DPI. `sourceDisplayId` supplies a creation reference, including display
  0; optional `sourceUniqueId` rejects a stale reference and requires its ID.
  Omitted dimensions inherit the reference's current logical resolution; omitted
  density inherits its explicit saved DPI, otherwise its live density. Explicit
  dimensions/DPI override that snapshot without losing origin. This neither
  attaches a Viewer nor moves applications. The new display gets a separate
  profile with the reference's flattened origin, so deleting an intermediate
  source does not break future inheritance. A profile-save failure after
  allocation returns `created=true` and the retained display identity; inspect
  it rather than creating a duplicate.
  Several headless displays can coexist; only one Android overlay can be
  created without rewriting an existing overlay set.
  Owned virtual displays do not request system navigation decorations. Detaching
  or reattaching a viewer preserves the source's original creation flags.
  `protectedContent` defaults to false and is only supported for `virtual`.
  It requires `CAPTURE_SECURE_VIDEO_OUTPUT` in the current privileged service
  and creates a secure source with a protected detached sink. Creation fails
  explicitly if unavailable; it never elevates the service or falls back to
  an ordinary source. The UI exposes the same option as **Protected content**.
  `alwaysUnlocked` is a separate, default-off option for owned virtual displays.
  **Available while phone is locked** exposes the same policy in the creation UI.
  It requires `ADD_ALWAYS_UNLOCKED_DISPLAY` in the current service and its own
  display group. Android's returned flag is verified; rejection never silently
  falls back or elevates identity. The option is not inherited from display
  profiles or remembered as a creation default. It does not keep the display
  powered or protect application processes from firmware freezing by itself.
- `start_desktop(displayId, uniqueId)` starts on exactly the selected display.
  The optional uniqueId prevents stale selection after hotplug. Do not combine
  this form with the target convenience selector. Wait for `desktop_active`;
  command acceptance does not mean the host has appeared. The active/inactive
  conditions also wait for the shared startup/cleanup operation to finish,
  so a matched result permits the next session command.
  Repeating an explicit display request for an active workspace also returns
  its current or last Viewer output, selecting that source again when another
  source replaced it. This does not create a Viewer or change its fullscreen
  setting. `desktop_active` alone does not establish Viewer readiness; inspect
  `list_displays.presentations` and the output UI after this navigation request.
- `close_desktop(displayId)` closes only that workspace and leaves its display
  connected and reusable. An acquired HOME role is returned when the last workspace closes.
  Omitting a Desktop destination is permitted only when exactly one workspace
  exists. Multiple workspaces require an explicit display ID; the server does
  not silently choose the input display.
- `remove_display(displayId, uniqueId)` only removes a MagicDesk-owned display.
  It first closes any session on that display, releases its selected input and
  waits for window transitions.
  Then wait for `display_absent`; a removal request is not a display-loss event.
- `start_desktop(displayId, engine="magicdesk")` opens Windowed desktop
  directly or, with `portable=true`, in a Viewer. With either `displayId` or
  `target` and no engine, a live desktop on the destination wins, then the
  panel's global preference for new desktops. With `portable=true`, the
  destination is the source currently attached to the output, not a desktop
  behind the Viewer. An explicit engine does not
  write the preference. `target="auto"` looks for wired, then wireless output.
  Without either, System uses a simulated display and MagicDesk uses the phone.
  To run MagicDesk on a virtual display, create it first and pass its `displayId`.
  Select `system` explicitly when testing WMShell. Use `desktop_active` and
  `desktop_inactive` for both. When a window is still open, closing a
  MagicDesk workspace requests confirmation. Inspect `confirmationRequired`.
  Close the windows first for unattended cleanup.
- `open_builtin(builtin="display_viewer", displayId, placement, viewer)` uses
  the ordinary built-in launch command. The optional `viewer` object contains
  `sourceDisplayId`, `mode` and `immersive`; it is rejected for other built-ins.
  Without options, Viewer opens its source selector. An explicit source waits
  for Surface attachment, not the first rendered frame. Built-in sources use
  their individual IDs, including 0. Neither mode starts Desktop or claims input.
  `mode="mirror"` is the default and creates another Viewer window using normal
  managed or independent placement. It mirrors even owned virtual sources,
  without replacing another Viewer. `mode="output"` requires an explicit source
  and independently resolved placement (`display` or `phone` guarantees it). It reuses the output's
  fullscreen Viewer, connecting owned virtual sources directly and mirroring
  other sources through WindowManager. Repeating an output request reuses its
  binding and applies the requested immersive state. `immersive` hides Viewer
  controls and requests immersive system bars; it does not change task ownership.
  It requires a source and defaults to true in output mode, false in mirror mode.
  Output `uniqueId` has the same stale-selection check as other built-in launches.
  Protected sources require a secure output and use a secure SurfaceView.
  An incompatible exchange is rejected before detaching either old binding.
- `select_display_viewer(viewerId, sourceDisplayId)` changes only presentation.
  Output attachments exchange sources with another output attachment if needed;
  ordinary mirror windows never exchange bindings or change physical input. Omitting
  `sourceDisplayId` selects the previous source. Completion commits both bindings,
  waits for visible participants' attachments and any already-acquired input
  handoff. A hidden viewer attaches when shown; it does not block the visible
  peer and remains `ready=false`. Task IDs, display IDs,
  window bounds and density do not change.
- `close_task(taskId)` closes the Viewer window through normal task controls.
  For a hosted application it requests a client close (`WM_DELETE_WINDOW` for X11,
  a close request on the Wayland toplevel). The client can ask to save or decline.
  Only observed `task_absent` means
  that window has closed; acceptance is not a promise that a client will agree.
  Direct system-caption removal may replace an X11 host with a new Android task
  while its client remains alive. Track its `sessionId`/X window ID and inspect
  the current hosts instead of treating the old Android task's absence as client exit.
  Its Activity lifecycle releases the presentation, retaining both displays,
  applications and any Desktop. Direct sources return to their own sink;
  a mirror releases only its copied scene. Output-mode cleanup cancels pending
  Viewer input acquisition and releases its selected source without superseding
  a later explicit input selection. Mirror windows do not change physical input.
  Use `list_displays.presentations.taskId` or `list_tasks` to identify the window.
  Closure acceptance is not a synchronous Surface-release guarantee: observe
  `task_absent` and disappearance of its presentation before reusing its source.
  An already absent task retains `close_task`'s task-not-found result; callers
  can treat observed absence as their completed close condition.
- `force_stop_app` takes exactly one of `appIdentity` or `taskId`. An Android
  identity remains package-wide. A task with a hosted client targets that
  X11 or Wayland client instead of stopping the Android host package. Forced
  disconnect is not a save request: all windows sharing that connection can
  vanish. A whole-X11-desktop host selects its entire session; closing a whole
  Wayland desktop viewer detaches it without ending the session. This action
  requires `input_tests` permission.
- `control_display(displayId)` explicitly routes phone-attached physical mice
  and keyboards and enables the phone touchpad for an external display. Use
  `-1` to release input and restore prior routing. Completion confirms routing,
  not virtual pointer readiness. Observe `input_ready` with
  the same display ID (including `-1`); `pointer_ready` separately verifies the
  phone mouse transport. No HOME or Desktop is acquired. Desktop shortcuts are
  enabled only when the selected display hosts its prepared workspace.
  Without Desktop, a focused whole-Linux-desktop host receives modifier chords
  and system keys through the shared key filter, including Alt+Tab, Alt+F4 and
  Super. Power/volume and Ctrl+Alt+Tab remain host controls. This requires the
  key-filter Accessibility service; synthetic MCP keys do not reproduce its
  physical-keyboard admission checks.
  On Android 14, routing additionally requires Android's global pointer target
  to match. A failure includes the observed target and preparation instructions;
  the command does not change system desktop policy or display configuration.
  After enabling **System desktop mode on external displays** and reconnecting
  the screen if needed, repeat the request with its current display ID. Repeating
  a failed selection retries acquisition; repeating a ready selection is a no-op.
- `move_task(taskId, displayId, placement, mode, uniqueId)` reuses an existing
  current-profile app task. `placement=auto` follows Desktop availability;
  `desktop` requires a workspace and `display` selects independent placement.
  `mode=auto|windowed|fullscreen` controls presentation; independent freeform
  requires Shell access and supporting firmware (not stock Nubia windowing).
  Same-display requests can change ownership or mode, not just
  focus. Optional `uniqueId` checks the destination identity. The task and its
  source are revalidated; launch acceptance must be followed by task/UI
  observation. This action never claims input. Built-ins also retain `open_builtin`
  and terminal-session entry points using the same destination policy.

`list_displays.presentations` reports each viewer's binding UUID, Android `taskId`
(-1 before Activity registration or for a presentation window), exact source/output
display identities, `mode` (`output` or `mirror`, matching launch options),
`windowHost` (`activity` or `presentation`), `transport` (`direct` or `mirror`), attachment `ready`, `immersive`, error and
`protectedContent`. Only output-mode Viewers
participate in output attachment navigation and Show Desktop return destinations.
Protected Viewer surfaces can be black
in ordinary screenshots/recordings; this does not make protected video available
through scrcpy. This is protected presentation support, not a guarantee that a
particular DRM application or external output will accept playback. Viewer
operations publish `display/presentation_changed` events. `OUTCOME_UNKNOWN`
means only the callback observation expired; it never cancels an operation.
Re-list presentations after an uncertain switch, especially before repeating
a previous-source action that would otherwise switch back again. Capturing a
viewer output captures its scaling and letterboxing; capturing the source
continues to use original logical coordinates.
Loss of the privileged viewer lease clears readiness and reports an error.
Selecting the same source retries the binding; stale errors from a previous
connection cannot invalidate a new one.

The control panel's **Show another display...** selects a source for the chosen
output; each source shows its name, ID and Desktop status. It and **Start portable
desktop** both request fullscreen output without Viewer controls, reusing
the output's existing Viewer when present. **Display Viewer** is
an ordinary built-in application, opened through Start or
`open_builtin(builtin="display_viewer")` with the standard placement options.
By default it starts with a source selector and mirrors, without taking over an
output binding. Several windows may view the same source, subject to cycle and
protection checks. Automation requests `viewer.mode="output"` to show a retained
source like **Show another display...**. This does not reacquire released input.
**Stop showing** replaces **Show another display...** on the output and ends only that
presentation, not its source display or Desktop, and does not disconnect the
output's HDMI/wireless transport. It is optional before unplugging or switching
sources. MCP and the built-in CLI use the same launch, source-selection and
task-close commands. For example, show source 12 on output 3:

```sh
magicdesk open_builtin --builtin display_viewer --placement display --displayId 3 \
  --viewer '{"sourceDisplayId":12,"mode":"output"}'
magicdesk list_displays
magicdesk close_task --taskId 123
```

Use `close_task` only for a registered Activity Viewer, replacing 123 with its
reported `taskId`. A presentation window has no task to close; use **Stop
showing** on the output instead. A launch observation timeout does
not cancel it. Re-list presentations before retrying, particularly in mirror
mode, where another launch intentionally creates another window.

Use the display ID from the panel or `list_displays` with the
[scrcpy example](../README.md#magicdesk-on-a-computer-with-scrcpy).
This views an existing display, not `--new-display`: disconnecting the viewer
does not remove MagicDesk's display. MagicDesk does not install a PC client,
start an ADB network listener, or implement another video/control protocol.

## Control And Tool Commands

Normal commands include:

- start or close a desktop session;
- launch, focus, close, or resize a task;
- set or reset an application's interface scale for managed Desktop tasks
  and Android windows inside Linux;
- change a task's managed window mode through the production transition
  gateway, including stable per-task fullscreen-plane ownership where the
  selected desktop policy provides it;
- directly change a task's raw Android windowing mode for diagnostics without
  creating or preserving MagicDesk fullscreen-plane ownership;
- arrange a task left, right, maximized, or restored through the same window
  transition path used by MagicDesk shortcuts;
- show Start or the desktop and open Files, Console, Task Manager, Settings,
  Application Profiles, or Diagnostics;
- inspect and invoke live desktop controls semantically;
- discover Android Activity, receiver, and service handlers without executing
  them;
- launch typed or raw Android Activity intents, open URIs and files, share
  content, and collect asynchronous Activity results;
- list and invoke dynamic, pinned, cached, or manifest application shortcuts;
- inspect and invoke notification `PendingIntent` actions;
- discover and execute Android App Functions where the framework supports it;
- launch a supported `.desktop` file through the shared launch coordinator;
- start, stop, and inspect screen recording.

Use `tools/list` as the authoritative command and argument catalog.

All `guest.*` commands require the MCP `shell` grant, including when they
run under the app UID. `guest.list` and `guest.inspect` read the named environment catalog of the
explicit `backend=app|shell` (default `shell`). `app` is the UI's **User**
executor; `shell` is **Shell**, including when its actual UID is 0.
The same selector applies to `guest.start`, `guest.launches` and `guest.stop`.
Omit `library` to use that executor's default, or pass an absolute path for
one operation (`--library DIR`). A missing default lists as empty; listing a
missing explicit library fails without creating it.
`guest.start` takes literal `shroot` arguments and accepts an optional client
`operationId`. Use a fresh ID before sending a command whose acknowledgement
could be lost. `guest.status` waits for output/exit revisions and returns a bounded output
tail, while `guest.cancel` cancels that operation's command tree. Accepted is not
completed, and cancelled is not rolled back. Receipts survive MCP disconnect but
not app restart. Up to 64 are retained; `instanceId` identifies the process.
For offline maintenance, use `arguments=["maintain", "/absolute/store/path"]`
with the store path from `guest.list` and the same executor. Omit `library`;
maintenance takes a path, not an environment name.
The same services support CLI, terminal and shortcut selection
without Desktop or Termux; no separate MCP container manager is created.

`guest.launches` lists native launch IDs across CLI, terminal and graphical
entry points. `guest.stop` cancels one exact supervised tree after validating
its retained record and pidfd; acceptance is not completion. Observe absence in
`guest.launches`. These IDs belong to native owners, not MCP operation receipts.
Stale records are reclaimed only after their lifetime lock is released.

`graphics.list`, `graphics.start`, `graphics.execute`, `graphics.stop` and
`graphics.open_window` address retained X11/Wayland sessions through the same
service used by **Linux graphics**. Starting selects an explicit protocol and
executor and returns a session ID before readiness; it does not open an Android
host. Its optional `connection` selects `auto`, Wayland-only `inherited`, or
User/Shell `routed` admission for independent guest connections. The latter
requires explicit address routes supplied by the guest launch adapter; it is
not a general cross-UID pathname socket. See [guest connections](shroot.md#graphical-connections).
`keyboardDirectory` is optional: User/Shell default to built-in layouts and Termux
uses its prefix. An explicit value accepts a host path or `guest:/absolute/store`; the latter
uses bounded export of `/usr/share/X11/xkb` from the selected guest namespace.
`graphics.list` supplies native window IDs; `graphics.open_window` uses the
ordinary tool placement options. X11 accepts window ID zero for its
whole-desktop viewer; Wayland accepts it for a session explicitly started with
`wholeDesktop=true`, borrowing the nested compositor's toplevel. Observation, shell execution and Android placement retain
separate MCP grants. The [Wayland guide](wayland.md) records its current scope
and input/client-launch limitations.

`graphics.inspect_session` takes one `sessionId` from `graphics.list`.
In addition to windows and Android viewer hosts, it returns `linuxSessions`
(connected automation agents, with their own session IDs and guest PIDs)
and `androidWindows` (authorized Android tasks displayed inside Linux).
For each such task, `displayId` is the private source and `outputDisplayId`
is the viewer's destination when available. `reportedClient` is the Linux
bridge's own PID and X11 XID or connection-local Wayland xdg-toplevel ID.
It is not a trusted handle or a claim that the outer compositor can enumerate
a nested desktop's clients. This inspection needs `content`, not shell access.

After `graphics.execute` or a background `console.execute`, call `get_operation` with the returned `operationId`
and optional `timeoutMillis` (0-30000). A pending result is `running`; the
wait never cancels the command. `succeeded`, `failed` and `cancelled` are
terminal. Check `exitCode` when available, `error` and the bounded output
tail. The result belongs to the submitted command, not to any children it
detached. The last 64 completed attempts survive session closure, not runtime
restart. Both submission and observation require `shell`.

`graphics.close_window` sends a protocol close request, allowing client save or
cancel dialogs. `force=true` disconnects that client, potentially closing its
other windows. Automatic shutdown after logout or the last client window waits
for pending `graphics.execute` results. A server created with `graphics.start`
remains available even if its startup client exits with an
error. `graphics.detach_viewer` closes only the selected whole-desktop
Android viewer; the server and clients remain. `graphics.stop` stops the session.
`graphics.close_session` requests normal closure of the current top-level clients
and stops the server once its window catalog is empty. Save/cancel dialogs remain
usable; `cancel=true` withdraws the pending server closure. It is not a guest OS
shutdown and does not promise to stop background jobs. Explicit `graphics.stop`
disconnects clients without waiting for their confirmation.
These operations do not require Desktop. Android focus, arrangement and closure
continue to use `focus_task`, `arrange_task` and `close_task` with the host task ID.
`set_task_state` explicitly sets fullscreen, work-area maximization or concealment
on either desktop through the same catalog gateway as Linux panels.
It returns acceptance; `wait_for_state` confirms actual state. No command starts
Desktop implicitly, and CLI commands come from the same schema and executor.

### Graphics Without An Android Screen

`graphics.start` accepts `offscreen: {width: 1280, height: 720}`.
For an existing session, use `graphics.set_offscreen` with its `sessionId`,
`enabled: true`, `width: 1280` and `height: 720`. This detaches Android
viewers without closing clients. Remove any Desktop shell integration first.
No Android display, virtual display or Activity is created. X11 retains one
desktop output (window ID zero); Wayland retains outputs for mapped top-level
windows and their dialogs. A whole Wayland desktop still requires a nested
compositor, just as in an Android viewer.

Wait for `wait_for_state(condition="graphics_output_ready", sessionId=ID)`;
`graphics.list` reports output dimensions, readiness, frame sequence and errors.
Readiness confirms an available frame, not that a particular application has
finished rendering. Observe its native window or accessible UI separately.
The usual `capture_screenshot`, `sample_pixels`, `move_pointer`, `click_pointer`,
`send_key`, `input.key_chord` and `input.gesture` accept `graphicsSessionId` and
an optional native `windowId` instead of Android display/task selectors. Select
`windowId` explicitly when several outputs exist. Coordinates are output pixels;
keyboard and pointer events enter the existing native protocol adapters.
Linux AT-SPI/D-Bus commands continue to use their separate `linux.list` identity.

`graphics.open_window` transfers presentation back to a normal Android viewer,
including on an explicitly created virtual display. The session and executor
remain the same. Disabling offscreen mode releases its outputs without opening
a viewer. **Linux graphics** exposes these same session and closure controls.
Offscreen mode does not itself hold the phone awake.

`magicdesk.set_app_presentation` accepts an `appIdentity` from `list_apps` and a scale from
50 through 200 percent. The percentage is display-independent; MagicDesk
resolves it against the active target's density on every launch or move.
`magicdesk.reset_app_presentation` restores System mode. Managed tasks
inherit their display density (`densityDpi=0` override). Android windows
inside Linux use the density supplied by their client. Responses describe
the saved profile and managed Desktop displays. Private window updates run
on their session workers; check `androidWindows` in `graphics.inspect_session`
for the applied window DPI.

`magicdesk.arrange_task` with `maximize` or `restore` is the normal managed
fullscreen/windowed command. It shares the production transition path with
taskbar and Alt+Tab. `magicdesk.set_window_mode` is intentionally raw and
exists for compatibility investigation: it changes Android's task mode
directly and can therefore reproduce firmware behavior that managed
fullscreen planes are designed to isolate.

The same `arrange_task` command accepts `left`, `right`, `top_left`, `top_right`,
`bottom_left`, and `bottom_right` for half- and quarter-window arrangements.
These use the Desktop work area, excluding the taskbar and system insets;
Android still enforces application minimum sizes. `restore` returns to the
pre-snap window geometry. MCP and the generated CLI share these arrangements.

On Windowed desktop, use `launch_app`, `open_builtin` or an application
entry with `placement="desktop"` and the workspace display ID. A transfer of
an existing single-instance app can require confirmation. `list_tasks` reports
the Android task ID once, with the frame's display, pixel bounds, focus,
`contentBounds`, `arrangement` and `minimized` state. `sourceDisplayId` identifies the private
application display for health checks. Android may omit private displays from
accessibility inspection. Use `capture_screenshot(taskId)` for the client and
the workspace's `contentBounds` for gestures; keyboard input goes to the
focused frame. Use `focus_task`, `close_task`,
`set_window_bounds`, `show_desktop` and task waits as on System. Here
`arrange_task` distinguishes `maximize` (keep the title bar), `fullscreen`,
`minimize` and `restore`. Raw `set_window_mode` and `move_task` cannot
reconfigure the private display. Closing a borrowed window returns its task;
wait for absence on the workspace, not necessarily global task termination.

Commands with input, content, or shell permissions include:

- `magicdesk.force_stop_app`
- `magicdesk.send_broadcast`
- `magicdesk.start_service`
- `magicdesk.clipboard.read_text`
- `magicdesk.clipboard.write_text`
- `magicdesk.clipboard.open`
- `magicdesk.clipboard.share`
- `magicdesk.clipboard.clear`
- `magicdesk.run_self_test`
- `magicdesk.send_key`
- `magicdesk.move_pointer`
- `magicdesk.click_pointer`

`move_pointer` injects a mouse hover at the requested display coordinates. It
does not reposition the hardware cursor; success means event injection was
accepted, not that the system cursor moved. The next `click_pointer` consumes
those coordinates once. With no pending coordinates, a click uses the session's
virtual mouse. `get_pointer_state` exposes `positionAvailable` and `x`/`y` only
when the observation identifies the requested display. Its separate
`observation` object retains raw coordinates with `displayId=null` if the source
cannot identify the cursor's display. Relay readiness does not prove that an
unscoped observation belongs to the desktop.

Clipboard automation uses Android's system clipboard through the same gateway
as Console and built-in UI copy actions. Reading is explicit, returns bounded
text plus MIME metadata, and may require a focused MagicDesk window under
Android clipboard privacy rules. Writing supports Android's sensitive-content
marker. These commands require the content permission; clipboard contents are
never exposed as an MCP resource, included in diagnostics, or declared as App
Functions.
`clipboard.read_text` optionally accepts `expectedText` and `timeoutMillis`
(0-30,000 ms, default 5,000 with expected text). It subscribes to Android's
primary-clip events before reading, then waits without polling. `matched=false`
means the observation deadline expired, not that Ctrl+C completed. Truncated
text cannot satisfy a match. Access denial still fails immediately; the listener
is released on match, expiry, interruption or error. This is an explicit
content-authorized operation, not a background clipboard monitor.
The text limit is 262,144 UTF-16 code units. Read results retain the original
`textLength` and report `truncated`; the returned prefix never splits a valid
surrogate pair and may therefore be one code unit shorter than the limit.
Oversized writes are rejected, not truncated.
`clipboard.open` accepts one clipboard URI or an HTTP(S) link, while
`clipboard.share` sends text and bounded URI items through Android's chooser.
Both preserve `ClipData` URI grants and use the shared Android launch gateway.
They support ordinary displays without Desktop and managed Desktop placement.

File commands use the separate read/write grants:

- `magicdesk.files.list`, `magicdesk.files.stat` and downloads require file read.
- `magicdesk.files.create`, `magicdesk.files.rename` and uploads require file write.

Console and terminal commands requiring the `shell` grant include:

- `magicdesk.console.open`, `magicdesk.console.execute`,
  `magicdesk.console.status`, `magicdesk.console.list`,
  `magicdesk.console.cancel`, and `magicdesk.console.close`;
- `magicdesk.terminal.open`, `magicdesk.terminal.list`,
  `magicdesk.terminal.status`, `magicdesk.terminal.read`,
  `magicdesk.terminal.write`, `magicdesk.terminal.send_key`,
  `magicdesk.terminal.attach`, `magicdesk.terminal.detach`, and
  `magicdesk.terminal.close` and `magicdesk.terminal.emit`;
- `magicdesk.tmux.list`, `magicdesk.tmux.open`, `magicdesk.tmux.panes`
  and `magicdesk.tmux.emit`.

`console.*` addresses headless command sessions. Each session is persistent,
has its own current directory and environment, and is owned by the shared
command runtime. At most eight such sessions may exist at once.
Console IDs are opaque and cannot select another session after a process restart.
`console.open` with `linuxSessionId` from `linux.list` enters that connected
session's user, namespaces and display environment. Otherwise select
`backend=app|shell|termux` (default `shell`); the backend cannot be combined
with `linuxSessionId`, which already owns its execution identity.
There is no global current distribution or implicit fallback. `console.list`
shows retained identities and availability. `console.cancel` cancels owned jobs
but retains the console ID; its next command starts a fresh shell in the same
environment and last known directory. Shell-local exports are lost on cancel.
`console.execute` normally returns bounded combined text output and exit status.
For long commands, generate a unique `operationId` (16-64 ASCII letters, digits,
underscores or hyphens) **before** sending the request:

```json
{"sessionId":"<console id>","operationId":"build_7127e01259f84b9b","command":"make check"}
```

With this field, acceptance returns immediately. Call `get_operation` with
that ID even if the submission response was lost. A timeout does not cancel
execution. An unknown ID is not proof that the command never ran. Never
replay it automatically. IDs still in the active set or the last 64 completed
receipts cannot be reused. Receipts survive reconnect, not runtime restart.
The result includes the exit code and confirmed working directory when known,
plus up to 16,384 characters of output and an `outputTruncated` flag.

One command at a time owns a console. `console.status` reports `busy` and,
for background work, `activeOperationId`. Supply the same `operationId` to
`console.cancel` to avoid stopping a subsequent command. Use another console
for concurrent work. Background execution and stdout redirection are exclusive.

The synchronous command's optional `stdout` object selects exactly one `terminalId` or `tmuxTarget`.
Omit `mimeType` to send raw terminal bytes; `image/png` encodes PNG as Kitty.
Redirected stdout is not copied into the response: `stderr`, `stderrTruncated`
and `stdoutDelivery` report diagnostics and PTY delivery separately from
`exitCode`. `console.close` cancels source jobs, never the destination terminal
or tmux server. See [streamed command output](terminal-integration.md#command-stdout)
for lifecycle, graphics and partial-delivery semantics.

`terminal.*` addresses retained Console sessions by opaque
`terminalId`. It can inspect task/display identity, shell PID, dimensions,
working directory, backend, OSC title, derived task label, and optional
foreground PID/process group/executable; read the textual viewport or bounded
scrollback; and write text or semantic key events directly to the PTY. These
operations do not use screenshots or synthetic pointer coordinates.
`terminal.list` is a fast registry snapshot; `terminal.status` refreshes the
reported working directory and foreground process from the live PTY.
Its `semantics` object also reports OSC command history, progress, the last
notification and bounded live-screen link spans. `terminal.read` accepts
`scope=command` with a `commandId` from that history; expired/missing output
returns `available=false` rather than a fabricated empty result. See
[terminal integration](terminal-integration.md) for coordinates and limits.

`terminal.open` accepts an optional `backend` of `app`, `shell` or `termux`.
The default is `shell`; `app` runs under MagicDesk's UID without Shizuku or root.
A Termux terminal requires the installed Termux app, its
external-command setting, and the `RUN_COMMAND` permission; after launch all
other `terminal.*` operations are backend-independent.

`terminal.emit` is slave-side output, unlike the keyboard input of
`terminal.write`. It works for retained User, Shell and Termux PTYs. `tmux.panes`
discovers live pane targets, and `tmux.emit` writes output before tmux parses it,
including for detached sessions. Both emit commands take exactly one of `text`
or `dataBase64` (up to 65,536 decoded bytes), return `bytesWritten`, and must not
be automatically retried after partial or unconfirmed completion. They use the
`shell` grant without Desktop. See [peer output](terminal-integration.md#peer-output)
for target lifetimes, graphics, terminal-state conflicts and CLI examples.

**Settings > Integrations** selects the Termux and Shizuku manager packages;
each field accepts a semicolon-separated list. At the next MagicDesk process
startup, the first installed package is selected from left to right. Compatible
forks use the same command APIs. `get_state.integrationPackages` reports the
selected package, configured list and pending restart. Restart status compares
the saved list with the startup list, not with the single selected package.
`shell.managerPackage` names the selected manager,
and `termux` reports the resolved command service and any availability error.
MCP commands use the same selection as the UI, never an independent backend.

`terminal.open`, `terminal.attach`, `tmux.open` and `open_builtin` accept a
`placement`: `auto` (selected display, sole Desktop, or phone when none exists), `phone` (ordinary display 0),
`display` (ordinary fullscreen on an explicit `displayId`), or `desktop`
(the selected managed display). Multiple workspaces require an explicit
`displayId`. An optional `uniqueId` validates display identity.
An ordinary placement is independent even if Desktop runs on that display.
Reusing a Desktop-owned task explicitly releases its membership and fullscreen
plane before ordinary placement. These launches never start Desktop implicitly.

`terminal.detach` retains ordinary PTYs; repeating it on an already detached
ordinary session succeeds. This includes a tmux client inside Shroot. For a
managed Termux tmux connection it releases the client PTY instead, reporting
`ptyRetained=false`; reconnect through `tmux.open`.
`terminal.attach` presents an existing window on the requested display or attaches
a window to the same PTY and emulator. `observed` requires a registered window
after successful presentation/launch. `terminal.close` ends the PTY and releases its
window binding; the window remains available for another session.
Detached sessions report `attached=false`, `taskId=-1` and `displayId=-1`.
They remain readable and writable; closing the MCP connection does not own their
lifetime. They survive window and display closure but not application process
death. At most 32 retained sessions may exist.

`get_state.services` describes automation, built-in UI, shell, Termux, virtual
display and Desktop prerequisites independently of client permissions. These
include startup limits (`privileged_disabled`, `termux_disabled`, `desktop_disabled`),
not only missing permissions or installation. `get_state.limits` contains `active`
and `configured` values (`maximumAccess`: `root`, `shell`, `app_only`; `termux` and
`desktop` booleans) plus `restartRequired`. Limits apply after full Exit and reopen;
the full command catalog remains discoverable. `shell.enabled` reports whether
the privilege transport is allowed; its manager `installed` is unknown (`null`)
when disabled. Termux retains actual installation/permission facts beside `enabled`
and the effective error. These are not device probes. The APK minimum is Android 11; managed Desktop and its
self-tests require Android 15+. On Android 11-14, `readiness.selfTestReady` is false
with `selfTestUnavailableReason`, even when the phone is awake and unlocked.
`readiness.windowedSelfTestReady` checks the MagicDesk engine independently.
This does not block independent automation, shell, Files or terminal operations.
`capture_screenshot` and `sample_pixels` also work without Desktop. An explicit
display id selects that display. Without a target they select the sole Desktop
or display 0 if none is active. Multiple workspaces require an explicit target.

`capture_screenshot` accepts mutually exclusive `displayId` and `taskId`.
`{"taskId":123}` captures only that task's surface, without activating it or
changing any display. It requests a fresh Android task snapshot, never a cached
Recent thumbnail or a rectangle from the screen. A task hidden by another app
may return `CAPTURE_UNAVAILABLE`; it will not return that other app's pixels.
Task capture is available through the shared privileged service on Android 14+,
with the same `content` grant and no Desktop requirement. Secure content stays
protected. Supplying both selectors returns `INVALID_ARGUMENT`.

`capture_screenshot` accepts an optional `region` in source-image pixels at the
captured rotation: `{"left":100,"top":200,"right":500,"bottom":600}`.
Left/top are inclusive, right/bottom exclusive. Omit `region` for the full
source. The rectangle must be nonempty and entirely inside the source image;
invalid regions return `INVALID_ARGUMENT`, never silent clipping.
By default the in-memory PNG has the region's exact pixel dimensions, with
`sourceType`, `sourceBounds`, `sourceWidth`, `sourceHeight` and Android
`rotation` (0, 1, 2, 3). Image pixel `(x,y)` corresponds to source-image pixel
`(x + sourceBounds.left, y + sourceBounds.top)`.
Set `maxWidth` and/or `maxHeight` to fit a smaller preview without stretching
or upscaling. For a scaled preview, multiply each coordinate by the ratio of
the source rectangle's corresponding extent to the returned extent before
adding the source offset. Display captures also include `displayId`,
`displayWidth` and `displayHeight`.
Task captures include `taskId`, `topActivity` and logical
`taskWidth`/`taskHeight`. Android may
downscale task snapshots; MagicDesk does not upscale them. To map source-image
coordinates to task-local coordinates, multiply x by `taskWidth/sourceWidth`
and y by `taskHeight/sourceHeight`. This metadata is not a current screen
placement assertion: a task can move after capture.

For display, task or offscreen pixels, use the same target, region and scale
on both calls:

1. Request `capture_screenshot` with `metadataOnly:true` to get `frameHash`
   without a PNG. The hash covers the output dimensions and ARGB pixels.
2. Pass that hash as `ifChangedSince`, optionally with `timeoutMillis`
   (0-10000). Unchanged pixels return `changed:false` without an image.
   A changed frame includes the PNG unless `metadataOnly` is still set.

Offscreen waits use frame notifications. Android display and task waits
sample only during the request and can miss transient changes. A timeout
does not prove that no intervening frame changed. No baseline is stored.

For a UI element or visible display region, read its bounds with `ui.inspect`
and pass the rectangle with `displayId`. This captures visible composition, not hidden
window contents; secure surfaces remain protected. UI inspection and capture
are separate observations: a window can move between them. An observed display
geometry change during capture returns retryable `CAPTURE_UNAVAILABLE` instead
of an image with stale coordinate metadata. Each image edge is limited to
8192 pixels and encoded PNG data to 32 MiB.

`tmux.list` performs one bounded query under the Termux UID. Its successful
result has `available=false` when tmux is not installed, so absence of the
optional package is not reported as a transport failure. `tmux.open` accepts
exactly one of an existing `sessionId` returned by `tmux.list` or a session
`name` to resolve or create before attaching a client. It opens an ordinary visible Termux
Console and returns its `terminalId`; the remaining `terminal.*` tools then
operate on that session. Ending it disconnects its tmux client while the tmux
server session continues. Closing a managed tmux window also disconnects that
client. Reopening the same tmux session reuses an existing MagicDesk connection;
the returned tmux id is resolved even for a newly created session.
These tools do not expose ordinary Termux application tabs.

## Semantic UI Automation

These commands work without Desktop on Android 11+. Android UI access and injected
input require a ready privileged service, not root or a new accessibility service.
Inspection and waits select exactly one Android `displayId` (including 0),
`taskId`, or connected Linux `sessionId`. Native Termux Linux automation does not
require Shizuku. Gestures and key chords address either an explicit Android
`displayId` or an [offscreen graphical output](#graphics-without-an-android-screen)
by `graphicsSessionId`. An AT-SPI `sessionId` is not an input destination.
Prefer the existing semantic MagicDesk controls for Start, taskbar and menus.

| Tool | Contract |
| --- | --- |
| `linux.list` | List connected Linux automation sessions and their captured executor/graphics identity. |
| `linux.inspect` | Read captured guest UID, directory, shell and display context; requires `shell`. |
| `ui.inspect` | Read accessibility nodes of an Android display/task or a Linux session, optionally narrowed and filtered by an exact selector. |
| `ui.read_text` | Read retained text/description in bounded pages from a node's snapshot. Linux retention limits apply. |
| `ui.perform` | Click, long-click, focus, set/select text, scroll or reveal a node using an advertised action. |
| `ui.wait` | Wait for exact selector presence/absence, including expected text and state flags. |
| `ui.release` | Release Android observation, or observation for the supplied Linux `sessionId`; cancel its pending UI waits. Does not stop applications. |
| `ui.prepare` | Explicitly activate Linux accessibility status; requires `linux_accessibility`. |
| `linux.launch` | Launch exact argv and optional environment in a connected Linux session; requires `shell`. |
| `input.gesture` | Touch gesture on the selected Android display, or primary-pointer gesture on a selected offscreen output. |
| `input.key_chord` | Press ordered Android key names, release them in reverse order, including on failure. |
| `device.keep_awake` | Acquire or renew bounded display work. Phone mode needs no shell; owned virtual-display mode requires shell, not Desktop. |
| `device.set_black_screen` | With `enabled=true`, bring Control Panel to the phone foreground and apply its black, minimum-brightness, touch-blocking keep-awake mode. Requires `control`, an awake unlocked phone and Android launch permission, not shell or Desktop. Success confirms window focus and applied policy. `enabled=false` only removes the mode, without foregrounding anything. A volume-button press and release exits and returns to the previously foreground app, unless entered from the panel or restored after an update. `get_state.runtime.blackScreenEnabled` reports current state. |
| `device.release_awake` | Release the exact lease token. |

`linux.list`, `ui.inspect`, `ui.wait` and `ui.read_text` require the `content` permission. They can read text
from other apps; password text and descriptions are redacted. The other commands
require `input_tests`, except `ui.prepare`, `linux.inspect`, `linux.launch` and
`device.set_black_screen` as listed above. These grants are independent for local, network and remote
clients. UI strings and entered text are not logged or added to diagnostics.
Content revoked during a wait is not returned to the client.

### Android Scope

Example sequence after locating the intended editor (three separate tool calls,
shown as an array):

```json
[
  {"tool":"ui.inspect","arguments":{"displayId":0,"maxNodes":200}},
  {"tool":"ui.perform","arguments":{"elementId":"<returned handle>","action":"set_text","text":"First line\nSecond line"}},
  {"tool":"ui.wait","arguments":{"displayId":0,"selector":{"resourceId":"example.app:id/editor","text":"First line\nSecond line"},"timeoutMillis":5000}}
]
```

Selectors are exact conjunctions, not regexes or first-match heuristics. To wait
for focus/check/selection changes, include that boolean in the selector.
`ui.wait` returns `matched` and `timedOut`; a successful observation request does
not imply its condition matched. Each capture clears Android's accessibility
cache through `UiAutomation.clearCache` on API 34+ or the accessibility
connection's cache on older Android. `stable` means this
succeeded and no accessibility event was observed during capture; it is not a
guarantee that application rendering finished. `generationStart`/`generationEnd`
expose concurrent changes. An unstable observation cannot satisfy either wait
condition. `complete=false` means unstable or incomplete traversal, or redacted
values that could match the selector; it never proves absence. Canvas-only apps,
protected surfaces and missing accessibility events remain platform limitations.
Use screenshots or explicit gestures when semantic elements are unavailable.

Task scope uses Android's accessibility window-to-task identity, not package,
focus, title or rectangle matching. It includes dialogs and menus when Android
assigns them to that task, and excludes other instances of the same application.
System keyboards and separate system dialogs remain accessible through display
scope. Inspection never activates, raises or moves a task. Each fresh task
observation resolves its current display from the same window inventory; no new
task observer or polling is involved. For example:

```json
{"tool":"ui.inspect","arguments":{"taskId":123,"selector":{"text":"Cancel"}}}
```

Responses identify the requested `taskId` (null for display scope), observed
`displayId` (null when task location is unavailable/ambiguous), `targetAvailable`
and `unavailableReason`. Each returned window and node carries its display/task
identity; non-task or unknown task ownership is null. Missing windows, unknown
ownership, or a task observed across conflicting displays cannot prove absence.
No match falls back to another application. Task-addressed inspection relies on
the hidden AOSP `AccessibilityWindowInfo.getTaskId` accessor already present in
Android 14; if mapping is unavailable, ordinary display inspection remains usable.
A Linux host task exposes only its Android accessibility tree, not toolkit widgets.
Use the Linux session scope below for those widgets.

Both inspect and wait accept `windowId` or `rootElementId` (mutually exclusive)
within the selected display or task. A subtree handle is refreshed and its window
ownership and node identity checked, never treated as a coordinate. `selector` in inspect returns matching
nodes only; wait uses the same traversal. A filter can therefore find a node
beyond the first 256 unrelated nodes. Search is bounded to 4096 visited/queued
nodes, depth 40 and a three-second traversal budget; `maxNodes` limits returned
nodes/matches to 1-256, not the number of candidates searched. `visitedNodes`
and `hierarchyComplete` describe traversal. Filtered results have `parentId`
only when their immediate parent was also retained.

Node text/description previews are limited to 512 UTF-16 units per field and
64 KiB in total. `textLength`, `textTruncated`, `descriptionLength` and
`descriptionTruncated` identify shortened fields; top-level `textTruncated`
reports any shortened preview. Preview truncation does not invalidate traversal
or exact matching: selectors compare full values, up to 32768 UTF-16 units.
`ui.read_text` takes `elementId`, `field` (`text` or `description`), `offset`
and `limit` (1-32768). Follow `nextOffset` until null. Page boundaries do not
split surrogate pairs; a limit of one may return a two-unit character. Password
values and lengths remain null. Pages belong to the same retained revision,
even if an action changes the live field. Inspect/wait again for current text.

Handles expire after 60 seconds and only four snapshots are retained. Before
actions or subtree inspection, a fresh window inventory must confirm the captured
window/display/task ownership. Moving or reassigning a window invalidates old
handles even when the Android window id stays the same. Inspect again by `taskId`
to obtain current handles. A changed/stale element fails explicitly, never
falling back to its old coordinates. Immutable `ui.read_text` pages remain readings
of the retained snapshot, not live actions. `accepted=true`
means Android accepted the action, not that navigation or rendering finished.
Inspect/wait again to verify. Unicode and line breaks go directly through
Android's text action, not the clipboard or shell `input text` encoding.

The automation connection preserves existing accessibility services and is
released after 60 seconds without requests. An existing external automation
connection is not evicted. Explicit release, MCP shutdown or APK process death
also releases it. There is no persistent UI poller or Desktop dependency.

Gestures use screen pixels and at most 32 points. Movement/press duration is
0-5000 ms; drag can hold initially for 0-2000 ms. `input.key_chord` accepts 1-8
distinct key names, such as `["CTRL_LEFT", "A"]`. Neither changes the physical
mouse position. `click_pointer` also accepts `x` and `y` together for an atomic
primary/secondary mouse click without a preceding hover command.

For a drag that needs inspection between movements, call
`input.pointer_down` with e.g. `{"displayId":0,"x":90,"y":160}`, then
`input.pointer_move` with the returned `leaseId` and new `x`, `y`. Inspect
the UI or compare a cropped screenshot, then call `input.pointer_up` with
that same ID. The initial target can instead be an offscreen
`graphicsSessionId` and `windowId`. The button defaults to `primary`;
`secondary` is also supported. A hold excludes other automated pointer
gestures. Replacing an offscreen output releases the button and retires
its lease, even if the new output has the same window ID.

Use `cancel:true` on release to cancel on Android. Offscreen protocols
release the button; they cannot guarantee cancellation of a drop.
The same listener must finish the hold. Stateless HTTP has no client
disconnect signal between requests: an abandoned hold expires 30 seconds
after the last successful press or move. Inspection does not renew it.
Listener shutdown, revoking input access or ending the owning delegated
command channel also releases the hold.

An awake lease lasts 1000-1800000 ms (default five minutes). With omitted or zero
`displayId`, acquire only after the user wakes and unlocks the phone. A nonzero
`displayId` instead holds one owned virtual display awake and requests scoped
background-work protection for MagicDesk and the applications on that display.
Acquire before locking the phone on firmware that freezes the MCP host. Renew
with the returned `leaseId`; the destination cannot change during a lease.
Release when finished. `get_state.automationAwake` reports the destination,
remaining lifetime, protected UIDs and any background-protection failure.
The service also releases on deadline, owner death or display removal, without
depending on another MCP request or on the app's UI thread. An idle parked
display does not retain this work. The phone's timeout and keyguard are untouched.

For example, create a virtual display with `alwaysUnlocked=true`, acquire
`device.keep_awake(displayId=ID, durationMillis=300000)`, launch an independent
application there, and use the usual UI/input/capture commands. Release the
exact lease afterwards. This does not grant first-unlock credential storage or
authentication-bound keys. Apps on this opted-in display can remain exposed to
authorized automation and Viewers while the phone is locked. On the tested RM11,
display capture works under secure lock but fresh task capture is rejected by
Android; a failed task capture never silently falls back to display capture.

The debug-only `DebugUiAutomationActivity` supplies a harmless editor, long-text
action, password, mutable button identity and 320-row list for verification through
these same APIs. It does not register elements in MagicDesk's UI registry and
is not included in release APKs.

### Linux Scope

Start a Linux application or desktop through its normal MagicDesk graphical
launcher, then call `linux.list`. Each connected agent has its own `sessionId`,
`graphicsSessionId`, executor UID and environment identity. Restarting the guest
creates a new identity. No process-environment scanning, global distribution
selection or privilege switch is performed. Missing `dbus-run-session`,
`org.a11y.Bus` or toolkit bridges are guest dependencies, not a reason to use
another bus. Native Termux, Shroot and PRoot share the same protocol where their
installed software supports it; PRoot limitations are not emulated away.

For native launches, the graphical session owns its private D-Bus and agent.
They survive a short launcher that detaches its GUI process; subsequent commands
reuse the live bus. Stopping the graphical session or losing its authenticated
owner connection releases these services. Guest desktops retain their own bus
lifetime. Closing an Android viewer alone does not stop a retained session.

```json
[
  {"tool":"linux.list","arguments":{}},
  {"tool":"ui.inspect","arguments":{"sessionId":"<linux session>","selector":{"name":"Apply","enabled":true}}},
  {"tool":"ui.perform","arguments":{"elementId":"<returned handle>","action":"click"}},
  {"tool":"ui.wait","arguments":{"sessionId":"<linux session>","selector":{"text":"Saved"},"timeoutMillis":5000}}
]
```

Linux selectors additionally accept exact `name`, `role`, `accessibleId` and
`applicationId` (a unique AT-SPI bus owner). An optional `applicationId` or
`rootElementId` narrows traversal. Android task/window/display IDs do not select
Linux widgets. Bounds are explicitly `linux_screen_pixels`, not Android gesture
coordinates. Roles and `atspi:NAME` actions come from the toolkit; use returned
actions rather than assuming every toolkit names equivalent controls alike.
Common actions are `click`, `focus`, `set_text` and `select_text` when advertised.
Accessible properties are read individually with `Properties.Get`; observation
does not require a toolkit's `GetAll` implementation, which is unsafe in some
bridges. `accessibleId` reads the optional `AccessibleId` property. If the
toolkit does not expose that property, MagicDesk tries the Qt-style
`GetAccessibleId` method. Unsupported IDs remain empty; connection errors are
still reported.

Traversal is bounded to 4096 candidates, depth 40 and 256 returned nodes.
`ui.inspect` has no total traversal deadline while applications keep answering.
Each application method must reply within one second; bus subscription and
registry setup calls have a three-second reply timeout. Unrelated events do not
extend these bounds. Retained text is limited to 32768 codepoints per node and
256 Ki UTF-16 units per snapshot; `textComplete` exposes truncation. Password-role
values and lengths are redacted. Classification depends on the application's AT-SPI data;
toolkits that omit a password role cannot be reliably classified by appearance.
Four snapshots retain handles for at most 60 seconds after publication.
Structural events, owner loss and identity changes reject stale actions. Absence requires a stable,
complete accessible tree; even a complete tree covers only applications that
registered accessibility, not every visible window. `ui.release(sessionId)`
releases observations/handles, not the graphical session or application.

`ui.wait` retains its explicit total timeout, shared with subscription setup and
tree traversal; progress does not extend the requested wait. A stable matching
element can satisfy a presence wait without scanning unrelated
branches; absence still requires a complete tree. `durationMillis` and
`truncationReason` distinguish a traversal limit from a remote D-Bus failure.
Errors identify the application owner, object and method. After a remote call
times out, the current snapshot skips that application's remaining nodes so
other applications can still be inspected; the next observation retries it.

`ui.prepare(sessionId)` explicitly requests accessibility status activation and
requires `linux_accessibility`, disabled by default. It neither restarts apps
nor rewrites their arguments. Applications that choose accessibility only at
startup may need an explicit new launch, for example:

```json
{"tool":"linux.launch","arguments":{"sessionId":"<linux session>","argv":["chromium","--force-renderer-accessibility"]}}
```

`linux.launch` accepts exact argv and optional explicit environment, under the
independent `shell` grant. It runs in the guest session, not inside an existing
application's sandbox. For containers supply their normal launcher, such as
`["flatpak","run","org.chromium.Chromium","--force-renderer-accessibility"]`.
[Linux Capsules](capsules.md#optional-magicdesk-connection) can opt
in from **Connect to MagicDesk**. Select the session with the capsule's Android
package name in `linux.list`. No network or display grant is required.

Normal sandbox accessibility proxies must allow the AT-SPI connection. No
`--no-sandbox`, host-bus escape, patched browser or automatic flag insertion is
used. Accepted launch means exec succeeded, not that its UI is ready. Use
`console.open(linuxSessionId=...)` for commands whose output/exit status matters.

For a persistent shell in that same session, make these separate calls:

```json
[
  {"tool":"console.open","arguments":{"linuxSessionId":"<linux session>"}},
  {"tool":"console.execute","arguments":{"sessionId":"<returned console id>","command":"id; pwd"}},
  {"tool":"console.close","arguments":{"sessionId":"<returned console id>"}}
]
```

Linux automation IDs, graphics session IDs and console IDs are distinct. Use the
ID returned by each operation; a guest disconnect invalidates its automation
connection and cancels dependent consoles without switching to Android shell.

Device coverage: native Termux Qt and GTK4 over both X11 and Wayland, Debian GTK3 under UID-2000 Shroot,
and Firefox in Debian Flatpak have been exercised on Android 16, including
semantic actions and event-driven observation. Ubuntu 24.04 under Termux PRoot
also passes the GTK3 semantic UI and console fixtures: X11 as guest root and
Wayland as guest UID 1000. This covers Unicode editing, button actions, password
redaction and guest context retention; AT-SPI text-change events also work with
offscreen output and no Android viewer. It does not establish system-bus or
sandbox compatibility for arbitrary PRoot applications. The common console tests cover
captured UID/display, persistent state, cancellation and peer loss without host
fallback. Termux's GTK3 package
disables its ATK bridge; installing that package alone does not expose GTK3 UI.
API 34 device coverage remains separate from these results. Prepared
root chroots retain the executor UID for abstract-socket admission; a login
that changes the real UID needs an explicitly mapped delegated endpoint.

`python native/linux-settings/test_bus.py` checks the native wire protocol on a
private D-Bus session. `python native/linux-settings/test_device.py --protocol
x11` (or `wayland`) runs the real Qt/GTK4 fixtures through the configured MCP
connection and closes its own graphical sessions. It requires the corresponding
Termux Python toolkit packages and an awake, unlocked device. Use `--session ID
--toolkit gtk` to run the shared checks inside an explicitly selected guest.

### Typed D-Bus

All `dbus.*` commands require `shell`, including observation: arbitrary services
may expose private data or execute actions. Select an exact Linux session and
`bus` (`session`, `system` or `accessibility`). `dbus.list` lists names;
`dbus.introspect` returns a destination/path's interface XML; `dbus.call` supplies
destination, path, interface, member and typed `arguments`.

```json
{"tool":"dbus.call","arguments":{"sessionId":"<linux session>","bus":"session","destination":"org.freedesktop.DBus","path":"/org/freedesktop/DBus","interface":"org.freedesktop.DBus","member":"GetNameOwner","arguments":[{"type":"s","value":"org.a11y.Bus"}]}}
```

Values use D-Bus signatures. Scalars return strings to preserve full-width
integers; arrays/structs/dict entries contain typed children, and a variant
contains one typed value. Unix FDs are opaque session-local `fd:N` handles,
usable in typed calls and released with `dbus.release(fd=...)`, not host paths.
Frames are limited to 1 MiB, 16384 values, depth 32 and 64 retained FDs.

`dbus.subscribe(rule=...)` retains a match rule and returns a subscription ID
and a cursor from before the rule was submitted. Pass that cursor to
`dbus.events(after=..., wait=true)` to include signals delivered before the
subscription reply. The stream belongs to the connection: events are tagged by
bus and may also match other subscriptions. Retention is
256 events/1 MiB and `overflow` requires resynchronization. Release each rule
with `dbus.release(subscriptionId=...)`; at most 32 explicit rules are retained.
Disconnect closes all descriptors, subscriptions and dependent console streams.
This low-level shell authority can perform equivalent accessibility activation;
the UI preparation checkbox is not a restriction on arbitrary shell/D-Bus use.

## File Transfers and Updates

Transfers use the privileged file service by default. To use an open Android
host console's identity, pass its `consoleSessionId` on **every** upload or
download request, including retries, status, commit and cleanup. This requires
`shell` in addition to the corresponding file grant. An `app` console uses
the application UID directly, without the privileged service. A `shell`
console requires its captured service UID. After a restart, open a new console
with the same backend and UID to resume. Termux and connected Linux consoles
are rejected: their paths are not Android host paths. Console-scoped uploads
cannot be consumed by `app.update`.

`files.upload_begin` takes a client-generated `transferId`, absolute destination
`path`, exact byte `size`, expected `sha256`, and explicit `overwrite` (default
false). `files.upload_chunk` writes base64 chunks of at most 128 KiB at the
acknowledged offset. Identical retries are accepted, gaps or different bytes
are rejected. `files.upload_status` resumes after reconnect or process restart.
`files.upload_commit` checks length and digest before publishing; retrying a
completed commit never rewrites the destination. `files.upload_abort` removes
only an incomplete upload, not a published file. The destination must be
writable by the selected executor.

For a standalone native check, upload only the trusted ARM64 executable to
the host console's private workspace. After commit, use that same console
to run `chmod 700 ./probe` and `shroot exec --host=direct ./probe` from its
directory. This needs no APK update and adds no Shroot syscall interception.
For child launches see [native programs](shroot.md#native-programs).

`files.download_begin` snapshots an ordinary file readable by that executor and its
SHA-256. `files.download_chunk` reads bounded ranges, detecting changed file
identity, size or modification time. The client must verify the final digest
and call `files.download_finish`; it can also finish an abandoned download.
The journal has 16 slots. When admitting a new transfer, it can prune finished
receipts and reclaim transfers left idle for a day. Successful chunks and resume
requests renew active transfers. Reclaiming an upload removes only its verified
temporary file; reclaiming a download never deletes its source. Use explicit
abort or finish for immediate cleanup. There is no periodic cleanup worker.
Transfers currently address filesystem paths, not arbitrary content-provider URIs.

`app.update(path, sha256, updateId)` replaces only MagicDesk with a same-signer
APK of an equal or greater version code. Close all System and MagicDesk
desktops, finish self-test cleanup
and let any input switch complete first. If input targets a MagicDesk-owned
display, release it with `control_display(displayId=-1)` before updating:
replacement can destroy the viewport before its input associations are removed.
The update neither uninstalls the package nor clears application data.
With `path`, the source APK remains unchanged. Alternatively, pass `uploadId`
instead of `path` after sending all bytes but before `files.upload_commit`.
This requires both `update` and `files_write`. MagicDesk opens the verified
upload, unlinks its temporary file, and stages the APK from that descriptor.
The upload receipt becomes `consumed`; its proposed destination is never touched.
An installer rejection does not republish the temporary file. Android's
`PackageInstaller` owns the committed installation and reports its result to the
independent privileged worker, which writes a durable receipt before starting the
new automation runtime. `app.update_status(updateId)` returns that exact operation's
state. The history holds 16 operations. When full, it reclaims the oldest
finished receipt before admitting another installation, not an uncertain
outcome or a pending power handoff. A missing receipt or a lost response
during replacement does not establish failure and must not cause a new
update request.
An interruption before submission is reported as `failed`. After submission,
an uncertain installer outcome is not retried. A partial power acknowledgement
does not erase an already confirmed installation.
The receipt's `powerRestore` is `not_requested`, `pending`, `restored`, or
`failed`, with `powerRestoreError` on failure. Installation success and power
restoration are separate outcomes; wait for restoration to leave `pending`
before continuing an unattended workflow. `runtimeStartError` means the APK
was installed but its automation runtime could not be restarted, independently
of whether power restoration was requested.

The installer result describes that installation, not necessarily the APK
serving this request. For an installed receipt, `app.update_status` also
reports `runningApp`: the current `get_state.app` identity plus `apkSha256`.
Compare the requested ID and SHA-256 with the receipt and the running APK.
Check that `runningApp.instanceId` differs from the submitting process
(`previousInstanceId`) and that a fresh `get_state` reports the same running
instance, build and version. Two builds can share a version code. Check any
required services, grants and phone lease on that same instance.

The host client uploads/downloads binary data directly, without filling the AI
conversation with base64. Its `update` command closes desktop through production
cleanup, uploads the APK, submits once, reconnects, and checks installer status
and the running APK. Interrupted operations print their id for resume:

```sh
python scripts/mcp-client.py --token-file /private/mcp-token upload build.apk /data/local/tmp/build.apk
python scripts/mcp-client.py --token-file /private/mcp-token download /sdcard/Download/report.txt report.txt
python scripts/mcp-client.py --token-file /private/mcp-token --keep-awake update build.apk --require-shell
python scripts/mcp-client.py --token-file /private/mcp-token check-update build.apk --update-id ID --require-permission shell
```

For [remote access](remote-mcp.md), replace `--token-file FILE` with
`--remote PROFILE`. For a network listener, add `--endpoint http://PRIVATE_IP:PORT/mcp` and
`--allow-plaintext-network` only on the approved LAN/VPN. Add
`--console-session-id ID` to `upload` or `download` for console-scoped files.
`--transfer-id` resumes uploads/downloads. After submitting an update use
`check-update` with the same APK, device and ID. This only observes, even if
the receipt is missing. In contrast, `update` can start a new installation for
an unknown ID. `--require-shell` waits for service readiness, whereas
`--require-permission NAME` checks an MCP grant and can be repeated. Neither
changes privileges. `processChanged` is null if neither the receipt nor the
controller observed the submitting process. Expiring the
client deadline leaves the operation's outcome pending, not cancelled.
The client uses an unpublished upload. Android owns its separate
installer staging session. An installer requesting user intervention is reported
as `user_action_required`, never silently bypassed or auto-approved.

### Controller sessions

The same MCP tools work from any controller. Python runs only on the controller
when using the optional scripts. With `scripts` on `PYTHONPATH`, select one
connection at the boundary and pass the client to the workload:

```python
from mcp_client import Client

with Client(profile="tablet.json") as device, device.awake():
    state = device.call("get_state")
```

For a direct connection use `Client(endpoint, token)`, or `Client.configured()`
for a named HTTP server in the controller's MCP configuration (Python 3.11+).
The CLI flag `--keep-awake` and `device.awake()` request a bounded lease on an
already awake, unlocked phone. They require `input_tests`. The client renews
the exact lease on an independent stream during long calls and releases it
on exit. A borrowed `device.awake(lease_id=...)` stops renewing on exit but
does not release the owner's lease. A stopped controller cannot renew it;
Android enforces the deadline. No unlock or screen-timeout change is involved.

For `guest.start`, `graphics.execute` and background `console.execute`, choose
a unique `operationId` (16-64 ASCII letters, digits, underscores or hyphens)
before sending. On disconnect read `guest.status` for guests or `get_operation`
for commands. Check the same ID and, for commands, the operation and session.
An expired or missing receipt is not evidence that the operation never ran.
Never resubmit on that basis. The Python client's `call` supplies IDs for
guest starts and graphical commands; console execution stays synchronous
unless given an ID. Recovery returns the observed receipt, not a replay.
`wait_guest(device, receipt, timeout=90)` waits for exit using output revisions
under one deadline. It rejects a different process, operation or older revision.
Pass `until=` to wait for an output condition instead. A timeout does not
cancel the guest.

Host client protocol fixtures run with:

```sh
python -m unittest discover -s scripts/tests -p 'test_mcp*.py'
```

## Android Integration

Task rows include the actual Android `userId` (`-1` when unavailable).
`list_apps` remains scoped to the current profile and includes `userId`,
`profileSerialNumber`, and the durable `appIdentity` key on each row. These
are explicit identities, not a claim that cross-profile launches are supported.
Application-specific tools (`launch_app`, `list_app_actions`,
`invoke_app_action` and presentation get/set/reset) require
`appIdentity`, not a bare package. For `force_stop_app`, select exactly one of
`appIdentity` and `taskId`. The `app-details` action and Android
App Function `launchApp` use the same parameter. A component, when supplied,
must belong to that application. Unknown profiles fail before dispatch.
Package filters and generic Intent routing retain their separate semantics.
An Android Desktop Entry that explicitly references a different profile fails
before execution instead of falling back to the current profile.

`list_desktop_entries` discovers launchable `.desktop` applications with
`source=desktop|termux|guest`, an optional `query` and a bounded `limit`. `desktop`
reads the Desktop folder; `termux` refreshes the installed application catalog
through the selected Termux endpoint's `RUN_COMMAND`. `guest` refreshes installed
applications from both the User library and the available Shell library,
without executing Linux. All require the MCP
`shell` grant, not a running Desktop. Unavailable Termux access is an error,
not an empty catalog or a fallback to another identity.

Pass a returned `source` and `desktopPath` to `launch_desktop_entry`, with
optional `files`, `placement`, `displayId`, `mode`, `instance` and `bounds`.
Termux paths must match its current catalog; private files are never read through
Android shell. Guest paths are synthetic catalog keys, not Android files; they must
match the current catalog and capture the executor and immutable environment identity.
Discovered guest recipes use their own Linux Exec arguments, without mapping
optional Android `files` into the guest. Start caches guest entries and icons
until explicit refresh. Start and automation share the recipe coordinator and destination
policy. Ordinary placement does not acquire HOME or start Desktop. An accepted
recipe is not proof of application readiness: observe `list_tasks` and, for X11 and Wayland,
the session/window catalog in `get_state`. A callback timeout is an uncertain
launch outcome and must not trigger an automatic duplicate launch.

`list_android_actions` and `invoke_android_action` expose the same bounded
semantic action catalog used by desktop UI and Android App Functions. It
currently includes document open/create, application details, notification
access, wireless settings, and sound settings. Action metadata declares
required, optional, presentation, and Activity-result parameters rather than
requiring a caller to reconstruct an Intent.

`query_intent_handlers`, `launch_intent`, `open_uri`, `open_file`, and `share`
enter that same typed Android integration gateway. `launch_intent` accepts either
structured action, data, MIME type, target, categories, extras, and symbolic
flags, or a raw `intentUri` as the base with structured fields applied on top.
The raw form is a mode of the same gateway, not a separate launch path.

Activity commands also share built-in tools' `placement` contract: `auto`
selects the supplied `displayId`, otherwise the sole Desktop or phone when no
Desktop exists. Multiple workspaces require an explicit destination; `phone`
selects ordinary display 0; `display` requires a display id; `desktop` requires
an active session. Ordinary placement can coexist with Desktop on the same
display without joining it. This applies to application launches, Intents, URI/file/share
and clipboard actions, published shortcuts and notification Activity actions.
Ordinary launches default to fullscreen. Explicit `mode=windowed` uses freeform
Activity options with default or relative bounds, provided Shell is ready and
the platform permits independent freeform. Stock Nubia windowing requires
managed Desktop instead. No ordinary launch acquires HOME, provisions Desktop,
or initializes its organizer/input/session coordinators. Exact managed-task
reuse (`preferredTaskId`) still requires Desktop. Reusable explicit Activities are matched by application identity,
preferring the destination display; an existing managed task is released by its
owner before ordinary placement. Android's manifest and Intent semantics remain
authoritative for creation and reuse.

`move_task` reuses the exact task and accepts `placement=auto|desktop|display`
and `mode=auto|windowed|fullscreen`, including ownership changes on the same
display. It never routes input. `list_tasks` reports `ownership` as `desktop`,
`independent`, `system` or `unknown`; window mode alone does not identify ownership.
`close_desktop` releases only managed applications to independent fullscreen on
their existing display. Only display-loss recovery moves them to the phone.

An ordinary launch returns `accepted=true`, `taskObserved=false` and an
observation hint, without inventing a task id or a reuse result. It means
Android accepted dispatch, not that the requested page appeared. Use `ui.wait`
on the selected display to confirm the actual interface. No additional task
observer, polling loop, or guessed delay is started for ordinary launches.

Activity presentation has four independent inputs: `mode`, relative `bounds`,
`instance`, and optional `preferredTaskId`. Bounds use a `0..10000` scale
within the available work area (the display bounds without Desktop) and require
`mode=windowed`. `instance` is exactly
`reuse` or `new`; document-task flags are not accepted as a substitute.
Known manifest restrictions (`singleTask`, `singleInstance`, or
`documentLaunchMode=never`) reject `new` before dispatch when a matching task
already exists in the same user profile on any display; use `reuse` instead.
The first instance is allowed.
A preferred task id addresses one existing managed task and therefore requires
`instance=reuse` plus its explicit current mode. A missing or mismatched task
fails instead of creating another window. `bounds` cannot accompany an exact
task id because delivery does not move or resize that task.

Activity intents targeting Desktop use its production launch coordinator. Every managed
application task is requested as `ACTIVITY_TYPE_STANDARD`; its result includes
the exact observed task id, display, activity type, mode, bounds, and reuse
state. Observation reuses the existing task event journal and one-shot typed
task snapshots, so Android integration adds no periodic task query. Public
direct intents retain their full Parcelable form through the privileged-service boundary,
which preserves `ClipData` and typed extras. Intents carrying read/write URI
grants, choosers, required system resolvers, and allowed targets requiring the MagicDesk app identity use
an immutable one-shot `PendingIntent` created by the app. Shell sends that
creator-authorized token with the requested display, STANDARD activity type,
mode, and bounds. Android therefore evaluates target access and URI grants as
the app while privileged task placement remains shell-owned.
[`AndroidPendingIntentOptions`](runtime-api-levels.md#release-specific-behavior)
selects the background-start policy for the running Android version.

Only Activity-result requests need a relay lifecycle. They keep their nested
target in a bounded app-process store and send an opaque relay id through shell.
Claiming an id is atomic and idempotent because Android may create the
short-lived relay Activity twice during task handoff. The first instance owns
the payload and a duplicate exits without executing it again.

System selection surfaces use package-scoped task identity because Android may
replace their published launcher component during handoff. A result relay uses
its own exact transport identity and always receives a distinct transient task;
it never reuses or moves an existing task belonging to the result target.
Direct same-package intents continue to use exact-component task actions.
`expectResult=true` returns a `requestId`;
if a result request was allocated before a launch observation failure, its
`requestId` is returned in the failure observation as well. A retryable launch
failure does not by itself prove that the external Activity cannot still reply.
`get_intent_result` reads or waits up to 60 seconds for its bounded,
process-local, event-driven state. `consume=true` removes a terminal result and
releases any persistable URI grants retained for it, including when response
serialization fails. Each read returns an independent data snapshot; editing
it cannot affect later reads or URI-grant ownership. The result projection
preserves the primary URI and inspects at most 32 `ClipData` items;
`clipUrisTruncated` reports additional uninspected items. URI addresses and
identity fields are limited to 8192 UTF-16 code units and rejected rather than
shortened. An oversized returned URI makes the request `failed` before any
persistable grants are acquired. Scalar extras inspect at most 32 keys,
including unreadable and unsupported values. `extrasTruncated` reports omitted
fields, an unreadable Bundle, or text shortened to the 8192-unit limit. Text
truncation never splits a valid surrogate pair; keys and URI-valued extras are
omitted rather than shortened. Non-finite numbers are omitted without losing
other fields. These are projection bounds, not limits on Android's Bundle
unmarshalling. The event journal records result metadata counts, not the URI
addresses or extras themselves.
Implicit targets are resolved by the shell-side package manager so MCP
discovery and execution use the same package-visibility scope. Resolution is
typed as one concrete handler, a required system resolver, or no handler. A
separate authorization result checks component enabled/exported state and any
required permission against the MagicDesk application identity before shell
receives placement work. Shell authority never converts a denied application
launch into an allowed one. A public concrete target with no required
permission or URI grants uses the direct shell path; a permitted target that requires the app
identity uses the app-created token. MagicDesk can likewise authorize its own
non-exported Activity, while an external non-exported component remains denied.
A required resolver and chooser remain implicit inside the same app-created
token rather than exposing an internal resolver component to shell.
Content-grant launches retain the app as their grantor through the same token,
including when a concrete editor was selected by Open With or a saved default.
Android binds those grants to the receiving Activity's task lifetime; the
gateway does not issue separate package-wide URI permissions before launching.

Concrete launches confirm the identity and topology of the exact task reported
by the production launch path. Choosers and required resolvers confirm that
same task's STANDARD/display/mode topology without guessing which final target
the user will select. A topology failure removes a task only when its id was
reported by the framework's task-created callback and was absent from the
global pre-launch task snapshot; reused or moved tasks are never removed by
launch rollback. An indeterminate outer timeout is reported as retryable and
does not trigger an unsafe task deletion.

`open_file` accepts either one shell-visible absolute path or an existing
content URI. Shell paths use MagicDesk's existing bounded file-grant provider.
`share` supports text and one or more shell paths or content URIs. Grants are
read-only unless `open_file` explicitly requests writable access and the
source is writable. No file bytes are copied into an MCP cache.
The complete request is validated before its prepared shell-file URIs enter
the provider registry. A failed preparation therefore cannot publish only part
of a selection; after dispatch, observation timeouts do not revoke a possibly
active recipient's access. `share` validates the complete file array against
the common 64-item content limit and preserves the shared text's indentation,
spaces, and trailing newlines. MIME selection uses the same content model as
the clipboard and drag-and-drop.

`get_activity_history` returns the newest actual Activity launches from the
same bounded evidence included in compatibility diagnostics. It adds no probe,
listener, or periodic task query and omits full content URIs and Intent extras.
The built-in developer Activity Explorer uses the same handler query,
authorization decision, presentation model, production launch coordinator,
and history; it is not an automation-only execution path.

`list_app_actions` reads Android's published shortcut service under the
authorized shell identity. Static manifest metadata may enrich an action's
icon, but it is never an executable fallback. Each result identifies its
published source. `invoke_app_action` resolves the current system
`PendingIntent` for `package + shortcut id`. Ordinary placement sends the
token through the shared shell Activity transport; Desktop placement uses the
same window pipeline as Start and application context menus. Managed shortcut task observation and reuse are
package-scoped because the optional published metadata Activity may redirect
to another Activity in that app.
MagicDesk never reconstructs the shortcut's private Intent. Notification tools use
only opaque keys and `PendingIntent` objects already held by the connected
notification listener; they do not synthesize an equivalent Intent.

`search_app_functions` uses the framework search service available from API
37. `execute_app_function` is available from API 36 and accepts a typed
`GenericDocument` JSON representation. Both calls are callback-driven with a
bounded timeout and execute under the authorized shell service identity. They
do not add a background observer or polling loop. Parameter documents also
have bounded encoded size, nesting depth, property count, string length, and
array length before they cross the shell Binder boundary.

Visible Activity, chooser, shortcut, notification, and App Function tools are
part of the authenticated catalog. `send_broadcast` and `start_service` can mutate
application state invisibly, so executing them requires the shell permission.
They remain visible in the catalog while disabled.

## Events and Waits

`magicdesk://events` and `magicdesk.get_events` expose a bounded, process-local
journal. Events come from the existing production observers and include:

- task add/remove, display move, focus, top activity, visibility, window mode,
  and bounds;
- display add/remove/change;
- taskbar, popup, wallpaper, touchpad, and control-panel state;
- pointer bridge loss and restoration;
- observed desktop application crash or ANR;
- terminal lifecycle and auto-reply timing;
- recording and self-test lifecycle;
- MagicDesk process and MCP server lifecycle plus action outcomes.

For terminal auto-replies, compare `reply-scheduled` (including the planned
delay in milliseconds) with `reply-submitted` (first input handed to the
terminal transport, not an acknowledgement by the program). `reply-rechecking`
means the timer expired during screen matching. The final event identifies
completion, a changed prompt, interruption, or shutdown. These events contain
no screen text, regular expressions or reply contents.

The `wallpaper_rendered` event includes the selected source (`bundled`, `custom`,
or `fallback`), `mediaKind` (`image`, `animated_image`, `video`, `shader`), poster/view
dimensions, bitmap/display density, and the effective `fit` (`cover` or `contain`).
These values are captured once after
the selected poster commits; readiness does not require active animation.
Theme resources, including shaders, use `source=custom`; the source field does
not distinguish a theme resource from the shared Desktop media file.
For the phone's Android wallpaper, `source=android` and `mediaKind=system`
mean the transparent desktop frame committed. Android owns the wallpaper layer;
there are no bitmap or fit fields, and this is not a readback of that layer.
`wallpaper_playback` reports `playing`, `paused` or `fallback` with the display
and media kind. Playback is per output and obeys scoped `motion.wallpaper`,
visibility, display power and reduced-motion policy.

The journal keeps at most 256 entries and contains no keyboard text or user
file contents. Compatibility reports include a 24 KiB bounded tail of at most
64 events so reports from remote devices retain task, focus, display, and input
ordering. It is observability, not persistent telemetry.

`magicdesk.wait_for_state` observes the condition and waits on the shared event
journal. Scoped task waits reuse the active session's task publication;
unknown observation never proves task absence. Unscoped absence requires a
global query, and requests outside that publication's display scope retain
fresh queries. Android `View` and input-window state can change without a
journal event, so these conditions and fresh-query scopes retain a bounded
200 ms recheck only while the explicit wait is running. Conditions include desktop
active/inactive, task present/absent/mode/focus/bounds, pointer readiness,
application ready/crashed/not-responding state, blocking system-dialog
visibility, MagicDesk UI visibility, taskbar, wallpaper, and self-test
completion.

Taskbar visibility means at least one native panel is showing its content.
A temporary edge reveal counts; a transparent input strip does not. In a
workspace snapshot, `ui.panels[].visible` distinguishes individual panels.
`ui_visible` and `taskbar_visible` report `uiAvailable=false` and
`visible=null` if the Desktop host cannot be observed. That does not satisfy
a wait for a hidden element. The touchpad and Control Panel are phone UI;
omit `displayId` or select the phone when waiting for them.

`ui_element_state` waits for exact visibility and optional enabled, focused,
or selected state by semantic id. `popup_state` waits for popup visibility and
can require an exact popup title. These conditions cover appearance and
disappearance without synthetic pointer coordinates.

`magicdesk.begin_trace` records an event-sequence baseline. A matching
`magicdesk.end_trace` returns the intervening bounded journal events, a
separate failure/crash/ANR list, and final runtime and task snapshots. Traces
are process-local, keep no additional event history, and at most 16 may remain
open. `truncated` explicitly reports whether the shared 256-event journal
evicted the beginning. Traces are intended to wrap one reproducible operation
rather than provide persistent telemetry.

Asynchronous commands return when MagicDesk accepts the request. Use
`wait_for_state` to establish the required postcondition instead of assuming a
fixed delay.

Observation expiration returns `success=true`, `matched=false`, and
`waitExpired=true`. It does not cancel or fail the observed operation. A matched
condition has `waitExpired=false`; invalid requests and observation errors are
still tool failures. Always inspect `matched`, not only the common envelope.

Read-only resources are available at `magicdesk://state`,
`magicdesk://displays`, `magicdesk://tasks`, `magicdesk://apps`,
`magicdesk://events`, `magicdesk://diagnostics`, and
`magicdesk://self-test`.

## Security Boundary

- Loopback and optional network listeners have independent bindings, tokens
  and live permission policies. Network binds one selected private IPv4 address,
  not a wildcard, and its HTTP traffic is unencrypted.
- Remote access uses an independent loopback TLS listener, credential and grants
  behind an outbound SSH forward. It rejects browser Origin headers.
- A 256-bit token authenticates every request with constant-time comparison.
- Supplied browser origins are validated against the listener's binding policy;
  network requests must use the exact bound origin.
- Request lines, headers, bodies, workers, queues, screenshots, list pages,
  event history, shell sessions, and Terminal reads are bounded.
- ADB forwarding is an optional transport, not authorization. Any client that
  can reach a listener must still provide its token. Treat it as a password.
- MCP permissions do not elevate the service identity. With an unrestricted root service,
  shell-gated operations consequently have root privileges by the user's
  explicit choice.
- Android handler discovery reports the selected visibility scope, exported
  state, required permission, and exact component. Actual execution remains
  subject to Android's component and permission checks.
- A valid token permits observation; mutations and sensitive content require
  their respective grants. Shell and input grants allow broad device control.
  Revocation affects subsequent requests, not accepted operations. Keep unused
  listeners disabled.

## Android App Functions

On Android 16 and newer, MagicDesk publishes App Functions for reading desktop
state, starting or closing a desktop, launching an Android application,
opening Settings, listing and invoking semantic Android actions, and reading
their Activity results. Action parameters and results use the same JSON
contracts as the authenticated automation gateway.

The platform protects the service with
`android.permission.BIND_APP_FUNCTION_SERVICE`. Ordinary applications cannot
bind directly. Android 11 through 15 keep the component disabled. App Functions omit
force-stop, synthetic input, self-test, direct filesystem operations, and
shell execution. This published service is independent of the MCP tools that
discover and invoke App Functions exported by other applications.

## Self-Tests

Select the window manager independently of the test display in Diagnostics.
On Android 11-14 only Windowed desktop is available. The choice applies to
one run and does not change the user's preferred desktop.

- `run_self_test(engine="magicdesk", target="simulated")` exercises Windowed
  desktop (Android 11+). Two real test Activities run on separate private
  displays. Checks compare the frame stack with Android task placement,
  client bounds, typed text and, on API 34+, pixels on the output. They cover
  Alt+Tab, taskbar minimize/restore, Show desktop, resize, maximize, fullscreen,
  focus after closing a window and release of the remaining client on teardown.
  The display owner checks private display identity at launch and removal;
  the public display catalog hides these displays even while they are live.
  The run does not provision managed Desktop or acquire HOME.
- `run_self_test(engine="system", target="simulated")` exercises Android
  freeform and managed Desktop (Android 15+). This is the default when
  `engine` is omitted, irrespective of the preference for new desktops.

Both use the same permission, display targets, execution modes, cancellation,
and report lifecycle. Synthetic input does not qualify physical peripherals.

Diagnostics shows live test progress from the same `DesktopSelfTestRunState`
snapshot exposed by MCP: current stage code/label, last completed check/result,
PASS/WARN/FAIL/NOT_TESTED counts, cancellation and cleanup state. Visible UI
subscribes to changes; there is no progress polling or repeated compatibility
report collection. Preparation and execution outlive Activity recreation.

During simulated, wired and wireless tests, the phone's Diagnostics task also
acts as the input guard. It keeps the screen awake, records unexpected touches,
keys and disappearance, and permits the Stop self-test button. Planned phone
task transfers retain their existing displacement checks. Phone tests never
keep Diagnostics above the workspace under test. Cancellation still runs cleanup
and preserves the previous saved result.

Interactive self-tests require an awake, unlocked device and a visible target.
Taskbar and Alt+Tab rendering checks use spatially distributed opaque content
samples from the live native View hierarchy, compared against the composed
display. The reference excludes translucent pixels and waits for presentation
effects to complete; it does not assume an opaque background or available blur.
Missing, occluded and partially covered content remains a failure. These
on-demand visual checks do not change the theme, window state or input assertions.
Each System test first opens and closes an independent freeform fixture on the selected
display, before acquiring HOME or starting Desktop. `FREEFORM-INDEPENDENT` checks
the application's first frame, actual windowing mode, visibility, bounds and cleanup;
accepting a launch alone is not a pass. It uses the shared shell launch and WCT
freeform transition, without enabling freeform settings or acquiring a Desktop
session. These results describe independent window support separately from the
managed workspace checks that follow.
Desktop startup then runs through the production queue inside the recorded test.
Its completion callback includes unrecoverable host or role-cleanup failures; these fail
`DESKTOP-001` without discarding earlier probe results or waiting for a nonexistent
host. HOME refusal alone can use the ordinary host through the production fallback.
Successful startup must still publish the selected workspace's host
before managed window checks run. Cancellation and failure retain unconditional
fixture/display cleanup, without presenting HOME when Desktop was never attempted.
Startup rollback is recorded as a failure, not user cancellation, so its report
is saved. Explicit Stop and subsequent loss of an established session still cancel.
`get_state.readiness` reports awake, lock, and privileged-service prerequisites and explicit
required actions; unknown lock observations never mean ready. `get_state.app`
includes a source build identity, process instance id, and installation time,
so builds sharing a version number and restarted processes can be distinguished.

`get_self_test` separates `currentRun` from `lastCompletedResult`. Each has its
own run id, engine, target, build identity, and structured checks/failures. Current-run
checks retain the last 512 entries and preserve the first failure separately;
the saved result retains the first 512 checks and up to 512 failures with
explicit truncation flags. `includeReport=true` adds a bounded text report from
that saved result only. A cancelled run does not replace the last saved result.
`wait_for_state(condition=self_test_finished, runId=...)` matches only that run,
including its saved result after a process restart. It never attaches an older
report to a new request. Outcome and cancellation reason are distinct fields.
Expected fixture-display removal is owned by the exact test run and does not
mark successful cleanup as user/session cancellation.

MCP can start and observe phone, simulated, wired, and wireless tests without
weakening their assertions or changing their production cleanup path. The
optional `mode` is `full` by default. `fail_fast` stops the workflow after the
first recorded FAIL, while still running task/display cleanup, restoring the
phone orientation policy, and writing final transition diagnostics.

An independent scenario may contain required, dependent steps. In `full` mode,
a required failure skips the rest of that scenario, retaining its original FAIL.
The application-fullscreen scenario records `WINDOW-APP-REMAINING` when this
happens. `WINDOW-APP-CLEANUP` then closes temporary fixtures through production
task cleanup and verifies the retained primary window's mode, bounds and input
focus before later window/input checks can run. Cleanup is observed under its
own stage, not the failed assertion. Failed cleanup aborts the remaining workflow;
`fail_fast` and cancellation proceed directly to the global finalizer instead.

`WINDOW-022` recreates the immersive browser fixture through Android's Activity
lifecycle. Its saved state restores the application request and client layout;
the check requires a fresh frame acknowledgement, fullscreen geometry and input
focus. Hardware configuration changes must not silently reset the fixture's
toolbar while a previous instance's fullscreen marker remains on disk.

The instrumented phone round-trip (`WINDOW-009`, `WINDOW-008`, `WINDOW-014`)
tests native task placement and surface continuity without Desktop admission.
`WINDOW-OWNERSHIP-001` and `002` require the task to remain independent on the
phone and after the direct freeform return. `WINDOW-OWNERSHIP-003` explicitly
admits it through the production Desktop gateway and verifies managed focus
before continuing the window workflow. Moving a task is not implicit ownership.

`INPUT-VIRTUAL-001` checks the production phone-pointer device and route readiness
on external targets using existing input lifecycle events. Synthetic window-input
checks bypass this device, so they cannot establish its readiness. This does not
claim coverage of physical mouse input or finger gestures on the phone touchpad.

The pre-run transition health entry records a one-shot WMShell queue snapshot,
separately from WindowManager's transition-performance sessions. A window-setup
query explicitly selects the WMShell dumpable: SystemUI's default critical-only
dump may omit this normal-priority section. Missing queue data remains unknown,
not idle. A window-setup
idle timeout includes the final pending tokens, ready-during-sync queue, and
active tracks. The same bounded snapshot is included in Compatibility reports.
An old pending token is not ignored: the idle assertion remains strict. Comparing
the before-test snapshot with the timeout distinguishes pre-existing SystemUI
state from a transition created during the run, without background observation.

Every self-test session uses an isolated workspace policy: it neither restores
the saved user window stack nor persists test window state. Simulated tests use
1920x1080 at 160 DPI independently of saved display preferences and Android's
retained density override. Their display profile remains in memory; the saved
user profile is unchanged. The phone rotation
is locked at its current value for the run and restored exactly afterward. If
the tested desktop session closes, its existing lifecycle event cancels the run
and cleanup begins; no background session polling is added.

`LAYOUT-001` verifies a two-task geometry plan before production activation.
`LAYOUT-002` releases that temporary policy and verifies the original floating
rectangles. Both use the shared workspace queue and shell geometry executor;
the test policy does not change task focus or Android hierarchy itself.

The native-caption snap scenario (`NATIVE-SNAP-001` through `003`, with dependent
`FOCUS-006` and `007`) runs only when the platform diagnostics provider defines
that scenario. Currently only the Nubia windowing profile opts in. Other
platforms record these checks as NOT_TESTED with an explicit coverage reason;
the test does not guess caption actions from another firmware's button layout.
This does not declare native snap unsupported. Common placement, focus,
Alt+Tab, maximized and fullscreen checks still run on every platform. Failures
inside an enabled native-caption scenario retain normal FAIL/fail-fast behavior.

After moving Diagnostics behind the phone UI and releasing its input guard,
the test waits for an already-requested touchpad's visibility event before
recording `PHONEUI-001`. The guard's stop callback does not imply that Android
has started the uncovered Activity. This bounded
event wait neither opens nor repairs the touchpad; failure to return remains a
test failure.

`DESKTOP-003` compares every native panel's identity, edge, content and paint
bounds with the committed shared `ShellLayout`, and verifies the same model's
work area against the desktop host. It supports panels on any edge, floating
docks, multiple panels, auto-hide reservations and stable system insets.
Fullscreen concealment checks sample every panel and its reveal edge in one
capture, excluding system bars; visibility flags alone do not prove concealment.

Window fixtures retain ordinary task lifetime and are not excluded from Android
Recents. An excluded task staged behind HOME can be removed by Android's idle
Recents trimming before its first reveal (`recent-task-trimmed`), independently
of the window transaction. Fixture cleanup explicitly removes the test tasks;
it does not rely on that system trimming. Permission protection, production
launch paths, and hierarchy/visibility assertions remain unchanged.

Cleanup closes only the captured fixture tasks through the production task
controller, then awaits the common Close-to-HOME coordinator. It does not
release HOME or the desktop host through a separate test-only close path.
`CLEANUP-HOME-001` checks that the resolved primary HOME component is visible
and focused on display 0 after Close-to-HOME, before the harness restores Diagnostics.
When the display-removal suite already destroyed the display, the required
destination is instead Control Panel, matching production display-loss recovery.
This expectation comes from display lifecycle, not the observed foreground window.
The check distinguishes a secondary launcher from the same package. If Android needs
a user choice because HOME is unassigned, this component check is NOT_TESTED;
it never chooses a launcher for the user. All waits are confined to the test.

`ACTIVITY-RESULT-001` exercises an ordinary app-owned `startActivityForResult`
within a freeform task, rather than launching another task through MagicDesk.
It checks the child's first frame, unchanged task identity/mode/bounds, the
result returned by system Back, input delivered to the parent, and continuous
taskbar visibility. This catches hierarchy failures in Android's nested
Activity launch path that independent new-window tests do not cover.
Its task-stack guard separates parent preparation (`ACTIVITY-RESULT-PREPARE-001`),
the stable parent task during the child/result exchange (`ACTIVITY-RESULT-001`),
and parent removal (`ACTIVITY-RESULT-CLEANUP-001`). Launch and cleanup remain
observed as separate one-way transitions; an unexpected task or mode change
during the child/result exchange still fails `WINDOW-STACK-001`.
