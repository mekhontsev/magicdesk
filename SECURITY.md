# Security Policy

## Reporting a Vulnerability

Use GitHub's [private vulnerability report](https://github.com/mekhontsev/magicdesk/security/advisories/new)
to report a suspected security issue in MagicDesk. You can also open the
repository's **Security** tab and choose **Report a vulnerability**.

Do not publish exploit details in public issues, pull requests, Reddit or
Telegram.
When unsure whether a problem is security-sensitive, use the private report.

Include what you have available:

- The exact MagicDesk version or commit and installation source.
- Android version, device and firmware, and the affected feature.
- Reproduction steps or a minimal proof of concept, expected behavior and
  observed behavior.
- The potential impact and any access or permissions needed to reproduce it.
- Relevant logs or a Diagnostics excerpt with private information removed.

For privilege or automation issues, include the selected startup backend,
actual service UID and **Limits > Maximum access** setting, relevant MCP
listener permissions, and whether access is local or over a network. Never
include live bearer tokens, passwords, signing keys
or unrelated personal files. Test only on devices and accounts you own or
have permission to use.

Follow-up discussion should stay in the private report. Please coordinate
public disclosure with the maintainer so users can receive a fix or mitigation.
Response and fix times depend on maintainer availability and the issue; there
is no guaranteed response deadline.

## Supported Versions

Security fixes target the latest stable release and current development code.
Older release lines do not receive separate security backports. Reports about
development builds are welcome; include their complete version or commit.
An older build should not prevent you from reporting a suspected vulnerability.

## Privilege Boundaries

MagicDesk can perform privileged operations through Shizuku or optional direct
root. The Maximum access ceiling limits the working service; it does not revoke
the application's root-manager authorization. Authorized MCP
shell and input access deliberately allow broad device control. Direct LAN
MCP requires a trusted network or protected tunnel. [Remote MCP](docs/remote-mcp.md)
uses a separate pairing, TLS over SSH and its own grants. These permissions are not a
sandbox. See [the README security section](README.md#security) and
[privilege boundaries](docs/privilege-modes.md) for the intended behavior.
Suspected bypasses of authentication, permissions or those boundaries belong
in a private security report.

The optional [external command API](docs/run-command.md) delegates command
execution to Android apps granted MagicDesk's `RUN_COMMAND` permission while
the local opt-in is enabled. It is independent of MCP authorization and disabled
by default. Grant it only to trusted apps: the chosen executor can have shell or
root authority. Launcher exports authorize a retained entry, not arbitrary
commands supplied by its caller.

Shroot runs trusted Linux programs with the selected User or Shell executor's
authority. User retains MagicDesk's app UID; Shell retains its authorized service
UID, including root when explicitly selected. Its guest users, virtual root,
OCI layers and browser-filter support
do not make it a container security boundary. A guest program can reach Android
resources allowed to that executor. See [Shroot boundaries](docs/shroot.md#boundaries).
Only opt trusted programs into the additional MagicDesk command channel.

A [Linux or Native Capsule](docs/capsules.md) is different: Android
assigns the package its own UID and private data. That outer sandbox separates
it from MagicDesk and other packages; it does not isolate programs from one
another inside the same APK. Explicit file and display grants still matter.

When opening [Android apps inside Linux](docs/graphics.md#android-windows-in-linux),
approve a window only in a desktop you trust. Programs in that session can
see its contents and send input to it. Closing the viewer retains the session;
close the individual Linux window to end access to that task. If you allowed
new windows of the app for the session, end the Linux session to revoke that
permission. Moving an existing Android task still requires confirmation.
Sharing the current profile's launcher names, packages and icons with new
Linux desktops is a separate, opt-in setting. Treat exported data as visible
to all programs in the session.

For ordinary crashes, display compatibility and feature requests, use
[GitHub issues](https://github.com/mekhontsev/magicdesk/issues) or
[community support](README.md#community-and-support).
