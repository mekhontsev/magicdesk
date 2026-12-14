# Repository Instructions

Re-read this file after context compaction or session recovery before continuing
repository work. Preserve unrelated uncommitted changes; Git history changes
require the user's authorization.

## Working Across Repositories

Use `native/shroot` as the Shroot working checkout. It is an independent Git
repository: read `native/shroot/AGENTS.md` before engine, CLI, library, storage
or native test work, and again after session recovery. Work on its `develop`
branch for engine changes, not a detached HEAD. MagicDesk owns the Android
adapters, Linux Capsule packaging and Android integration tests. ShrootKit
owns installer recipes and their host tests in `vendor/shrootkit`.

These projects advance independently. A push to one is not a reason to change
the others. Integrate a verified Shroot release when MagicDesk needs it;
update the ShrootKit test revision separately for recipe qualification.
Publish each selected revision upstream before publishing its MagicDesk pin.

Local builds and tests use the working checkouts; CI uses the recorded commits.
Their changes are hidden from ordinary MagicDesk status and staging. Check
each repository directly. Never update submodules over active development.
Use the [pin workflow](CONTRIBUTING.md#dependency-revisions) to change a pin
without switching the checkout. Verify with the pinned sources in isolation.

## Architectural Decisions

Start with what users do and what the platform provides, not a proposed patch.
Use workflows from other projects to test our assumptions, not as a feature
checklist. Even a workflow no user has requested can reveal two decisions
that should vary independently. Try a second concrete case: can the same
mechanisms be combined differently without reimplementing either?

If the code imposes one workflow's rule on all others, refactor where that
rule belongs. Explain why the new design is preferable even if we never ship
the feature that suggested it. Prefer a broad refactor to a local workaround
when it leaves a simpler design. If the design already fits, leave it alone;
do not add unused hooks or extra work to an existing path.

Use tests to protect behavior, ownership guarantees and performance, not an
incidental division into classes or files. Verify the affected workflows and
preserve their fast paths.

## Defect Follow-Through

When fixing a defect, audit analogous paths across the owning mechanism and its
callers, not only nearby code. Check other entry points, executors, lifecycle
stages and failure paths that share the same assumption. Fix affected variants
through their shared owner where appropriate, and add focused regression tests.
Do not treat the original reproduction passing as proof that related paths are
correct; report any applicable paths that remain unverified.

Treat a formerly passing assertion in any distribution matrix or unit test as
a regression, even when a different stage already failed. Compare the same
assertion on good and bad builds with the same guest data, executor and host;
keep changes to persistent data separate from runtime changes. Identify the first bad change,
or report the verified bounds and what prevents narrowing them. Explain which
coverage missed it; passing unit tests do not replace the failed workload.

After each distribution matrix run, check the result against that distribution's
recipe in `vendor/shrootkit/shrootkit`. Check that product prerequisites come
from the recipe rather than incidental lab setup. Run the installer tests and
exercise the relevant install or resume path; an installed-store or resume
check does not establish that a clean install works.

## Performance Work

Trace work back to the operation that produced it. Before tuning a queue,
poll or IPC round trip, ask whether the caller can finish locally with the
state and authority it already has. Delegate only the part that needs another
owner. Apply the rule by operation and capability, not by application name.
Measure the complete workload, including its helpers: reducing one thread's
CPU by moving work elsewhere is not a win. Check latency and user-visible
results as well as CPU.

## Documentation

Keep maintained Markdown focused on current behavior, ownership, limitations,
instructions and qualifying test evidence. Do not accumulate fixed-bug stories,
retired implementation descriptions or step-by-step experiment history; Git
and run artifacts retain those details. Keep the rationale for current safety
constraints. Release notes are the dedicated place for version-specific changes.

Use current public names in documentation. When renaming a tool, check commands,
download links and examples; refer readers of older releases to their tagged
instructions rather than repeating retired commands.

Document APK packaging, Android services and graphical integration here. Link
to ShrootKit for installer recipes and Shroot for standalone commands, kernel contracts
and engine qualification. Keep recipe-specific fixture payloads beside their
MagicDesk drivers; sharing an executor does not make a fixture an engine test.

## Branch Workflow

Use two permanent branches: `develop` for daily work and external pull requests,
and `main` for verified release-ready code. No per-task branch is required.
Preserve shared ancestry with ordinary merges between these branches; do not
squash or rebase their published history. A hotfix on `main` must be merged back
into `develop`. Keep NFC refactoring separate from behavior changes in commits
and verification. Creating commits, publishing changes and merging PRs still
require the user's authorization.

CI verifies both branches and PRs targeting either one. Only successful pushes
to `develop` update the rolling `development` prerelease; that tag is not a
branch. `main` requires the Linux `build` check for ordinary
contributors; administrators may merge release commits before CI, but publication
always requires successful checks on the exact main commit. `develop`
accepts direct commits; failed CI prevents publication, not further fixes.

Supported build hosts are Linux and Android/Termux. Windows users build inside
WSL2 using Linux tools; do not add native Windows build jobs or prerequisites.

## Device Support Work

The MagicDesk APK targets Android 14 / API 34 and newer. Managed Desktop
requires Android 15 / API 35 and newer. Preserve both paths: newer Desktop
APIs must not become startup requirements for automation or independent tools.
Do not add support below API 34 or change either minimum without an explicit
decision. Build configuration is the installability contract; a successful
build is not proof of compatibility with an untested Android release.

## Runtime Layers

Before changing shared startup or service prerequisites, read the Runtime
Layers section of `docs/architecture.md` and `docs/runtime-api-levels.md`.
MCP, files, content, profiles, shell execution and Termux sessions are shared
services, not Desktop-owned features. Ordinary built-in Activity placement and
virtual-display creation must not acquire HOME, provision Desktop, initialize
its task/session coordinators, or require a WMShell Desktop backend.
Display input is a shared, explicitly acquired service. Opening an application
does not claim input. Desktop acquires it after preparation; manual selection
can control another display without Desktop or its shortcut filter.

Use `ToolApplications` and `ToolLaunchTarget` for built-in placement and
`DisplayOperations` for display resources. A display, its viewer and a Desktop
session have independent lifetimes. Close Desktop does not implicitly remove
its display. Closing or detaching an ordinary terminal window retains its PTY.
An explicitly managed tmux window releases only its client PTY; tmux owns the
server session and programs. MCP is an authorized adapter to these services, not their owner.
Keep profile-scoped application identities and storage boundaries intact.

App-side Shroot launch adapters use the existing shell, PTY and graphics services.
User (MagicDesk app UID) and Shell are first-class executors of the same
Shroot engine. Adapt to each executor's host capabilities through shared owners,
preserving native fast paths where available. User execution must not require
the privileged service.
Read `docs/shroot.md` before changing that boundary and `docs/linux-applications.md`
for Linux Capsule integration. Never load the Shroot
syscall adapter into ART or make its kernel capabilities a shared-startup
requirement. Each launch retains its selected identity and environment;
there is no global current distribution or implicit privilege switch.

The [bundled runtime's kernel minimum](docs/shroot.md#requirements) is
independent of APK and Desktop Android API levels. For engine development, use the minimum in
`native/shroot/AGENTS.md`. Record every dependency newer than that minimum (including
flags, ioctl commands and required semantics) in
`native/shroot/kernel-compatibility.md`, with its owner, fallback or
explicit failure, and coverage. Do not silently raise that minimum. Kernel
version and available NDK headers do not prove capability or firmware permission;
guest-only probes must leave other MagicDesk services independent.

Embedded X11 and Wayland are shared services. An explicitly selected User, Shell
or Termux executor supplies programs; protocol runtimes own the X server or Wayland
compositor, while `hosted-runtime` owns shared graphics and frame presentation.
Shell-hosted display servers run as MagicDesk's app UID; a prepared chroot is entered
by the already-authorized command service, never by elevating the renderer.
MagicDesk's `x11-runtime` owns all X11 Java, Binder and JNI adapters; do not import
upstream Java, AIDL, Android stubs or Gradle modules. The native `embedded.h`
contract must not know Java classes, packages, authorization or Activity policy.
Android hosts borrow outputs; whole-desktop viewer closure retains the session, whereas an
individual-client host requests that client's closure. Keep clipboard, drag URI
grants and Android placement in the host, not the native renderer. Read
`docs/x11.md`, `docs/wayland.md`, `docs/graphics.md` and the X11 fork's
`docs/embedding.md` before changing this boundary.
`HostedSurfaceView` and `HostedContentExchange` are Android adapters: keep X11
button codes, target names, window IDs and XDND in their X11 backends, and
Wayland seat/data-device semantics in their Wayland adapters. The common Linux
graphics manager must not acquire viewer outputs, clipboard ownership or density
ownership. Shell contributions and dependent windows use the shared model in
`docs/shell-layout.md`; they do not replace Android task-area topology.

Do not retain obsolete internal APIs, persisted-data formats or MCP protocols
solely for backward compatibility unless explicitly requested. Remove replaced
paths instead of adding migration layers; this does not relax the supported
Android release boundaries.

Shroot persistent storage is an explicit exception starting with format 17.
Preserve installed environments, identities and shared sources across subsequent
updates through the native schema-admission owner. Formats 14-16 remain unsupported.
Do not bump the storage family or image import identity for runtime tuning,
rebuildable indexes or metadata revisions; keep upgrades out of syscall paths.

`RuntimeCapabilities` owns service prerequisites, separately from MCP client
grants. Keep the full MCP tool catalog discoverable; unavailable operations
must fail explicitly without disabling independent services or changing system
state. On API 34, reject Desktop and its self-tests before display preparation
or HOME changes. Prefer ordinary app APIs when sufficient; use the shared
privileged service otherwise. UID 2000 is the baseline identity for that
privileged service, not a requirement for User execution. Shizuku and direct
`su` are startup transports, not alternative feature implementations. Keep
backend selection and the independent RuntimeLimits access ceiling at startup; never
silently elevate or switch identity for an individual operation. Root is not
a product requirement. Read `docs/privilege-modes.md` before changing that boundary.

## Platform Changes

Before changing platform, display, window, input, launcher, or cleanup behavior,
read `CONTRIBUTING.md`, `docs/ai-assisted-device-porting.md`, and the relevant
sections of `docs/architecture.md`, `docs/compatibility.md`, and
`docs/automation.md`.

Establish a current-`develop` baseline from a complete compatibility report and an
exact reproduction before editing. Classify the owning boundary first. Keep one
APK and one codebase: prefer shared Android behavior and runtime capabilities;
isolate genuine firmware behavior in a focused `PlatformExtension`, SoC
behavior in `SocDisplayModeBackend`, display lifecycle in the existing four
drivers, and window policy in the existing transition gateway. Do not add model
checks, fixed runtime delays, coordinate-based production actions, root
requirements, or device-specific forks.

Keep Android-release differences in `FrameworkRuntime` and its focused
adapters. `FrameworkWindowingApi` is the only owner of hidden
`WindowContainerTransaction` primitives; `FrameworkWindowingCompat` owns
release-dependent semantics and polyfills; `HiddenTaskApi` owns raw task
members; `FrameworkTaskSnapshotSource` publishes typed Binder snapshots; and
`FrameworkInputWindowObservationSource` owns SurfaceFlinger input-window
commit events, while `FrameworkInputSnapshotSource` owns one-shot
InputDispatcher snapshots. Callers must
not reflect these APIs, pass raw framework member names, or introduce text task
queries themselves. An unavailable framework observation remains unknown; do
not synthesize a value that can be mistaken for an application request. Use
the debug-only
`MAGICDESK_FRAMEWORK_OVERRIDE` profile to exercise older semantics on a newer
device. Framework task observation belongs to
`FrameworkTaskObservationSource`; policy consumers may reuse its typed
snapshots but must not add another periodic task query.

Every wait must identify its mechanism and reason. State polling belongs in
`BoundedStateAwaiter`, event-driven monitor waits in `EventDrivenWaits`, and
intentional protocol/backoff/gesture delays in `RuntimeDelays`. Do not call
`Thread.sleep`, `SystemClock.sleep`, or `Object.wait` directly. Prefer an
existing callback or observer; the 150 ms framework task snapshot is the one
documented active-session fallback, not a general polling interval.
Mark bounded event/callback waits with an `EVENT_WAIT` comment naming the event
and timeout outcome. A timeout is a failure/cancellation bound, not a settling
delay or evidence that the awaited state was reached.

Use semantic MCP actions and event-driven waits when available. Interactive
self-tests require an awake, unlocked device and must retain production paths
and assertions. Do not weaken a test to make a device pass. Close an active
desktop through its production cleanup path before installing another APK.

## Local Device Automation

Run one qualification test at a time on the same phone, including across
Shroot nesting levels. Concurrent runs compete for CPU and I/O and can
invalidate timeouts and benchmark measurements.

Never reboot the phone without asking the user and receiving explicit
confirmation immediately before the reboot command. An earlier discussion or
agreement that a reboot may be needed later does not count as confirmation.

After a phone reboot, start Shizuku with
`./scripts/start-shizuku-shell.sh` before privileged testing. This is the
canonical launcher: it starts the service as UID 2000 in the adb-shell SELinux
domain with the verified supplementary groups. Run it only after a reboot or
when Shizuku is unavailable; do not replace it with ad hoc `su` or `adb`
commands or restart a healthy service.

The MagicDesk MCP connection is already configured in `~/.codex/config.toml`.
Do not add a duplicate server or replace its endpoint or token unless the user
has reset the MCP token or application data. The server lives in the MagicDesk
process. After a reboot, open MagicDesk once from its launcher; the process
exposes MCP even before Shizuku becomes ready and promotes the same runtime
after Shizuku starts. If MCP tools are absent, first search the complete tool
catalog for the deferred `mcp__magicdesk__` tools; they may be omitted from the
short tool declaration shown in the session. If the complete catalog contains
them, MCP is available immediately: call those tools directly. If that search
is empty, verify that MagicDesk is open and **Local MCP automation server**
remains enabled, then ask the user to run `/mcp reload` when the current Codex
client supports it. Slash commands are user-side TUI actions and cannot be
invoked by the agent. After the user confirms the reload, search the catalog
again. Request one `resume` only when live reload is unavailable or the
refreshed catalog still omits MagicDesk. Reopening MagicDesk after an APK
reinstall reuses the existing MCP configuration.

For remote devices, use the configured MCP connection directly when available;
ADB is a bootstrap/recovery transport, not a requirement for normal automation.
Use the existing upload/download and APK-update protocol. Never repeat an
accepted installation merely because its connection dropped; resolve its exact
update ID and verify the returned build and process identity after reconnect.

An accepted self-test request is not a started or passed test. Observe its exact
run ID through startup, execution and cleanup; an observation-wait timeout does
not cancel the run. Never substitute a previous saved report for the current run.

## Fullscreen and Focus Work

Before changing fullscreen, task focus, Alt+Tab, taskbar activation, or task
display-area ownership, read `docs/fullscreen-transitions.md`. Taskbar,
Alt+Tab, overview, and MCP focus must continue through the same
`DesktopTaskController` gateway. Activation and demotion change only z-order;
they never hide, minimize, reparent, resize, or change an application's
windowing mode.

Use the same ownership model on every target. The HOME host and freeform tasks
remain in Android's standard root workspace; every fullscreen task retains one
stable organizer plane for its complete fullscreen residency. Every shell
transaction has one explicit owner, and steady-state focus only reorders the
existing hierarchy. Do not reintroduce a session-wide application task area or
remove an owned desktop display until its transitions are quiescent. Low-level
transition boundaries and rejected approaches are documented in
`docs/fullscreen-transitions.md`.

Before completing such a change, run the focused unit tests and the simulated
and phone desktop self-tests. Changes to shared task-area ownership or display
lifecycle also require the wired self-test. Required self-tests must retain
zero failures; never weaken their assertions to accommodate an implementation
change.

Changes confined to shared tools or automation require focused unit tests and
their own end-to-end workflows without Desktop. Desktop self-tests do not verify
that isolation and cannot run on API 34. For a minimum-SDK change, run Lint and
build checks at the actual minimum and report any missing device coverage;
masking Android 15 semantics on a newer phone does not emulate Android 14.

## Releases

When the user asks to publish a MagicDesk release, treat the release tag and
the next development cycle as one task.

1. Commit all release preparation on `develop` and push it to `origin/develop`
   before advancing `main`. Merge that published state into `main` without squashing. Verify the resulting
   `main` commit in CI and run the required device checks. Do not require a
   preliminary develop build for the release; main CI builds the final signed APK.
2. Verify that the tag matches `magicDeskVersionName` in `gradle.properties`,
   then tag that `main` commit, push, and verify the signed GitHub release.
   Publish the exact verified main artifact without rebuilding it.
3. Choose the next development version with the user if it was not already
   specified.
4. Merge `main` back into `develop`, run
   `scripts/start-next-version.sh VERSION VERSION_CODE` on `develop`, commit
   the version change, and push it. This starts the next develop build only
   after release publication.

`main` retains the released version. Do not report the release task complete
until `develop` has the next version and a higher versionCode. Do not increment
the version for ordinary pushes; CI adds a unique development-build suffix
automatically.
