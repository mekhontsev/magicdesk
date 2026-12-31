# Compatibility and issue reports

MagicDesk requires ARM64 and Android 11 (API 30) or later. Managed Desktop
requires Android 15 (API 35) or later. Linux desktops, terminals and automation
have [their own requirements](runtime-api-levels.md#supported-contract).
Android 11-13 still need device tests. Android 14 has
[partial coverage on the Samsung Galaxy A52s](testing-backlog.md#android-14-shared-services).

- [Tested firmware](#tested-firmware) and [support levels](#support-levels)
- [Known limitations](#known-limitations) and [error behavior](#error-behavior)
- [Create a report](#creating-a-report) or [test a new firmware](#onboarding-a-new-firmware)

## Platform and Firmware

The standard Android driver supports phone, simulated and already connected
secondary displays. MagicDesk selects firmware extensions by the interfaces
they provide, not by the device name. A ZTE device does not automatically use
the Nubia driver. On a Nubia phone with a custom ROM, MagicDesk uses standard
Android behavior where the vendor API is absent. Projection, pointer control,
background work, internal audio, diagnostics and hardware controls are
detected separately.

Honor's geometry adapter requires both a readable freeform scale in `TaskInfo`
and the transaction methods for writing scale and caller-calculated bounds.
With only the reader, launch, resize and restore use standard Android bounds.
With both interfaces, the adapter distinguishes logical content dimensions from the window's visible
display-space bounds. MagicDesk placement, snapping, restore and transfer use
the visible bounds; transaction-local scale and logical dimensions are applied
together. In managed Desktop, a released native scale change requests one
logical resize, preserving the chosen visible footprint and previous content
scale. It uses the existing task observer and geometry transition, without
replacing native gestures or captions. Mode/display changes, logical resizes
and pending MagicDesk geometry commands are excluded. Missing firmware access
or failed convergence is reported as `WINDOW-SCALE-001`, without a repair loop.
**Settings > Compatibility > Firmware window geometry** disables this adaptation
after restarting MagicDesk, without changing system settings or requiring another
APK. The option appears only when the firmware interface is detected.
Reports include both coordinate spaces, scale availability and the adapter's
read/write status. Detection and local fixture tests are not proof of working
transitions on an untested Honor firmware; gesture rebound and SystemUI scale
synchronization still require remote-device verification.
The [Honor vendor audit](honor-vendor-audit.md) records interface ownership,
resize-animation limitations and the scope of available evidence.

On Xiaomi firmware exposing both the freeform stack in `TaskInfo` and the
corresponding transaction writer, MagicDesk uses the visible footprint of
ordinary floating windows. It does not treat a pinned or mini window as a
normal task. On a Redmi Pad Pro 5G running Android 16, an explicit resize to
1280 x 800 at 320 dpi produced a matching window frame, input bounds and
640 x 400 dp of application space. This does not lift firmware limits on the
number or stacking of floating windows. A launch outside a managed desktop
can still receive the system's initial placement. The same **Firmware window
geometry** preference applies to both adapters. It is shown when the connected
command service detects the complete interface.

On the [tested Redmi Pad Pro 5G](#tested-firmware), use
**Desktop > [MagicDesk](getting-started.md#windowed-desktop)** for a
multi-window workspace. Its frames do not use Xiaomi's floating window stack.
HyperOS can still show its three-dot menu inside a client. On a simulated
display, half- and quarter-window arrangements and restore matched the
requested bounds in both engines. This covers MagicDesk's arrangement
commands, not Xiaomi's caption gestures.

**System** desktop is not qualified on this firmware. With Xiaomi desktop mode off, the built-in
display allowed two normal floating windows. Opening a third displaced the
oldest. On a simulated display, floating windows could remain above a focused
fullscreen task, and launching a floating window could bring HOME to the
foreground on the built-in display. The geometry adapter does not change
launcher policy or override the system's stacking limits.

The selected driver owns firmware-specific windowing properties, projection
state and output modes, cursor observation, optional
application entry points, and compatibility probes. Missing vendor interfaces
therefore appear as unavailable capabilities in Diagnostics instead of sending
the common runtime through an unrelated Nubia code path.

The platform baseline is not a guarantee that every hook exists on every
model. The firmware must expose working freeform task support and, for an
external session, a secondary display that accepts application tasks. Managed
projection, optional cursor observation, external-display input routing,
WMShell desktop commands, and several task transitions can still depend on
firmware behavior.

In **Apps**, choose **Window** to request freeform on the selected display
without starting Desktop.
This requires Shell access and working firmware freeform support; it does not
claim HOME or change system setup. Stock Nubia/REDMAGIC windowing requires
managed Desktop because its task/Recents state needs session cleanup, so the
independent **Window** choice is unavailable there. The diagnostic freeform probe
remains available independently of this production policy.

**Settings > Android system > List MagicDesk as a Home app** registers a
regular primary and secondary launcher without Shell access. Select it in
Android's Home settings. Home presents an existing workspace on the same
display. Without one, it shows fullscreen Start by default; the optional
Desktop destination starts a local workspace when the display and runtime
support it. Closing Desktop returns to Home without restarting it.
Registration is changed outside a session;
while registered, Desktop never borrows or restores the user's launcher.

Otherwise **Settings > Desktop > Try to become the Home app** defaults to on. Turning it
off skips HOME and secondary-launcher selection. If acquisition is refused,
startup rolls back any partial selection and continues with an ordinary
fullscreen Desktop host. A failed rollback remains an explicit error, not a
successful fallback. The shared session retains its chosen mode until its last
workspace closes. Without HOME, system Home/Recents remain with the stock
launcher. MagicDesk does not change the preferred secondary launcher or
redirect Recents. The [secondary-HOME guard](fullscreen-transitions.md#system-home-instances)
still rejects unaddressed selectors while an external workspace is active.
Window management still requires the firmware capabilities described
above; avoiding HOME does not repair broken native captions.

The no-HOME path is verified on NX809J/API 36 with a simulated display: Desktop
rendering, Start, windowed launch, fullscreen/restore and cleanup retain the
system HOME holder. Acquisition-refusal rollback has unit coverage; equivalent
managed Desktop behavior on HONOR/API 37 remains unverified.

In **Device Setup > Window setup**, **Use current settings** leaves Android's
window settings and optional firmware properties untouched. Try this first to
keep the phone's native floating windows or gaming sidebar while using an external
display. The firmware still decides which apps can open in freeform; this choice
neither proves support nor undoes previous system changes.

**Enable Android window overrides** enables freeform support and forced activity
resizing through the authorized service, normally shell UID 2000. These overrides
affect all displays and survive Close Desktop. Restore defaults removes them;
Android may need a restart to apply or remove them. Choosing current settings
does not dismiss a restart already pending from an earlier setup change.

**Settings > Android system** exposes Android's optional
`force_desktop_mode_on_external_displays` setting. The switch reads the actual
Android value and changes it only with shell access and no desktop session.
Opening Settings or preparing the device does not enable it. Reconnecting the
external display can apply the change; some firmware may require a restart.
This advisory does not block MagicDesk startup. Diagnostics reports informational state,
not a required capability. The setting can add system navigation bars to
secondary displays and does not guarantee physical-input routing. It survives
Close Desktop; Restore defaults removes this override too.

When the shared Android preference currently mirrors the built-in display,
**Start** on an eligible external display requests extended mode.
Android's setting is shared, so this also changes other connected displays
affected by that preference. MagicDesk then revalidates the selected display
before preparing Desktop. This uses the existing Start
action; connecting a display, launching an app, Portable Desktop, and closing
Desktop do not change the shared mirroring setting. The separate system
desktop-mode setting is not enabled implicitly.

Secondary sessions use a freeform display default when WMShell advertises its
desktop provider. Without that provider, they retain a fullscreen default and
explicitly place application tasks in freeform. The legacy caption renderer can
otherwise decorate the transparent shell host and crash SystemUI when its
buttons address a task absent from WMShell's own organizer. The selected default
is applied before creating shell hosts. Explicit fullscreen tasks remain supported;
the phone display default is never changed. Diagnostics distinguishes this
shared policy from optional focus repair and reports pending display
mode restoration. Restoration receipts retain both the previous and applied mode,
so Close does not overwrite another owner's change. Disconnected
physical displays are reconciled by stable identity when they return.

Control Panel highlights **Desktop: System** in the warning color when required setup is complete but
WMShell advertises no desktop provider. Tap it to see **Limited** and an explanation of
freeform fallback and firmware window-control limitations. **Unverified** means
the provider probe could not be read, not that the provider is absent. These
statuses do not change access grants or independent tool availability. Native
provider detection is not a guarantee of correct captions on every firmware.

In **Device Setup**, the **Device restrictions** value can be changed when the
selected platform supports writing it and Desktop is closed. Confirmation
explains that enabling restrictions may hide the phone's top App Handle but
also remove desktop title-bar buttons. Applying the change restarts only SystemUI,
without rebooting the phone or erasing data. The flag is verified before restart;
denied writes leave SystemUI running. Restart attempts are limited to one per
minute and never automatically repeated. This is independent of Android's
external-display desktop-mode setting and is not performed at session boundaries.

**Settings > Appearance > System theme during Desktop** can temporarily select
Light or Dark for the whole Android system, including the phone. The default is
Do not change. Changes apply to running sessions; the last Desktop closing
restores the previous policy unless a later system-theme change was observed.
The Light option can help firmware whose fallback caption buttons disappear
under force-dark rendering. This does not add a missing native desktop provider
or its window-placement menu.

**Compatibility (next session)** groups seven
optional shared mechanisms: stalled-focus repair, stale fullscreen caption
refresh, Activity handoff mode/bounds repair, wired/wireless phone-task
isolation, retained phone-task recovery, stale phone freeform Recents cleanup,
and phone Recents redirection to HOME.
For external sessions, routed HOME selects phone Start's Recent page; for phone
Desktop, it reveals the hidden taskbar.
Every platform can override these individually. The Android baseline recommends
focus repair enabled and the other six disabled. Stock Nubia firmware recommends
all seven; hybrid firmware adds the recommendations of its selected components
to the baseline. Explicit user choices take precedence. A session retains its selection
through Close and display-loss cleanup; edits affect the next session.

**Reset to platform defaults** in this section removes all seven user overrides
and the optional Android external desktop-mode override (default: off).
It requires privileged service access and a closed Desktop. The selected platform supplies
the compatibility defaults again; application DPI profiles and other settings
are unchanged. This is separate from Device Setup's provisioning reset.

Reports distinguish defaults, saved overrides, next-session selection and active
selection. Physical input uses shared Android location-to-display associations,
not a compatibility preference. Diagnostics report actual routing and key-filter
readiness. The phone touchpad uses its own relative virtual mouse; neither it
nor physical right clicks require an absolute-position API. Software keyboard
input is independent. By default MagicDesk requests the keyboard on the phone;
**Show keyboard on app display** requests Android's local IME policy for the controlled external
display. The option is shared by Settings and the taskbar context menu, applies
live, and does not require a vendor extension or a particular keyboard. Actual
external-display presentation depends on the installed Android IME. Android
can keep a different policy or hide the keyboard. Control Panel shows a
separate notice without changing the saved preference or disabling the
touchpad or physical input. The live
setting needs shell access but not Desktop on any supported Android version.
The touchpad's **Show keyboard** button requests the keyboard for the current
application on the controlled display without changing editor focus. It uses
the same placement policy and requires an editor connection supplied by the
application, including a Linux host's input adapter.
With a physical keyboard, Linux windows do not request the on-screen keyboard
automatically. Selecting a display leaves Android's physical-keyboard preference
alone. **Show keyboard** can temporarily enable it for an external input session.
Disconnecting the keyboard or releasing input ends the override. MagicDesk
does not undo a change it observed you make in Android Settings.

On NX809J/API 36, a virtual display and an external keyboard emulated with
`uinput` exercised explicit requests with and without a focused editor, manual
preference changes and restoration after an APK replacement retaining app data.
This tests Android's input classification and settings, not physical USB
hotplug, HDMI placement or a live Shizuku restart.

If a game captures the mouse, tap **Release cursor** on the phone touchpad.
This gives focus to the touchpad window without releasing input control of the
external display. The same button is available without Desktop.
Optional pointer observation and coordinate injection remain separate. Coordinate automation
uses Android display-targeted mouse events; it does not move a global vendor
cursor. A position query without a display identity is reported separately as
an unscoped observation, never as a confirmed position on the desktop.

Phone desktop availability is independent from external-display support.
MagicDesk reports Android's live
`config_canInternalDisplayHostDesktops` framework resource in Diagnostics, but
does not reject a local session from this value alone. A false value can disable
the framework's standard display-0 desktop path on some ROMs, while vendor or
shell windowing paths can remain usable. The phone self-test is the behavioral
source of truth; simulated and secondary-display support is unaffected.

## Support levels

- **Maintainer-verified** means the maintainer directly tested the workflows
  listed for that firmware. **Maintainer-verified shared services** covers
  independent tools only, not managed Desktop.
- **Community-tested** means a user supplied a complete diagnostics report and
  confirmed the relevant fixes and desktop workflows on that exact firmware.
  It is known compatible, but has not received the complete maintainer test
  matrix.
- **Compatible baseline, unverified** means an Android 15+ platform driver can
  provide the selected session type. MagicDesk allows startup, probes
  capabilities, and reports unavailable features individually. On the
  standard Android profile, external sessions use a secondary display that is
  already connected and reported by Android. A wireless connection button is
  shown when Android resolves `Settings.ACTION_CAST_SETTINGS`. It opens the
  system cast settings with ordinary app permissions. This checks the UI entry
  point, not Miracast support: desktop startup still requires Android to report
  a connected secondary display.
- **Unsupported platform** means the Android-version baseline or selected
  session requirements are not met. Device Setup does not apply unsupported
  platform-specific properties. An unsupported Desktop does not mean the APK's
  independent tools or automation are unavailable.

The [in-app catalog](../app/src/main/assets/compatibility/firmware-profiles.json)
recognizes a subset of the builds listed below. A missing match does not undo
device testing. Conversely, a matching model or reused fingerprint does not
qualify another ROM or OTA: Binder methods, components and shell commands can
change without an Android API-level change.

Android 15 is the managed-Desktop compatibility baseline, not by itself a verified
firmware profile. Its WMShell uses the older `desktopmode moveToDesktop`
command when that backend is enabled; MagicDesk detects either command name
and retains its direct transaction fallback. Its older window-container API is
handled by the central framework compatibility adapter. Frameworks without
application-requested visible inset types in `TaskInfo` report that specific
immersive-state observation as unavailable while the task
observer continues to provide lifecycle, focus, visibility, mode, and bounds.
MagicDesk does not infer a negative immersive request from that absence, so an
activity-mode guard will not override ambiguous application fullscreen. ROMs
that backport the field can use it on Android 15, but only if the framework also
enables publication of client requests. A declared field filled with the default
visible types is not evidence that the application declined immersive mode.
Diagnostics distinguishes an absent field, disabled publication, and an
unavailable feature-flag probe. Explicit MagicDesk fullscreen commands do not
depend on this observation.
Diagnostics reports the selected framework profile, immersive observation,
caption strategy, and InsetsSource signature separately from the vendor
platform composition. It also records the hybrid task-observation strategy,
150 ms active-session fallback interval, 16-task bound, and per-facet
provenance. These values identify behavior reconstructed from a bounded
typed Binder snapshot instead of a framework callback. Separate diagnostics
lines expose bounded polling, event-driven waits, and intentional runtime
delays, including their latest classified reason. Direct unclassified sleeps
and monitor waits are rejected by repository tests.

## Tested firmware

| Device | Firmware build | Support | Confirmed scope | Known limitations |
| --- | --- | --- | --- | --- |
| Redmi Pad Pro 5G (`24074RPD2G`) | HyperOS `OS3.0.306.0.WFSRUXM`, Android 16 / API 36 | Maintainer-verified Windowed desktop | Shizuku UID 2000, Windowed desktop self-tests on the built-in and simulated displays, explicit native freeform resize | System desktop has stacking and HOME limitations. Physical external displays and peripherals were not tested. |
| RedMagic 11 Pro (`NX809J`, EEA) | `20260204.221845` | Maintainer-verified | Wired and Miracast desktops, windows, physical and phone-side input, display modes, recording, hardware controls, and task recovery | The optional XR hot-plug kernel fix remains device and kernel specific |
| OnePlus 5 (`ONEPLUS A5000`) | LineageOS 22.2, Android 15 / API 35, `2ed70c6518` | Maintainer-verified | Phone and simulated desktops, Miracast, freeform and explicit fullscreen, focus, Alt+Tab, physical mouse/keyboard and layout switching, HOME/task/display cleanup, and remote MCP including APK updates | Application-requested immersive fullscreen remains unavailable (`WINDOW-015`); native caption snap is not part of this firmware's self-test scenario |
| Samsung Galaxy A52s (`SM-A528B`) | Android 14 / API 34, `A528BXXSBGYI3` | Maintainer-verified shared services | Shizuku UID 2000, network MCP, headless shell, display screenshots, UI actions, APK updates, Miracast touchpad, independent freeform windows and Debian Xfce over X11 | Desktop requires API 35. Android's global pointer target must match the output; IME fallback can be overridden by system policy without disabling input |
| RedMagic 11 Pro (`NX809J-UN`) | `20260625.022314` | Community-tested | Desktop startup, external sizing, task recovery, Mora discovery, output modes, and external-display recording | Not run through the complete maintainer hardware matrix |
| nubia Z80 Ultra (`NX741J`) | `20251229.234747` | Community-tested | Wired desktop, `2560x1080@75` output and wide external sizing on the physical display, multiple freeform windows, focus and keyboard input, phone-screen-off operation, task recovery, and simulated self-test cleanup | The vendor HDMI timing node is unavailable to shell UID 2000; Android's reported physical-display mode is sufficient for the confirmed wide output |

Exact tested fingerprints:

- `REDMAGIC/NX809J-EEA/NX809J:16/BQ2A.250705.001-BP2A.250605.031.A3/20260204.221845:user/release-keys`
- OnePlus 5 LineageOS build `2ed70c6518` reports `OnePlus/OnePlus5/OnePlus5:10/QKQ1.191014.012/2010292059:user/release-keys`. This reused stock fingerprint does not identify the installed ROM by itself: the verified target is LineageOS 22.2 / API 35 with that incremental build, not stock Android 10 or other Lineage builds.
- `samsung/a52sxqxx/a52sxq:14/UP1A.231005.007/A528BXXSBGYI3:user/release-keys`
- `REDMAGIC/NX809J-UN/NX809J:16/BQ2A.250705.001-BP2A.250605.031.A3/20260625.022314:user/release-keys`
- `nubia/PQ85A01-UN/PQ85A01:16/BQ2A.250705.001-BP2A.250605.031.A3/20251229.234747:user/release-keys`

Unverified workflows and partially completed test matrices remain in
[`testing-backlog.md`](testing-backlog.md). Each entry above covers only the
confirmed workflows on that firmware. Shared-service verification does not
establish Desktop, Linux-runtime or complete display-lifecycle compatibility.

The OnePlus profile uses the Standard Android provider without a firmware
extension. Its maintainer-verified scope documents direct testing, not a claim
that every self-test passes: `WINDOW-015` remains a known failure. Automatic
in-APK catalog recognition must not use its reused stock fingerprint alone.

## Known Limitations

- Nubia's optional projection protection is on by default for direct HDMI and
  Miracast Desktop. It temporarily disables the vendor casting package to prevent
  its password shield from repeatedly stealing focus. The vendor connection UI
  is unavailable during protection; Close Desktop restores its previous state. Saved privacy
  preferences are unchanged. The toggle is under **Compatibility (next session)**
  only on Nubia. After a process crash, restoration requires reopening MagicDesk
  with privileged access. Other vendor casting protocols are not verified.
  Caption preferences are read through a short-lived unstable provider client:
  provider death returns an unavailable value rather than making MagicDesk a
  dependent process that Android may kill. Restoration retains its saved value
  when the provider is unavailable.

  For interactive but invisible native captions, start a direct **System**
  desktop with SmartCast enabled. The filter request is automatic, independent
  of **Prevent Nubia privacy shield flicker**. To keep the provider available
  throughout the test, turn off that option before starting the session.
  In the compatibility report, `smartCastEnabledSetting=3` means disabled for
  this user. With `restorePending=false`, MagicDesk has no recorded package
  change to undo and will not enable it. `WIRED=provider=true; requested=false`
  means the wired privacy setting was on and the filter call returned without
  error, not that the firmware actually drew the captions. Check the report
  while Desktop is open and again after closing it.

- **Background UI while securely locked** is opt-in for owned virtual displays.
  The `alwaysUnlocked` flag does not keep a display powered or prevent firmware
  process freezing. Bounded `device.keep_awake(displayId=...)` work handles power
  and scoped protection without HOME. Verified on RM11/API 36 with UID 2000;
  other firmware and API 34 device coverage remain pending. On that device,
  display screenshots work while locked, but fresh task captures are rejected.

- **Protected content** on owned virtual displays requires secure-output
  permission in the current privileged service (normally root), a protected
  graphics path and a secure presentation output. Ordinary displays do not
  require root. Secure display creation does not guarantee DRM service policy,
  HDCP compatibility or playback on a particular receiver. Protected Viewer
  surfaces may be black in screenshots and recordings. `TRUSTED` and `SECURE`
  are independent Android properties.
- [Windowed desktop](getting-started.md#windowed-desktop) and
  [Android windows inside Linux](graphics.md#android-windows-in-linux) use
  private, non-secure displays. Android hides surfaces marked `FLAG_SECURE`
  even if the outer display has **Protected content** enabled.
- A display without Android's `TRUSTED` flag cannot directly host MagicDesk's
  organizer task areas. On public external outputs, **System** therefore
  uses a trusted portable workspace automatically. **MagicDesk** uses ordinary
  Activity placement, subject to Android's display launch rules. The portable Viewer uses
  an Activity or, when Activity placement fails, an Android `Presentation` on
  an eligible output. **Start portable desktop** also offers this path on trusted
  outputs. It reuses a compatible available virtual display before creating one.
  Google Cast receivers can expose this kind of public, untrusted display;
  it is distinct from a Miracast connection.
- Android 14 coverage is partial. Miracast input on the tested Samsung requires
  Android's shared pointer target to select the external display. Its Google Cast
  output has no input viewport and cannot use the same direct-pointer path.
  The [Miracast checks](testing-backlog.md#android-14-shared-services) cover
  a whole X11 desktop with the Xfwm compositor disabled. Wayland, individual
  Linux application hosts and PTY workflows still need API 34 validation.
  The current helpers are ARM64-only; see [Runtime API levels](runtime-api-levels.md).
- Application-requested immersive state may be unavailable on Android 15
  firmware, including the tested Lineage path. Explicit fullscreen remains a
  separate operation; unsupported observation is not a negative app request.
- Native caption controls vary by firmware. Production does not infer their
  meaning from coordinates. The native caption snap self-test scenario is
  currently supplied only by the Nubia diagnostics provider.
- On Nubia, Close Desktop can leave a stale caption strip inside applications
  released to independent fullscreen. Release-time synthetic inset repair is
  disabled because it caused content/caption overlap after reopening Desktop.
  The existing caption repair for transitions within an active Desktop is separate.
- WMShell's native close control can remove a Linux application's Android host directly, without
  a cancellable Activity callback. MagicDesk reopens a surviving client on its
  verified destination, so a save dialog remains accessible; the Android task ID
  changes and the window may briefly disappear. MagicDesk Close/Alt+F4/MCP requests
  retain the original host; see [X11 applications](x11.md#applications) and
  [Wayland host ownership](wayland.md#boundaries).
- Custom-caption mouse handling depends on WMShell preserving the application's
  display-specific gesture-exclusion regions. MagicDesk does not replace
  native captions or replay intercepted clicks.
- Abrupt display removal can leave framework transition-performance state.
  Cleanup detects new residue; it cannot safely repair an orphaned system
  transition by issuing another application transaction.
- Full work-profile/Private Space support and additional built-in screens on
  dual-screen devices are not implemented/verified by the current identity
  and display infrastructure.
- Embedded X11 and Wayland run programs through the selected User, Shell or
  Termux executor and need XKB data. User execution does not require Termux or
  a privileged service. Entering a prepared native chroot through Shell needs
  actual UID 0; the display server itself uses the app UID. Shroot supplies Linux
  clients without Android root when its independent kernel requirements are met; see its
  [coverage and limits](shroot.md#coverage-and-limits).
  No companion display-server APK is required. Both protocols
  use the [shared graphics backend](graphics.md); client GPU acceleration requires
  a compatible driver and buffer format. A software-rendered client remains
  supported without GPU import. Wayland currently admits linear RGB DMA-BUFs,
  not arbitrary modifiers. The embedded compositor does not start Xwayland;
  a nested Linux desktop may supply its own.
- In managed Desktop, supported Linux child windows extend beyond the parent's
  task crop. Independent hosts and unavailable external presentation use the
  in-window fallback. Whole Linux desktop viewers keep their children inside
  the guest desktop. See [dependent surfaces](shell-layout.md#application-relative-surfaces).
- Linux clipboard and copy drag-and-drop require compatible formats at both
  ends. Guest file recipes need the authenticated helper and shared paths exposed
  by their entry adapter. Other container-private paths are not guessed as host
  paths, and denied access is not retried through root. See
  [X11 transfers](x11.md#clipboard-and-drag-and-drop) and
  [Wayland transfers](wayland.md#host-interaction).

Native system shadows are expected. Self-test fixture-color comparisons account
for their dimming; a literal source RGB match is not required on the composed
screen.

## Error behavior

Failures that can be isolated should not terminate the desktop. MagicDesk keeps
the rest of the UI running, shows a short user-facing message with a stable
error code such as `[SHELL-CONSOLE-002]`, and records technical context for the
diagnostics report. A bounded set of recent error signatures suppresses
repetitions, exact duplicates from earlier process runs are collapsed when the
report is built, and the local event log is size-bounded.
Exception summaries put the deepest cause before the truncated stack. Shell
Binder failures retain bounded cause details in the exception message, including
display/user context for display-windowing and secondary-HOME operations.

Static environment states such as an unverified firmware profile, missing
Shizuku permission, or a stopped Shizuku server remain visible in **Capability
checks** but are not appended to the event history. Audits are read-only; the
event history is reserved for failed user or runtime operations.

Fatal uncaught exceptions are stored as `[CRASH-001]` before Android terminates
the process. Open Diagnostics after restarting MagicDesk to include that crash
in the next report.

Desktop application failures retain the framework-supplied exception message
and stack, correlated task/user identity, and the installed package version
when accessible. The shell sends a bounded typed event; metadata lookup and
persistent recording run outside the framework callback and UI thread. Messages
are capped at 1,024 characters and stacks at 12,000, with explicit truncation.
The size-bounded journal survives process restart; reports include at most eight
recent process failures within the existing 64,000-character event section.
Updating MagicDesk starts a fresh journal. Missing stacks or package versions
remain unavailable rather than being inferred.

## Creating a report

1. Reproduce the problem once.
2. Open **Tools > Diagnostics**. Device Setup also has a **Diagnostics** button
   when the desktop cannot start.
3. Press **Refresh** after the failing operation has completed.
4. Review the report, then use **Copy report** or **Share report**.
5. Attach the complete report to a [GitHub issue](https://github.com/mekhontsev/magicdesk/issues).
   Include exact reproduction steps, expected behavior and observed behavior.
   For security issues, use [private reporting](../SECURITY.md) instead.

**Share report** sends a ZIP containing the displayed report as `report.md`.
The archive name includes the device brand/model, MagicDesk version and report
generation time in UTC. **Copy report** copies the same report as plain text.

The report includes:

- MagicDesk version and Android build fingerprint;
- manufacturer, model, API level, security patch, and supported ABIs;
- selected privilege backend, active/configured runtime limits, actual service
  UID, and required desktop-windowing values;
- selected Shizuku-compatible manager and Termux package names, application
  labels, installed `versionName`/`versionCode`, or explicit metadata unavailability.
  Installed package versions are separate from the running launcher's API version;
  direct `su` startup is identified without assigning it a Shizuku manager;
- for active shell access, a non-destructive UserService capability
  probe covering its actual UID, SELinux domain, relevant Binder permissions,
  raw-input read/write access, `/dev/uinput` open access, and task APIs;
- on a selected vendor platform, additional non-destructive checks for its
  projection, input, hardware, launcher, and output-mode integrations;
- notification-listener and WMShell desktopmode probes;
- current displays and external input-device descriptors;
- one-shot window geometry for visible and freeform tasks: WindowManager frames
  and scale fields, SurfaceFlinger composition bounds/transforms, and input
  frames/matrices reused from the report's input snapshot. Each source has capture
  timestamps and explicit availability/truncation; the snapshots are not atomic.
  Task IDs are authoritative where supplied. Surface/input name matches are only
  candidates, particularly when one package has several tasks or user profiles.
  Missing transforms are unknown, not assumed to be identity. Raw window titles
  and input-event history are excluded;
- a one-shot input snapshot with aggregate virtual-pointer activity, MagicDesk
  virtual-device presence, current routing associations, and observed pointer
  position;
- a read-only vendor cooling-settings snapshot that distinguishes the selected
  system-controls provider, discovered fan/pump control keys, and readable
  effective state without changing cooling policy;
- bounded structured MagicDesk error events;
- failed secondary HOME launch evidence under `DESKTOP-LAUNCH-002`: launch
  stage, process/Binder caller UID, Android start result, requested display,
  returned task/type and a bounded pre-cleanup task sample across displays;
- failed HOME role assignment/restoration under `HOME-ROLE-002`: operation,
  user/package, original error and up to 128 lines/8,000 characters from selected
  Android role-service log tags during that operation. Capture runs only on
  failure, with a three-second command timeout; missing logs remain unavailable.
  Entries are time-correlated, not proof that every line belongs to the request;
- recent logcat entries from MagicDesk tags only;
- a schema-versioned JSON summary with platform composition, per-component
  providers, selected integration package metadata, typed capability observations,
  window-transition routing, and the manual compatibility checklist.

The report does not collect notification title/body text, user files, account
data, clipboard contents, or the installed-app list. Application exception
messages and stacks can contain app-supplied paths, URLs or other sensitive
values; review them before sharing. MagicDesk-only logs can still
contain package names, task ids, display ids, and filenames involved in a
failed operation. The bounded HOME failure excerpt can also contain system
role-service messages about other packages during the same operation. Review
the text before publishing it.

The shell capability probe does not read input events, inject a real event,
change a keyboard layout, alter display state, or write a hardware node.
Permissioned write paths are tested with rejected null arguments after Android
performs its permission check.

For an unknown firmware, **Extended vendor probe** is a separate, confirmed
action. It records only a bounded list of selected read-only system properties,
Binder/cmd service names, and framework filenames. It does not list installed
applications or inspect user storage. The saved section contains the build
fingerprint and selected platform composition so stale evidence remains
identifiable.

## Onboarding a new firmware

New vendor support is evidence-driven and keeps one APK:

Developers investigating the device with a coding agent should also follow the
canonical [AI-assisted device support workflow](ai-assisted-device-porting.md).
It covers MCP tracing, architecture classification, regression evidence, and
the handoff format without requiring the agent to inherit prior chat history.

1. Install the current development APK. Validate independent tools first;
   complete normal Device Setup only for managed Desktop on Android 15+.
2. Open **Tools > Diagnostics**, refresh the normal report, then explicitly run
   **Extended vendor probe** if the standard driver lacks a firmware feature.
3. Run the Windowed desktop self-test on Android 11+ and the System self-test
   on Android 15+ for each available phone, simulated, wired and wireless target.
   Keep the phone awake and unlocked. Record the engine with each result.
4. Open **Compatibility checklist** and record manual results for startup,
   window geometry, fullscreen restore, physical input, capture, task restore,
   HOME-role lifecycle, and output configuration on each target.
5. Attach the complete refreshed report and concise reproduction steps to one
   issue. The JSON section lets a maintainer turn the report into a regression
   fixture without copying vendor behavior into shared code.

An exact tested fingerprint can be added to the declarative profile catalog
after the relevant workflows are confirmed. A new platform extension is added
only when the report identifies a useful firmware interface that cannot be
expressed by the Standard Android baseline or an existing SoC backend. The
extension declares only the components it owns; all other behavior continues
through the baseline. Display drivers remain independent, so vendor support is
not multiplied into phone/wired/wireless/simulated driver combinations.

`raw_input.write` reports whether an event node can be opened with `O_RDWR`.
This is diagnostic permission evidence only. MagicDesk routes physical devices
through Android; it does not open or write their event nodes.

After applying Android window overrides and any requested reboot, the report should show
the common freeform/resizable settings enabled. The selected Nubia extension
also recommends `false` for `persist.wm.debug.desktop_mode_enforce_device_restrictions`
and `persist.wm.debug.desktop_use_rounded_corners`. These are optional: denied
writes or resets are recorded independently and do not block Desktop or the
remaining settings. An optional property requests reboot only after a verified
change. The report preserves empty and non-recommended values as warnings,
not evidence that freeform windows cannot work; use the self-tests to verify
actual behavior. WMShell command availability is probed independently; its
absence can use the central framework transaction path. A rejected required
setup operation still blocks Desktop, not independent tools.

On some Nubia firmware, Android keeps notification-listener access enabled
after an app process or package restart but does not bind the service again.
MagicDesk first requests a rebind through the public Android API. If the
listener is still disconnected two seconds later, it performs a public
`requestUnbind(ComponentName)` / `requestRebind(ComponentName)` cycle. The
cycle preserves the user's notification-access grant while forcing Android to
recreate the listener connection; it does not require root or Shizuku. A failed
recovery is reported as `[NOTIFICATIONS-005]`.

## Useful issue boundaries

Use one issue per reproducible failure. Do not combine an input-routing problem
with an unrelated window-decoration or XR-resolution problem. Include whether
the same operation works in the device's stock desktop or projection UI; that
distinguishes a MagicDesk integration failure from a firmware limitation.

For a display issue, include the monitor/glasses model, selected **Output
mode** when that control is available, and whether
the same timing works in system projection settings. For an input issue,
include the keyboard or
pointing-device model. For a window issue, include the affected Android package
and whether the task was windowed, maximized, snapped, or true fullscreen.

If the vendor HDMI-mode node is unavailable to shell UID 2000, MagicDesk tries
the selected SoC display backend before falling back to Android's public mode
list. When neither source exposes alternate timings, the current physical mode
is read-only and timing selection remains with the system projection UI. This
does not disable the desktop.
Desktop wallpaper can come from scoped theme resources (including AGSL), the
shared custom media file or bundled artwork; see [selection order](appearance.md#wallpaper-selection).
An unreadable shared file falls back to its last valid cache or the bundled
background. Animation, video and shader playback failures retain a static poster
without failing the desktop session. System background blur is optional: an
unavailable blur effect retains the configured translucent fill. Themes do not
repair Android's caption rendering or change framework windowing capabilities.
