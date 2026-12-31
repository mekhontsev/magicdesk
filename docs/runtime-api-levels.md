# Runtime API Levels

- [Supported Contract](#supported-contract)
- [Boundary Enforcement](#boundary-enforcement)
- [Release-Specific Behavior](#release-specific-behavior)
- [Verification](#verification)

## Supported Contract

The ARM64 APK requires **Android 11 / API 30** and targets API 37.
**Managed Desktop** and its self-tests require **Android 15 / API 35**.
The minimum version does not guarantee every firmware capability. Android 11-13
still need device testing. Android 14 has [partial shared-service coverage](testing-backlog.md#android-14-shared-services)
on the Samsung SM-A528B with Shizuku UID 2000.

| Subsystem | Additional prerequisites |
| --- | --- |
| UI, User console, local settings, themes, public display inventory | Ordinary app access. Interactive placement uses public launch options on accessible displays. Android can reject a destination. |
| MCP | Explicit client grants. The direct LAN listener needs the local-network runtime permission on API 37+. Loopback and [remote MCP over SSH](remote-mcp.md) do not require the LAN listener. |
| CLI, script dialogs and notifications | An inherited MagicDesk command channel or the appropriate MCP grant. Background placement needs the privileged launcher. Check notification and channel access; request notification permission only on API 33+. Standalone tools such as `curl` use the caller's own authority. |
| Shell, Files and transfers | Authorized privileged service for shell-backed operations. |
| External Android commands | User opt-in and caller's `io.github.mekhontsev.magicdesk.permission.RUN_COMMAND` grant. The chosen executor retains its prerequisites; Android's background rules apply. |
| [Shroot environments](shroot.md#requirements) and [Capsules](capsules.md) | The engine runs outside ART. Probe kernel operations in the selected executor. User and a capsule's own UID do not require Shell. A failed probe rejects the launch, not other tools. |
| Termux | Installed Termux, external commands enabled and its `RUN_COMMAND` grant. |
| [Linux audio](audio.md) | An explicitly selected executor. Playback is independent of graphics and Android audio capture. |
| [X11](x11.md) and [Wayland](wayland.md) | Selected executor and XKB data. User and Termux work without Shell. Shell clients use an app-UID server. Prepared chroot requires actual UID 0. No HOME, managed Desktop, Termux:X11 APK or privileged renderer. |
| [Android windows in Linux](graphics.md#android-windows-in-linux) | Whole desktop, visible MagicDesk viewer, user consent, authorized service and working private display, task and input operations. Optional for both protocols. A connected capsule needs its own window grant, not managed Desktop. |
| APK replacement | Authorized service and update grant. PackageInstaller and a separate worker own replacement; observe the exact update ID after reconnect. |
| Virtual displays, background launch, task placement and Viewer control | Authorized service and corresponding framework methods. A direct output from our virtual display does not require mirroring another display. Existing-display mirrors require platform support and `READ_FRAME_BUFFER`. |
| Protected display | Additionally `CAPTURE_SECURE_VIDEO_OUTPUT`, protected buffers and a secure output. Never requested for Android windows sent to Linux. |
| Screenshots | Authorized service, `READ_FRAME_BUFFER` and the respective framework capture API. Logical display capture via WindowManager targets API 34+. Fresh task capture never substitutes a Recent thumbnail. |
| Android UI automation | Authorized service and a free UiAutomation connection. Task selection needs the platform's window owner accessor. Unknown ownership cannot satisfy a task query. |
| Physical input routing | Privileged input association and viewport support. Android 14 uses a shared pointer target; API 35+ supports per-device routes. Input inside a Linux viewer does not require global physical routing. |
| Windowed desktop | API 30+, authorized Shell service, private display creation and per-display input. Runs as an ordinary task and does not provision managed Desktop. |
| Managed Desktop | API 35+, Desktop provisioning, task/window/input APIs. Independent freeform still depends on firmware. |
| Sparse shell panels | Managed Desktop plus `ACCESS_SURFACE_FLINGER`, trusted overlays, exact input-region observation and InputDispatcher acknowledgement. Missing capabilities reject panel admission only. |

## Boundary Enforcement

`RuntimeLimits` freezes the user's access ceiling and Termux/Desktop switches at
process startup. These settings can restrict access, never grant new capabilities.
App-only startup does not bind or authorize Shizuku/root. Disabling Desktop also
prevents promotion on privileged-service reconnection and rejects direct service
Intents while retaining requested independent services. Termux-only tools remain
available with App-only access when Termux integration is enabled.

`RuntimeCapabilities` owns the Desktop SDK floor. Session launch checks it before
display-profile preparation, and runtime launch checks before starting the
service. The shared command executor rejects Desktop requests before resolving or creating a target.
A direct service Intent on an unsupported SDK retains only requested independent
services. Reconnecting the privileged service cannot promote Desktop on that SDK.

Shell binding passes the app's public Settings snapshot without resolving
optional windowing APIs. Their profile is detected once, on first use, in
`FrameworkWindowingCompat`. No additional polling, worker or recurring probe is
involved. Stale-HOME recovery remains an app-startup responsibility; independent
service startup never acquires a new HOME lease.

Below API 35 the control panel omits the window manager selector. **Start desktop**
and **Start portable desktop here** use the MagicDesk windowed host; neither
requests managed Desktop. Diagnostics offers only the Windowed desktop self-test
on these releases. `get_state.readiness.selfTestReady` and
`selfTestUnavailableReason` describe the default System test, which rejects
unsupported requests before session/display preparation. `windowedSelfTestReady`
describes the MagicDesk engine independently of managed Desktop support.
Device readiness and client grants remain separate.

Termux-only operation does not need the privileged display catalog. The panel
and Start can select any display exposed to the app. Interactive launches without
shell use ordinary Activity options, including for terminal and Linux windows;
Android can reject destinations such as untrusted outputs. Reopening a live own
terminal or graphical task on its current display uses Android's own-task API.
App-only display addresses are connection-scoped and expire on disconnect or
process restart; public APIs do not expose stable physical identities or transport
types. Unknown metadata and unavailable persistent profiles stay explicit.
Global task queries, moving an existing task, creating our trusted displays,
Viewer capture/input and background automation launches still require the
privileged service. No fallback discards a requested destination or elevates a
failed launch. Privileged placement alongside Desktop retains its ownership checks.

## Release-Specific Behavior

- The [same theme](appearance.md#palette-sources) supplies colors, shapes,
  typography and images on every release. [Background blur](appearance.md#backdrops)
  needs API 31+ and compositor support. [AGSL wallpapers](appearance.md#agsl-wallpapers)
  need API 33+; older devices use the poster.
  The system accent starts at API 31 and semantic palette roles at API 34.
- [Hosted process admission](graphics.md#hosted-process-handoff) requires the
  expected UID and nonce on every release. The UID comes from Binder below
  API 34, never from an extra supplied by the announcing process.
- The task adapter resolves the platform inventory signature once. With no
  display-scoped query, filter by display before applying the caller's limit.
  Do not substitute stack identity for task identity. Android 11 can return
  an existing task separately from its ordering transaction.
- UI automation uses the platform's connection cache before API 34. Missing
  cache invalidation or task ownership stays unknown. Input connection
  extensions that reference surrounding text or snapshots load only from
  API 31 and 33 respectively.
- Privileged WindowManager IPC uses the shared `FrameworkWindowServiceApi`
  Binder connection, not `WindowManagerGlobal`'s application UI initialization.
  Newer framework builds can read animation scale from `ApplicationSharedMemory`
  there; standalone Shizuku UserServices and direct `su` processes do not receive
  the normal `bindApplication` shared-memory descriptor. Windowing, capture,
  mirroring, commit barriers, IME policy and device locking share this connection.
  It does not synthesize shared memory, disable framework caches or change the
  caller's permissions. Android 16 phone and virtual Desktop launch/cleanup and
  virtual-display capture are verified. Exact Android 17/HONOR device verification
  remains pending.
- `FrameworkInputRoutingApi` uses Android 14's unique-ID association methods;
  API 35+ uses their port-specific names. Physical input stays in InputReader.
  On API 34, mouse associations must match Android's shared pointer target.
  External input preparation offers the existing **System desktop mode on
  external displays** option and may require display reconnection. The system
  chooses the target when several displays are connected; a mismatch or unknown
  target fails explicitly rather than reporting working input. API 35+ retains
  per-device pointer routing.
  The output must have an Android input viewport. A Google Cast output without
  one is not equivalent to a Miracast output for direct pointer routing.
  The virtual phone mouse additionally requires a working native helper and
  permitted uinput access. These are runtime prerequisites, not vendor checks.
- Screen-keyboard placement is optional on every supported release. Its policy
  failure does not reject physical input or the touchpad. Settings exposes the
  preference with shell access independently of Desktop availability; the runtime
  reports the [placement result](automation.md#display-preparation) separately from routing readiness.
- Below API 35, private file drags remain within their source window. API 35 adds
  same-UID cross-window drag. Neither path exposes private payloads through an
  unrestricted global drag. Explicitly shareable content retains read-only URI
  grants on all supported releases. This follows Android's
  [same-application drag contract](https://developer.android.com/reference/android/view/View#DRAG_FLAG_GLOBAL_SAME_APPLICATION).
- `AndroidPendingIntentOptions` leaves background-start policy to the platform
  below API 34. On API 34-35 it uses the creator and sender opt-ins. API 36+
  distinguishes visible-only from unconditional authorization. See
  [ActivityOptions](https://developer.android.com/reference/android/app/ActivityOptions).
- Core library desugaring supplies Java collection, stream and NIO operations.
  The same native descriptor transport validates ancillary data on all releases.
- `FrameworkPackageInstallerApi` uses Android's session API and hidden shell
  flags/callbacks. Its separate update process does not remove the requirement
  to verify Binder identity and process restart on each supported release.
- `FrameworkVirtualDisplayApi` uses `DisplayManager.createVirtualDisplay` with
  hidden touch and trusted flags. Independent power groups need API 31+.
  Android 11 does not acquire a phone-wide wake lock as a substitute. A display's
  public API availability does not guarantee those privileges or firmware
  behavior. Failures stay local to that operation, not the entire tool runtime.
  Its opt-in `ALWAYS_UNLOCKED` policy and own-display-group requirement already
  exist in AOSP API 34, whose Shell package declares `ADD_ALWAYS_UNLOCKED_DISPLAY`.
  Creation checks the actual service identity and returned flag. This has been
  exercised on RM11/API 36 under UID 2000, not on an API 34 device; OEM process
  liveness and display power remain separate capabilities.

## Verification

### Android 17 Adaptation

The API-37 adapters follow published AOSP contracts, not a device certification:

- Logical-display capture selects the `ScreenCaptureInternal` argument/listener
  family when present, otherwise the older `ScreenCapture` family.
- Fresh task capture uses `ITaskSnapshotManager` when exposed, requesting full
  resolution without decorations or cache updates. Modern snapshots own their
  buffer: `wrapToBitmap`, dimension/validity accessors and `closeBuffer` replace
  the deprecated raw getter, which can exist but return null. Failures do not
  switch to Recent cache, another task or the foreground display.
- Client immersive-state publication is unconditional on API 37, but still
  requires the TaskInfo member. API 35/36 retain the feature-flag check, and the
  debug Android-15 profile can still mask publication.
- Enabled IME enumeration accepts the SafeList result or a direct list;
  only an absent newer method permits the legacy method. Permission failures
  are not retries through another API.
- Native WMShell conversion requires an advertised one-task signature. A
  required system desk ID is not invented; ordinary launch retains its WCT
  path. Recovery uses the advertised `moveTaskOutOfDesk` when the one-task
  entry command is absent, then verifies task mode and repository cleanup.
  Existing one-task protocols retain their client-preserving fullscreen path.

The source baseline is AOSP frameworks/base
[`94b4c163b7dfe5ce3607f7bb8456f9573f7de57d`](https://android.googlesource.com/platform/frameworks/base/+/94b4c163b7dfe5ce3607f7bb8456f9573f7de57d/).
Host contract fixtures cover both generations, failure paths and native-resource
release. They do not establish API-37 hidden-API access, SELinux permissions,
OEM behavior or window-transition correctness. Those require an Android 17
device, including cold startup, permission denial/regrant, capture, keyboard
layouts and phone/simulated/wired Desktop tests. Android 14 shared-service
coverage is tracked separately in the validation matrix.

### Native Build Boundary

The APK, native helpers and X11/Wayland graphical runtimes target only
`arm64-v8a`. CI checks the packaged APK for unsupported native ABIs.
Both helper compiler paths in `gradle/native-helpers.gradle` derive their Android
target from the APK's minimum SDK (API 30), not the Desktop minimum.
Shared graphics, X11, Wayland and their native dependencies use that same
floor with the NDK and the Termux toolchain. Compilation alone does not
establish native compatibility.
The phone mouse/uinput helper has Samsung/API 34 device coverage; PTY, Termux
and graphical-runtime workflows still need validation on API 30.

The current APK is not an x86_64 emulator build. Linux CI build
checks do not run an Android emulator or provide another ABI. An Android Studio
test matrix needs matching native artifacts as well as system images.

### Static And Device Checks

Normal `verifyDevelopment` compiles, merges the installable manifest and runs
Lint against the actual API 30 minimum. `RuntimeLayerSdkTest` verifies early
Desktop rejection and independent service retention; file-drag, control-panel
and automation-readiness tests exercise the API 34/35 boundary. These fixtures
do not emulate an older device or its class loader.

App-only display discovery and interactive Termux/X11 launches were checked on
RM11 / API 36 with a system overlay display: new windows and same-display reuse
worked with privileged startup disabled, no Desktop, no HOME lease and no input
routing acquisition. Display removal/recreation invalidated the connection address;
background MCP placement remained unavailable. This is not API 34 device coverage.

On NX809J / API 36 with the Shell service (UID 2000), the MagicDesk windowed
host ran directly and through a portable display. Stopping and resuming output
on the phone retained the same host task, LXTerminal X11 session and window.
After closing System, MagicDesk reused its virtual display and fullscreen Viewer.
These checks do not qualify physical HDMI reconnection or the pre-API 36
TextureView path.

`scripts/audit-android-api.py` can inspect an explicitly requested SDK through
an isolated copy of Lint's Gradle model and merged manifest. Source sets,
dependencies, target SDK and desugaring metadata are retained; the production
manifest and normal Lint partial results are untouched. This diagnostic utility
does not change the supported baseline. Public static analysis does not prove
hidden Binder ABI compatibility, reflective members, dependency/native behavior,
SELinux grants or firmware policy.

Remaining minimum-version and API 34 checks are tracked in the
[independent-service matrix](testing-backlog.md#independent-service-matrix):
cold startup and service loss, Files/content and retained terminals, X11/Wayland,
physical input hotplug, task operations and the complete display lifecycle,
update failure recovery, and early Desktop rejection without HOME or display-policy
changes. Run Desktop regression tests on API 35+ separately.
