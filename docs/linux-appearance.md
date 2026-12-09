# Linux Appearance

Individual X11 and Wayland application sessions receive the current Android
light/dark preference without requiring Desktop or privileged access. Android
configuration callbacks update retained sessions; no periodic queries or guest
configuration files are used. **System theme during Desktop** affects this
preference while its temporary system override is active. MagicDesk's independent
shell palette does not override Linux content.

Applications decide whether to honor desktop preferences. A forced application
theme, unsupported toolkit or startup-only setting can take precedence. Whole
Linux desktop sessions keep their own settings manager and receive no appearance
helper. Display density remains a separate contract.

## Application Notifications

On the application session bus, the helper can also serve
`org.freedesktop.Notifications`. Notifications appear in Android; selecting a
button or dismissing the notification reports the action to the originating
helper. Closing that helper removes its notifications. MagicDesk forwards
bounded text and actions, not guest-supplied artwork or markup.

The Settings portal and the notification service claim their D-Bus names
independently. Neither replaces an existing provider. If the Linux environment
takes over either name, the other service remains available. This does not
install an `xdg-open` handler or a status notifier watcher.

## Opening Addresses

The portal name also serves `org.freedesktop.portal.OpenURI.OpenURI` (interface
version 1, without `OpenFile` or `OpenDirectory`). It accepts `http` and `https`
addresses that have a host and no user information, and `mailto` addresses, up
to 8192 bytes. Other addresses, including `file`, fail with
`org.freedesktop.portal.Error.NotAllowed` and do not reach Android.

The method returns a request object named from the caller and its
`handle_token`, as the portal specification describes. Its `Response` reports
Android's dispatch result, not the delivery of the address to MagicDesk:

- 0 when Android dispatched the address to a handler; the handler need not have
  finished loading it.
- 2 when MagicDesk declined it or Android could not dispatch it: the session has
  no visible window, more than three addresses arrived together (then one every
  two seconds), MagicDesk rejected the address on its own validation, or Android
  reported a failure.
- 2 when the session, its server or the helper's host connection ends first.

`Request.Close` from the caller suppresses the `Response`; it cannot recall an
address Android already received. At most 16 requests wait for a result at
once. Further requests, and requests made while the Android endpoint cannot
receive them, fail with `org.freedesktop.portal.Error.Failed`. The parent
window argument is ignored; Android places the handler on the display of the
session's focused or most recent window.

GTK3 must have the named theme installed in its Linux environment. Termux supplies
`Adwaita-dark` through `gnome-themes-extra`; without it, GTK3 can report the dark
theme name while falling back to light styling. MagicDesk does not install themes
or modify the user's GTK configuration.

## Application Tray

On an individual application's session bus, the helper can own
`org.kde.StatusNotifierWatcher`. An existing watcher keeps its name. The
Desktop tray next to Quick Controls shows application icons, sends activation
to their owner and displays their D-Bus menus. Losing a notification service
does not remove tray icons. Losing an item, its helper, or its session does.
An application with a live tray icon can close its last window without ending
the session. Whole-desktop sessions continue to use their own tray.

The theme chooses the order and placement of system indicators. A context
click or long press moves a system or Linux indicator into the overflow; the
overflow menu can show it again. Passive Linux icons start in the overflow.

## Protocols

- X11 publishes `Net/ThemeName` (`Adwaita` or `Adwaita-dark`) together with its
  existing density settings in one bounded XSettings property. If a Linux
  settings manager takes the selection, MagicDesk does not reclaim it.
- Both protocols can use `org.freedesktop.portal.Settings` at
  `/org/freedesktop/portal/desktop`. The read-only provider implements `ReadAll`,
  `ReadOne`, legacy `Read` and `SettingChanged`; `org.freedesktop.appearance`
  exposes `color-scheme` (0 unspecified, 1 dark, 2 light).
- GTK compatibility settings include `org.gnome.desktop.interface/gtk-theme`
  and `text-scaling-factor`. The latter is 1; surface/output density is applied
  separately. Portal-aware clients, including libadwaita, can follow the
  preference without toolkit environment overrides.

MagicDesk does not force `GTK_USE_PORTAL`: it also redirects file choosers and
other services that this provider does not implement. GTK3 on
Wayland therefore retains its normal settings backend unless the user has
explicitly configured portal use. GTK3 on X11 follows XSettings directly.

An existing `org.freedesktop.portal.Desktop` owner is never replaced. The helper
does not queue for its name and yields if a replacement takes ownership.
Unsupported portal methods/properties fail immediately; the helper is not a
file chooser, permission broker or implementation of every desktop portal.

## Ownership

`LinuxAppearance` observes Android configuration for an application session.
`LinuxAppearanceLaunch` supplies a private authenticated preference endpoint;
`HostedAppearanceBridge` publishes changed values in the executor's namespace.
X11 and Wayland server adapters forward preferences without owning Android
configuration, changing client privilege or involving frame presentation.
For a Shell client, the selected executor accepts the Unix connection and
passes its descriptor to the graphical server. The server verifies the same
session token as for a direct connection. Neither the renderer nor the client
changes identity to connect.
They relay OpenURI requests to the retaining session and its results back to the
originating helper. `LinuxAddressRequests` validates each address again and
dispatches it through `AndroidDesktopActionDispatcher`.

`libmagicdesk_linux_settings.so` is a static executable, invoked by the selected
client executor. Its worker uses libdbus on the client's session bus and ends on
endpoint closure, bus disconnection or loss of its last service name. Socket writes
and startup admission are bounded; application launch continues without the
provider if admission fails. Without a bus address, the wrapper uses an already
installed `dbus-run-session`; if that command is unavailable, it launches the
application without a portal. No D-Bus daemon is bundled in the APK.

The same executable has a separate automation mode for
[AT-SPI2 and typed D-Bus](automation.md#linux-scope). Appearance ownership does
not grant automation access, and a whole-desktop session can use automation
without receiving this appearance provider.

PRoot application recipes bind the helper at `/tmp/magicdesk-linux-settings` and
forward `MAGICDESK_APPEARANCE_SOCKET` and `MAGICDESK_APPEARANCE_TOKEN` before
invoking it inside the guest's session bus. Prepared chroot entry scripts follow
the same contract; see [chroot-entry.sh](../scripts/examples/chroot-entry.sh).
Neither adapter owns or installs the Linux environment. A namespace or SELinux
policy that prevents reaching the endpoint disables the optional portal, not
the display server. Credentials are removed from the launched application's
environment.

## Build And Checks

To check the Android round trip from a visible Linux application, run
`python native/linux-settings/test_device.py --session <linux-session-id> --open-uri <url>`.
This opens the supplied URL on Android and verifies the portal response on the
originating session bus. It does not require a managed Desktop.

`native/linux-settings/CMakeLists.txt` downloads the pinned, hash-verified dbus
1.16.2 source and builds client-library support using Meson. `message_bus`
and `tools` are explicitly disabled; libdbus is statically linked into our helper.
A build-only patch skips unused upstream test fixtures in this configuration.
Library sources are unchanged.
Gradle packages that exact executable and `assets/licenses/dbus`, not the whole
dependency prefix. The build uses the Android minimum API and requires `patch` and Meson
(the same `magicDeskMeson` override as the Wayland build).

`python3 native/linux-settings/test_portal.py` exercises the built helper against
an installed test-only session bus: typed replies, namespace filtering, live
changes, OpenURI responses for host-accepted, host-declined, unanswered, closed
and refused requests, unavailable portal interfaces, existing-provider priority,
missing-bus fallback and exclusion of daemon/tool build targets. Override
`MAGICDESK_SETTINGS_HELPER` to select the helper built by Gradle. The test requires
`gdbus`, `dbus-run-session`, and Python GObject bindings on the test host.
It checks tray registration, activation, menu commands, removal and watcher
handover. With `kwalletmanager5`, `kwriteconfig6` and `dbus-monitor` installed,
it also selects a real KDE application's menu command on a private test bus.
These tools are not APK dependencies.
