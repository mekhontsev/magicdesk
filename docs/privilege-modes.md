# Privilege Boundaries

The APK baseline is Android 11; managed Desktop requires Android 15. Ordinary
UI, shared services, Desktop ownership and client authorization are separate
boundaries. A missing Desktop capability does not disable an independent tool.

- [Identities And Prerequisites](#identities-and-prerequisites)
- [Shell Service](#shell-service)
- [Content And Launch Authorization](#content-and-launch-authorization)
- [Appearance Resources](#appearance-resources)
- [Input And HOME Ownership](#input-and-home-ownership)
- [MCP Access](#mcp-access)
- [Persistent Setup Versus Session State](#persistent-setup-versus-session-state)
- [Optional Phone Power And Hardware](#optional-phone-power-and-hardware)
- [Artifact Trust](#artifact-trust)

## Identities And Prerequisites

| Boundary | Identity and authority |
| --- | --- |
| Ordinary UI and Android content integration | MagicDesk app UID and its Android permissions |
| Privileged files, shell, display, task and input operations | One authorized command service, normally shell UID 2000; started through Shizuku or optional `su` |
| User commands and PTYs | MagicDesk app UID; the same bundled mksh and native PTY protocol, without privileged-service startup |
| Termux commands and PTYs | Termux UID, with its external-command configuration and MagicDesk's `RUN_COMMAND` grant |
| Shroot | Explicit User (MagicDesk app UID) or Shell executor (UID 2000 or 0); no host identity switch or renderer elevation. Per-launch guest users and virtual root govern logical IDs and inode permissions, never host root. Trusted programs retain host authority. Missing kernel capabilities reject only the guest launch; see [Shroot](shroot.md). |
| Embedded X11 servers and clients | User route: server and clients under MagicDesk's app UID. Termux route: selected Termux UID. Shell route: server under MagicDesk's app UID, commands under the captured authorized service UID. Per-session Xauthority and Binder lifetime; renderer always uses the app UID. No per-command elevation or fallback. |
| Embedded Wayland servers and clients | User route: app-UID compositor and clients, including routed Shroot connections. Termux route: selected Termux UID and private named socket. Shell route: app-UID compositor and one inherited connection, or explicit Shroot routes for independent clients. Root chroot route: app-UID compositor and a session-owned broker under the already-selected root executor, with verified anonymous-buffer admission. No renderer elevation or global SELinux changes. |
| MCP request | Listener token and grants, followed by the operation's service and Android permission checks |
| External `RUN_COMMAND` | Explicit Android permission plus the local external-command opt-in; verified caller identity and the selected executor's prerequisites. Separate from MCP grants. Delegate only to trusted apps; see [External command API](run-command.md). |
| [Android windows in Linux](graphics.md#android-windows-in-linux) | The user approves one window or new windows of an app for this session in the focused viewer. Moving a task and delivering a drop each require separate approval. The client sees the window and sends input, without a privileged command channel. Drops use the current profile and the approved app on its private display. |
| Built-in CLI | Application commands use a private inherited channel with the same service prerequisites and implementation as MCP. The bundled [`curl`](automation.md#http-requests) runs under the caller's UID without this channel. |
| Explicit Linux command access | Launch-scoped delegation of that CLI through `--magicdesk` or `magicdesk-connect`. Linux programs retain their own UID; privileged commands use the already-selected service. No implicit elevation, system-directory mapping, or guest-kernel prerequisite for native Termux/PRoot. |
| Optional Kernel Fixes APK | Separate application with an explicit root workflow; never a main-APK dependency |

`RuntimeCapabilities` reports prerequisites; it does not grant permissions
or certify a firmware API. MCP and built-in UI can start before the privileged
service. Files and Shell-backed operations require it; User consoles and their
Linux sessions do not. Termux's terminal transport has
separate authorization. Creating a virtual display requires shell access, not
HOME or WMShell Desktop.

Display enumeration and interactive Activity launches on Android-accessible
secondary displays also work with App-only access. They use the caller's app UID
and ordinary display-launch checks, not an automatically elevated retry. Stable
monitor profiles, trusted virtual resources, global task placement and system
input routing remain privileged operations. Linux input delivered inside a graphical
host is distinct from Android-wide input injection.

## Shell Service

**Settings > Integrations > Privileged service** selects Shizuku (the default)
or **Root (su)**. Shizuku uses its official authorization and UserService API;
direct root asks the installed root manager to start the same service. There
is no libsu dependency, automatic backend fallback, or root requirement.

[Shevery](https://github.com/HmnDev-Tech/shevery) uses the same Shizuku transport,
not a separate service implementation. Select its package `com.hamondev.shevery`
under **Settings > Integrations > Shizuku manager package**, keeping **Privileged
service** set to **Shizuku**. Package changes apply after Exit and reopen;
[setup instructions](getting-started.md#privileged-service) cover manager replacement.
The effective UID and access limits apply equally to either manager.

The package fields also accept an ordered list separated by semicolons. The
Shizuku default is `com.hamondev.shevery;moe.shizuku.privileged.api`; an explicitly
saved list is retained. At process startup,
MagicDesk chooses the first installed package from left to right. Whitespace
and empty separators are ignored. Only the list is saved, not the resolved
choice; existing services never switch recipients in place. If none is installed,
the first entry remains the destination for the existing unavailable/install
diagnostics. Shizuku-Next uses the original Shizuku package name and needs no
additional entry. This is package selection, not a separate privilege backend
or a retry through another manager after a permission or service failure.

**Settings > Limits (next app start) > Maximum access** applies to either backend:

- **Root** permits the launcher's UID 0 or 2000, without elevating a shell launcher.
- **Shell** (default) reduces an initial UID 0 to 2000 before the working Java
  process starts. A Shizuku server already running as UID 2000 needs no extra bootstrap.
- **App only** does not construct, initialize or request either privilege transport.
  User consoles and app-owned Shroot remain available; Termux uses its own authorization.

Independent **Termux integration** and **Managed Desktop** switches default to on.
Disabling Termux blocks its RUN_COMMAND execution, PTYs and graphical executors, not shell-backed sessions or
the installed Termux app itself. Disabling Managed Desktop blocks System workspace
startup, setup and System self-tests. Independent display resources, input control,
the MagicDesk windowed host and its self-tests require privileged access, not managed Desktop.
System requires privileged access, API 35 and completed device setup.

`RuntimeLimits` stores app-private settings and freezes them at process startup.
Changing a limit does not interrupt current work: full Exit cleans up with the
active policy before reopening applies the new one. It does not change Shizuku's
UID, revoke Android permissions, or undo persistent Desktop setup. Limits govern
MagicDesk service entry points, not arbitrary programs launched by an authorized
User, Shell or Termux client. `RuntimeCapabilities` intersects them with actual capabilities;
MCP grants remain a separate boundary. Diagnostics publish active and configured limits.

The control panel exposes the same authorization request independently of
Desktop setup. **Access: shell / root / none** describes the connected service's
effective UID, not the selected launcher or its installation status. It updates
on service events. Tapping **Access** shows the startup method, effective UID
and active access ceiling; requesting access is an explicit dialog action.
A pending startup-policy change asks the user to Exit and
reopen MagicDesk. Full Exit performs normal cleanup first, suppresses rebinding,
and always ends the app process. Reopening captures all saved startup settings,
including integration packages; a Desktop Close does neither.

The native bootstrap establishes real/effective/saved UID and GID 2000,
shell supplementary groups, zero Linux capabilities and the shell SELinux
domain before `exec app_process`. Java verifies the resulting identity before
exposing its Binder. An unsupported identity transition fails explicitly; it
does not continue with root privileges. Reducing only the calling Java thread
would not restrict existing ART/Binder threads and is not used.

This limits the working service, not the application's permanent root-manager
authorization. Root authorization is still used during startup, and a trusted
client with arbitrary shell/input access is not confined by an application
sandbox. Root does not grant SystemUI identity, ownership of other apps' window
tokens, or a guarantee that a firmware operation works.

Optional **Protected content** virtual displays require the current service's
`CAPTURE_SECURE_VIDEO_OUTPUT` permission. Creation is explicit, paired with a
protected detached sink and secure Viewer output, and fails without that
permission. The request never changes backend or identity. It does not bypass
DRM license policy or authorize extraction of protected video.

Both transports expose `IShellCommandService` and the same operations. The app
checks the connected service's UID and APK build before publishing readiness.
Only the primary application process initializes the privilege transport;
auxiliary Activity processes do not launch or bind another command service.
The standalone process hands its Binder to a permission-protected provider;
the app checks a one-use startup nonce, independently reported child PID,
calling UID and build. Its command endpoint accepts only the exact app UID.
The temporary root bootstrap exposes no file, input or Desktop operations.

`ShellAccess` caches immutable connection state updated by binding and
permission events. Launcher readiness is not service readiness. Failed binding
attempts report an error without repeated root prompts; an explicit connection
request or a new launcher-availability event can retry. Cancelled callbacks
cannot replace a later binding. Ordinary commands do not repeat startup probes.

Finite operations use typed AIDL or bounded shell commands. Long-lived resources
have explicit Binder/descriptor owners. Process or service death releases those
resources; cleanup journals preserve pending restoration without overwriting
state another owner changed.

The privileged service can manage tasks, displays, input associations and
accessible files only where Android's permissions, SELinux and framework APIs
allow it. Shell is not SystemUI and does not own another application's window
tokens. Optional vendor methods are separately detected and allowlisted.

## Content And Launch Authorization

Built-in tools, the activity relay and the private window receiver use
`android.permission.SET_ACTIVITY_WATCHER` as a caller-side platform signature
gate. Shell holds it on Android 11 as well as later releases. MagicDesk does
not request this permission or install an activity watcher. This is a gate on
the launching UID, not proof of an MCP grant or of the selected destination.
Managed-only activities still use `MANAGE_ACTIVITY_TASKS`, which was named
`MANAGE_ACTIVITY_STACKS` on Android 11.

Files operates on paths accessible to the connected privileged service identity.
Other Android apps receive bounded content-URI grants for selected files, never the shell
Binder or unrestricted filesystem authority. Directory clipboard operations
stay internal. URI grants, app identity and shell placement authority are
checked independently.

Android intent integration checks whether the target is accessible to the
MagicDesk application. Shell supplies placement authority, not permission to
launch arbitrary protected targets on behalf of the app. App-authorized
PendingIntents retain their creator identity and grants.

Retained User, Shell and Termux terminals preserve their selected backend. A failed
Termux request is not retried as a shell command. Closing a window detaches its
view; explicit session termination or runtime exit releases the PTY. Package
replacement and process death do not preserve those terminals.
Closing a managed Termux tmux window releases its client PTY, not the server
session. A [guest tmux client](terminal-integration.md#sessions) retains its
Shroot PTY like other guest terminals.

X11 and Wayland clipboard and copy drag-and-drop use MIME offers and bounded content streams.
For a drag out of an Android window, MagicDesk receives the temporary read
grant as the app UID on the private display. Only a confirmed drop can
import the selected files into the Linux session. The client cannot request
an arbitrary Android URI or use the privileged service to read it.
Android recipients receive read-only URI grants, not privileged filesystem
authority. Native Termux clients use the retained server's Termux UID for files.
Linux recipes declare a guest file environment: its session-scoped helper opens
exported files inside the guest with the selected Linux user's credentials and
passes read-only descriptors over an authenticated Unix socket. This works for
PRoot and chroot without elevating either display server. Shell-hosted servers retain
their app UID; imported files use the session's shared content directory,
exposed by the entry script at `/tmp/magicdesk-x11/content` or
`/tmp/magicdesk-wayland/content` for the selected protocol.
Guest paths are never guessed as host paths or retried under another identity.
An unavailable guest helper fails the transfer, without a host-filesystem fallback.
Clipboard observation is scoped to a focused graphical host, not a global history.

## Appearance Resources

Native appearance uses app-private documents and verified immutable bundles.
Settings imports through Android document grants; MCP file import/export uses
the shared Files service and its explicit grants. Neither route starts Desktop,
acquires input or authorizes a new privileged service.

Themes supply bounded configuration, media and optional AGSL wallpaper programs,
not shell scripts, arbitrary file paths or network access. Shaders run in
Android's graphics pipeline. Source/FPS and media limits bound inputs but do not
guarantee GPU execution time for an arbitrary shader. See [Native Appearance](appearance.md)
for validation, resource limits and playback controls.

Device-signal bindings select only allowlisted measurements. CPU uses the
already-authorized shell service; public RAM/battery sources need no privilege.
Absent access yields an unavailable value, not elevation. Collectors exist only
while explicitly subscribed, share sources across outputs, and publish cached
values without a persistent measurement history.

## Input And HOME Ownership

Physical keyboards and mice remain Android devices. Explicit input control journals
and changes input-location associations for its selected display, with or without
Desktop. Composite devices sharing a location share one route; hot-plug callbacks reconcile them without
reading or forwarding the physical event streams.

`DesktopShortcutService` is a key-only Accessibility filter. It handles
Desktop shortcuts and display switching on confirmed routed keyboards. Outside
Desktop it can forward [shortcut chords](architecture-guardrails.md#route-devices-through-android)
to a focused Linux desktop, not ordinary editor text. It requests no
window-content access. Its session-owned enablement preserves
other Accessibility services. Layout cycling resolves Android physical-keyboard
layouts against enabled IME subtypes and synchronizes the selected subtype.
An IME must expose those languages through Android; MagicDesk does not choose
a replacement IME.

The phone touchpad owns one virtual relative mouse. Android handles cursor
acceleration, hover, dragging and right click. The external editor connects
directly to the user's normal phone IME through Android's display IME policy.
MagicDesk does not capture or relay its text.

IME placement is a separate, optional policy lease. It uses the same authorized
service but does not gate physical routing or the phone pointer. The service
returns the observed policy even when it differs from the request. Release
restores an owned policy only on the original display and without replacing
another owner's later change.

Close releases routing, shortcut enablement and the phone pointer only if that
workspace still owns input. Owned display removal also releases input targeting
that display. Binder death and durable ownership records cover
interrupted cleanup; unknown inventory is not treated as an empty device list.

A Desktop session can run with or without the HOME role. If MagicDesk acquires it,
all workspaces share one lease. Closing the last workspace restores the previous
role before tearing down its remaining task surfaces; disabling HOME components
comes later, so Android cannot remove a live host during task release.
Without that lease, the phone's launcher remains in control of HOME.
Inactive MagicDesk HOME components are disabled. Startup recovery relinquishes
stale HOME ownership before either privilege backend starts.

## MCP Access

The built-in CLI is a separate local adapter, not an unauthenticated HTTP path.
Its ephemeral channel is supplied automatically to explicitly launched shell
and optional Termux processes. It binds only to loopback and requires the inherited
256-bit secret for every request. Loading CLI code from the public APK is not authority.
Child scripts inherit the user's access; this is not a sandbox for untrusted
scripts. The CLI neither starts `su` nor changes the selected service identity.

MCP is disabled by default. Loopback binds to `127.0.0.1:8765`; optional network
access binds to one selected private IPv4 interface and configured port.
[Remote MCP](remote-mcp.md) uses outbound SSH and a separate loopback TLS endpoint.
Authentication and grants are independent for each transport. Authentication is
required even for observation. An SSH login alone grants no MCP privileges.

The full catalog remains discoverable. Observation is always allowed to an
authenticated client; additional grants cover:

- Desktop/application control.
- Injected input, self-tests and force-stop.
- Screen, clipboard and notification contents, plus script dialogs,
  notification publication and their user responses.
- File reads/downloads.
- File writes/uploads.
- Shell commands, terminals and background execution.
- MagicDesk APK updates.

An [upload or download](automation.md#file-transfers-and-updates) in a host
console requires both the file grant and shell command access on every request.
The console selects an existing executor, never a fallback to a different UID.

These are operation gates, not isolation between mutually untrusted clients.
Shell access can read and modify files; input can operate privileged UI.
Grant changes affect subsequent requests, not rollback of accepted actions.

Direct LAN transport is HTTP without TLS. Use a trusted LAN or protected VPN/tunnel,
never a directly exposed Internet endpoint. Android permissions and service
availability still apply after MCP authorization.

APK update is same-package and same-signer, using Android PackageInstaller.
A separate one-operation shell worker survives replacement, records the
installer result and resumes enabled automation. Reconnect is client-owned;
an unknown result is not permission to install again. See
[Automation](automation.md) for the exact operation protocol.

## Persistent Setup Versus Session State

Desktop setup on API 35+ can use the current firmware policy without writing
system settings. Explicit Android window setup manages two common global overrides:

```text
enable_freeform_support = 1
force_resizable_activities = 1
```

These are persistent provisioning, not Close-time leases. Firmware-specific
setup is owned by its extension; Nubia additionally manages the two allowlisted
desktop eligibility/rounded-corner properties described in the
[vendor audit](nubia-vendor-audit.md).

The optional `force_desktop_mode_on_external_displays` switch lives in
**Settings > Android system**. Android is its only value store. Changes require
shell access and no active Desktop; the UI warns about decorations and advises
reconnection or a firmware-dependent restart. It is not a required setup gate,
input-routing substitute or startup write. Close leaves it unchanged.

**Disable child process restrictions**, in the same section, controls Android's
system-wide `settings_enable_monitor_phantom_procs` flag. MagicDesk reads an
explicit global override as the app. Only resolving a missing override to a
framework default or changing it from MagicDesk needs the authorized service;
neither requires Desktop. A user change writes an
explicit global override and verifies it. There is no app preference copy,
automatic setup write or Close-time restoration. This override takes precedence
over the developer-option property. The setting does not prevent low-memory
kills or vendor-specific battery restrictions, and an unavailable flag is
reported as unknown, not disabled.

By contrast, HOME, input routes, display-default mode, external IME policy and
managed task density have session owners and restoration rules. Display
resources have their own lifetime: Close does not remove them, and removal
requires verified MagicDesk ownership.

**Restore defaults** removes Desktop setup overrides and primary-display
size/density/scaling overrides, and normalizes stale phone tasks. It restores
system defaults, not arbitrary earlier installation values.

## Optional Phone Power And Hardware

Phone-screen power control is shared Android behavior, exposed by long-pressing
Control Panel's black-screen icon. It requires discovered off/restore commands
and authorized shell access, not a vendor extension or Desktop. The helper
checks restoration before powering off. A phone-only work lease holds CPU power.
External Desktop controls can also attach work hints for that display's applications.
The optional Nubia background-work provider protects MagicDesk and the selected
display's application UIDs through transient `cfreezer` working-state hints.
The phone-power guard and bounded automation work share this scoped owner;
neither relies on HOME exemption. UID 2000 remains sufficient on tested firmware.

The helper restores power on normal cleanup, phone wake or owner loss; its shared
work claim is released after restoration. Closing an unrelated Desktop does not
release a phone-only owner. Vendor-hint failures are reported without discarding
the Android CPU wake lock. Idle parked displays retain no work claim. Hardware
settings and caption-privacy overrides have their own
capability checks and restoration owners. Details belong in the
[Nubia vendor audit](nubia-vendor-audit.md), not in shared input policy.

## Artifact Trust

Stable and development APKs use the same signing certificate. Its SHA-256 is:

```text
3A:F3:FE:F8:95:AC:BC:9C:B7:7B:FD:BB:7E:91:79:42:
95:70:72:14:97:E3:6E:C1:E4:19:68:C9:4B:52:99:50
```

The main APK contains no kernel module or loader. The independent
**MagicDesk Kernel Fixes** APK has its own explicit root workflow and is not
discovered or launched by MagicDesk. Its exact firmware restrictions are in
[VITURE XR resolution fix](xr-resolution-fix.md).
