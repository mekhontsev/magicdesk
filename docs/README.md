# Documentation

Start with [setup](getting-started.md) or check the
[Android version and access each feature needs](runtime-api-levels.md#supported-contract).
Managed Desktop is optional for terminals, Linux desktops and Android apps
running inside them.

## Use MagicDesk

| Task | Guide |
| --- | --- |
| Set up the Android desktop | [Prepare and start Desktop](getting-started.md#prepare-and-start-desktop) |
| Files, content, task management and independent tools | [Workstation tools](workstation-tools.md) |
| Consoles, retained sessions and tmux | [Terminal integration](terminal-integration.md) |
| Install Linux, run applications and containers | [Install Linux](getting-started.md#install-linux-with-shroot) and [Shroot in MagicDesk](shroot.md) |
| Run a Linux desktop or individual Linux apps | [Installed distributions](getting-started.md#launch-installed-linux) or [Termux](getting-started.md#open-linux-applications) |
| Open an Android app in a Linux desktop | [Android Apps](getting-started.md#open-android-apps-in-linux) |
| Install a distro as its own Android app; grant folders, web access or automation | [Linux Capsules](linux-applications.md) |
| Compare Shroot, PRoot and native execution | [Shroot benchmarks and measurement scope](https://github.com/mekhontsev/shroot/blob/develop/tests/performance.md) |
| Launch recipes and shortcuts | [Desktop entries](desktop-entries.md) |
| Themes, panels, wallpapers and customization | [Native appearance](appearance.md) |
| Diagnose firmware behavior and report a problem | [Compatibility](compatibility.md) |

## Integrate and Automate

| Interface | Guide |
| --- | --- |
| MCP, CLI, permissions, observations and self-tests | [Automation](automation.md) |
| Android applications invoking User, Shell or Termux commands | [External command API](run-command.md) |
| X11 applications and desktops | [X11](x11.md) |
| Wayland applications, desktops and panels | [Wayland](wayland.md) |
| Shared rendering and GPU boundaries | [Graphics](graphics.md) |
| PipeWire/Pulse clients and Android playback | [Audio](audio.md) |
| Android gamepads in Shroot | [Gamepads](gamepads.md) |
| Linux theme/settings propagation | [Linux appearance](linux-appearance.md) |
| Native and Linux shell surfaces | [Shell layout](shell-layout.md) |

## Develop and Review

Start with [contributing](../CONTRIBUTING.md) and the
[architecture overview](architecture.md). Detailed ownership references:

- [Guardrails](architecture-guardrails.md)
- [Application and shell UI](architecture-applications.md)
- [Automation and diagnostics](architecture-automation.md)
- [Framework and platform adapters](architecture-framework.md)
- [Shared services](architecture-services.md)
- [Displays and sessions](architecture-displays.md)
- [Windows and transitions](architecture-windows.md)

The focused contracts remain authoritative for
[Android API levels](runtime-api-levels.md), [privilege boundaries](privilege-modes.md),
[fullscreen/focus](fullscreen-transitions.md), [window layout](window-layout.md),
and [Shroot native internals](https://github.com/mekhontsev/shroot/blob/develop/architecture.md).
For verification, choose the owner of the behavior:

| What are you testing? | Where to start |
| --- | --- |
| Android tools, displays and managed Desktop | [Device coverage and outstanding checks](testing-backlog.md) |
| Packaged APK, installer, catalog or graphical sessions | [MagicDesk integration tests](../tests/shroot/README.md) and [recipe workflows](../tests/shroot/recipe-workflows.md) |
| Standalone native engine | [Shroot fixture guide](https://github.com/mekhontsev/shroot/blob/develop/tests/README.md) |
| An application on a particular distribution and executor | [Distribution matrix](https://github.com/mekhontsev/shroot/blob/develop/tests/validation-matrix.md) and [supporting receipts](https://github.com/mekhontsev/shroot/blob/develop/tests/distribution-evidence.md) |

## Evidence and Project Policy

- [Device-porting workflow](ai-assisted-device-porting.md)
- [KWin and Weston package adaptation: scope, tests and limits](../tests/shroot/compositor-adaptation.md)
- [Nubia vendor API audit](nubia-vendor-audit.md)
- [Honor windowing API audit](honor-vendor-audit.md)
- [Chrome custom-caption investigation](chrome-custom-caption-investigation.md)
- [Independent XR resolution add-on](xr-resolution-fix.md)
- [Artwork](artwork.md), [licensing](licensing.md),
  [third-party notices](../THIRD_PARTY_NOTICES.md), [security](../SECURITY.md)

Version-specific notes live in [`docs/releases/`](releases/). Maintain the next
version's file on `develop` with concise, implemented changes. CI includes it
from the verified source archive in the rolling prerelease, marked as preliminary;
the same file becomes the numbered release notes. `scripts/start-next-version.sh`
creates the next file without overwriting existing notes. Published notes retain
their historical scope and do not replace the current feature or compatibility
contract.

Keep reproducible fixture instructions, current evidence and the reasons for
safety constraints in their owning guides. Fixed-bug stories, retired mechanisms
and step-by-step experiments belong in Git or run artifacts, not maintained
guides. Remove resolved items from backlogs instead of appending a fix history.
