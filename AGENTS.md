# Repository Instructions

After context compaction or recovery, re-read this file and the applicable
repository instructions before resuming work. Preserve unrelated changes,
including work in parallel sessions. Git history changes, commits, pushes
and PR merges require the user's authorization.

## Working Across Repositories

Use `native/shroot` as the Shroot working checkout. It is an independent Git
repository: read `native/shroot/AGENTS.md` before engine, CLI, library, storage
or native test work, and again after session recovery. Work on its `develop`
branch for engine changes, not a detached HEAD. MagicDesk owns the Android
adapters, capsule packaging and Android integration tests. ShrootKit
owns installer recipes and their host tests in `vendor/shrootkit`.

These projects advance independently. Pin a CI-verified Shroot development
commit for MagicDesk development builds and a verified Shroot release for
numbered releases. Update the ShrootKit test revision separately for recipe qualification.
Publish each selected revision upstream before publishing its MagicDesk pin.

Local builds and tests use the working checkouts; CI uses the recorded commits.
Their changes are hidden from ordinary MagicDesk status and staging. Check
each repository directly. Never update submodules over active development.
Use the [pin workflow](CONTRIBUTING.md#dependency-revisions) to change a pin
without switching the checkout. Verify with the pinned sources in isolation.

## Architecture and Verification

Start with the workflow and the platform contract. Use a second concrete
case to find decisions that should vary independently. Another project's
workflow can justify simplifying our architecture without adding the feature.
Prefer a wider refactor when it removes duplicated policy or unnecessary
constraints. Avoid speculative hooks and extra work on existing fast paths.

When a defect exposes a wrong assumption, check the owning mechanism across
callers, executors, lifecycle transitions and failure paths. Fix the affected
variants together. Test behavior and ownership, including interactions that
separate tests miss. Recheck the original workflow and report coverage gaps.

Before tuning a queue, poll or IPC exchange, ask what the caller can finish
locally with its existing authority. Decide by operation and capability, not
application name. Measure latency, visible results and CPU across helpers
and later operations that might absorb the cost.

Treat a previously passing assertion that now fails as a regression even
inside an already failing test.
Compare good and bad builds on the same host, guest data and executor, isolating
persistent changes. Identify the first bad change or report the verified bounds
and what prevents narrowing them. Explain which coverage missed it.

When testing Linux installation or launch, check prerequisites against the
recipe in `vendor/shrootkit/shrootkit`, not packages added by hand. For
installer changes, run the relevant host tests and exercise the affected
[APK workflow](tests/shroot/recipe-workflows.md#installer-acceptance).
A successful resume does not establish that a clean install works.

## Runtime Contracts

The APK requires Android 11 / API 30; managed Desktop requires Android 15 /
API 35. Do not change either minimum without an explicit decision. Before
changing shared startup or prerequisites, read [Runtime Layers](docs/architecture.md#runtime-layers)
and [Runtime API levels](docs/runtime-api-levels.md).

- MCP, files, content, profiles, shell execution and Termux sessions are shared
  services. Ordinary tool placement and virtual display creation must not
  acquire HOME, provision Desktop, initialize its coordinators or require
  WMShell Desktop. Below API 35 reject Desktop and its self-tests before display
  preparation or HOME changes.
- Use `ToolApplications` and `ToolLaunchTarget` for built-in placement and
  `DisplayOperations` for display resources. Displays, viewers and Desktop
  sessions have independent lifetimes. Closing Desktop does not remove its
  display. Launching an app does not claim input. Desktop acquires input after
  preparation; manual control works without Desktop or its shortcut filter.
- Closing or detaching an ordinary terminal window retains its PTY. A managed
  Termux tmux window releases only its client PTY; tmux owns the server
  session. Guest tmux windows retain their Shroot terminal like other clients.
  Preserve profile boundaries for identities and storage.

### Authority and Linux Integration

Read [privilege boundaries](docs/privilege-modes.md) before changing them.
Prefer app APIs, then the shared privileged service. UID 2000 is its baseline;
root is not required. Shizuku and direct `su` are startup transports. Select
the backend and access ceiling at startup; never switch identity or elevate
implicitly. Keep service prerequisites separate from MCP grants. MCP is an
adapter: expose the whole catalog and fail unavailable operations explicitly
without changing state or disabling other services.

Before changing launch adapters, read [Shroot integration](docs/shroot.md)
and, for Capsules, [Linux and Native Capsules](docs/capsules.md). User and
Shell share one engine and the existing shell, PTY and graphics services.
User execution requires no privileged service. Each launch retains its own
identity and environment. Never load the syscall adapter into ART or make
guest kernel probes prerequisites of unrelated services.

Distinguish the [bundled kernel minimum](docs/shroot.md#requirements) from
the engine checkout's contract in `native/shroot/AGENTS.md`. Remove obsolete
internal APIs, formats and MCP protocols rather than adding unrequested
compatibility layers. This does not relax Android support or Shroot storage
compatibility: preserve installed environments, identities and shared
sources from format 17 through native schema admission, not syscall paths.

### Hosted Graphics

Before changing graphics boundaries read [hosted graphics](docs/graphics.md),
[X11](docs/x11.md), [Wayland](docs/wayland.md) and the X11 embedding contract
in `vendor/magicdesk-x11/docs/embedding.md`.
The chosen executor supplies programs. Protocol runtimes own server and
protocol semantics; `hosted-runtime` owns shared rendering and presentation.
Shell-hosted servers run as the app UID. The authorized command service
enters a prepared chroot; never elevate the renderer.

Android hosts borrow outputs and own placement, clipboard and drag grants.
Closing a whole-desktop viewer retains the session; an individual-client host
requests that client's closure. The shared Linux graphics manager must not
take output, clipboard or density ownership. Keep X11 Java, Binder and JNI
in `x11-runtime`, not upstream modules. Keep Android policy out of `embedded.h`.
[Shell contributions](docs/shell-layout.md) do not replace task-area topology.

## Platform and Window Changes

Read the relevant [architecture](docs/architecture.md), [compatibility](docs/compatibility.md)
and [automation](docs/automation.md) sections for the affected layer. Establish
a focused baseline before changing behavior. For device support, firmware
defects or driver selection, first follow [the contribution rules](CONTRIBUTING.md#adding-platform-support)
and [device support workflow](docs/ai-assisted-device-porting.md), including a
complete current-develop report and exact reproduction. Unrelated shared
changes do not require a device report.

Use one APK. Separate Android release semantics, firmware extensions, SoC
capabilities, display lifecycle and window policy. Follow the
[framework adapter contracts](docs/architecture-framework.md#framework-compatibility-services)
and [display drivers](docs/architecture-displays.md#display-drivers-and-preparation).
Do not introduce model checks, device forks, root requirements, fixed settling
delays or coordinate-based production actions.

Use the typed framework owners, not raw reflection, text task queries or
new periodic observers. Missing observations remain unknown. Prefer events;
use the documented wait, polling and delay mechanisms, never direct sleeps
or monitor waits. Mark bounded callback waits with `EVENT_WAIT` naming the
event and timeout outcome. A timeout does not establish success.

Before changing fullscreen, focus, Alt+Tab, taskbar activation or task-area
ownership, read [fullscreen transitions](docs/fullscreen-transitions.md).
All activation paths use `DesktopTaskController`. Activation and demotion
change only z-order. HOME and freeform tasks stay in the standard workspace;
each fullscreen task keeps its organizer plane throughout fullscreen residency.
Each transaction has one owner. Do not remove a display mid-transition.

## Device Verification

Follow [verification by layer](CONTRIBUTING.md#verification). Run focused
tests and the affected workflows. Never weaken assertions to pass a device.

- Shared tools and automation: exercise their end-to-end paths without Desktop.
- Test callers of unchanged window APIs through their workflows. Changes to
  window management or focus semantics require phone and simulated self-tests
  with zero failures. Shared task-area ownership or display lifecycle changes
  also require a wired self-test.
- Minimum SDK changes: run Lint and build checks at the actual minimum.
  Report missing device coverage. A debug framework override on newer Android
  cannot establish compatibility with an older release.

Run one qualification workload at a time on a phone, including across sessions
and Shroot nesting levels. Never reboot without explicit user confirmation
immediately before the command. After reboot or when Shizuku is unavailable,
use `./scripts/start-shizuku-shell.sh` before privileged testing. Do not
substitute ad hoc commands or restart a healthy service.

Use the configured MCP connection, semantic actions and event-driven waits
when available. Do not duplicate the server or change its endpoint or token
unless reset by the user. ADB is for bootstrap or recovery. Keep the device
awake and unlocked for interactive tests. Follow the exact run ID through
startup, execution and cleanup. Acceptance is not a pass; an observation
timeout does not cancel the test. Never substitute an older report.

Close an active Desktop through production cleanup before installing another
APK. Use the [transfer and update protocol](docs/automation.md#file-transfers-and-updates).
Never repeat an accepted installation because the connection dropped. Resolve
the exact update ID and verify the build and process identity after reconnect.

## Documentation

Document current behavior, limitations, rationale and qualifying evidence.
Keep experiments in run artifacts and fixed-bug history in Git or release
notes. Use current public names in commands, links and examples; refer older
releases to tagged instructions. Document Android packaging, services and
graphics here. Link to Shroot for engine contracts and ShrootKit for recipes.
Keep Android transport adapters and APK contract tests here. Document how to
run them using the public checkout and state any device prerequisites.

## Branches and Releases

Use Linux or Android/Termux build tools, including WSL2 on Windows. Do not
add native Windows jobs. Work on `develop` for everyday changes and PRs.
Separate no-functional-change refactoring from behavior changes in commits
and verification. Preserve common ancestry with ordinary merges; no squashing
or rewriting published history. Merge hotfixes on `main` back into `develop`.

For publication follow [Branches and Releases](CONTRIBUTING.md#branches-and-releases).
A release and the next development cycle are one task:

1. Push the complete candidate to `develop` before merging it into `main`.
   No preliminary develop build is required.
2. Require successful CI on the exact main commit and the relevant device
   checks. Tag that commit to match `magicDeskVersionName`, push and verify
   publication of the exact signed main artifact without rebuilding.
3. Agree on the next version with the user unless already specified. After
   publication merge `main` back into `develop`, run
   `scripts/start-next-version.sh VERSION VERSION_CODE`, commit and push.
   Verify the higher version and versionCode on develop; main stays released.

Do not bump versions for ordinary pushes. Only successful develop pushes
update the rolling `development` prerelease.
