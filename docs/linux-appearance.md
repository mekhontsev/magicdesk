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

GTK3 must have the named theme installed in its Linux environment. Termux supplies
`Adwaita-dark` through `gnome-themes-extra`; without it, GTK3 can report the dark
theme name while falling back to light styling. MagicDesk does not install themes
or modify the user's GTK configuration.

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

## Opening Addresses In Android

The same provider implements `org.freedesktop.portal.OpenURI.OpenURI` (version 3)
for `http`, `https` and `mailto` addresses. It returns a portal request handle,
emits a successful `Response` once the host has accepted the address, and
refuses files and other schemes with `NotAllowed`; local files stay in the Linux
session. When its provider is active and the session has a private
`XDG_RUNTIME_DIR`, the helper also creates a session-private `magicdesk-open`
command, a hidden `x-scheme-handler` desktop entry and `mimeinfo.cache` in a
directory appended to `XDG_DATA_DIRS`, and sets `BROWSER` if it is unset. GIO,
KIO, `xdg-open` and `$BROWSER` users therefore reach Android only when the Linux
environment has no handler or default of its own. The worker removes these files
when it ends.

Addresses travel as length-prefixed frames on the authenticated preference
connection to the X11 or Wayland server, which forwards them to its retaining
host (`IX11Owner` or `IWaylandEvents`). `LinuxAddressRequests` validates each
address again, opens it with `ACTION_VIEW` and `CATEGORY_BROWSABLE` on the
display of the session's focused or latest window through the shared Android
action dispatcher, and bounds bursts to three requests and then one every two
seconds. A session with no live window cannot open Activities.

## Notifications

The same worker serves `org.freedesktop.Notifications` (specification 1.2) at
`/org/freedesktop/Notifications` when the session bus has no notification server.
It neither queues for an existing owner nor reclaims the name from a later
server. It advertises `actions`, `body` and `persistence`: bodies are plain text,
and markup, images, sounds and `ActivationToken` are not implemented. Guest icon
names and files stay in the guest. At most three buttons are kept; the `default`
action is the notification itself. Text is truncated at UTF-8 boundaries to
128 bytes of application name, 1 KiB of summary and 4 KiB of body.

Notifications travel on the same authenticated connection as addresses. The
helper forwards `Notify` and `CloseNotification` and emits `ActionInvoked` and
`NotificationClosed` for the events the host returns. The X11 or Wayland server
forwards notifications through `IX11Owner` or `IWaylandEvents` and returns events
through `IX11Server` or `IWaylandServer`; the host validates every notification
again.

`LinuxNotifications` presents them as ordinary Android notifications from
MagicDesk on the **Linux app notifications** channel, or its silent channel
for low urgency and `suppress-sound`, labelled with the Linux application name
and the recipe's icon. The Desktop notification center groups each Linux application
separately. Choosing the notification or a button opens
`LinuxNotificationActivity`. It reports the action, closes the notification
unless it is resident, and focuses the session's focused or latest window. On a
Desktop workspace it uses the Desktop task gateway; elsewhere it moves
MagicDesk's own task forward. Dismissal reports reason 2. A positive
`expire_timeout` closes the notification with reason 1; others stay until they
are dismissed or withdrawn.

`LinuxNotificationBook` keeps at most eight notifications per session and 24
overall, expiring the oldest with reason 1. Android posts are spaced 300 ms
apart and replacements coalesce, because Android drops an application's
updates above its enqueue rate. When a helper or session ends, its notifications
disappear without a closure signal. Notifications from an earlier MagicDesk
process are removed when the next one is shown and cannot reach a new session.

## Tray Icons

The same worker hosts the StatusNotifierItem protocol on the application's session
bus: it owns `org.kde.StatusNotifierWatcher` at `/StatusNotifierWatcher` (with
`RegisterStatusNotifierItem`, `RegisterStatusNotifierHost`, the item and host
properties and their signals) and acts as the session's only host. It neither
queues for an existing watcher nor reclaims the name; an application session whose
Linux environment already runs a watcher keeps its own tray. Items register by bus
name or object path; at most 16 per helper are kept, and an item disappears when its
owner leaves the bus.

The helper reads each item's `Id`, `Title`, `Status`, `ToolTip`, `ItemIsMenu` and
`Menu`, and its icon: the smallest `IconPixmap` of at least 32 pixels (else the
largest), reduced to at most 64 pixels square, otherwise a PNG of at most 48 KiB
found by `IconName` in `IconThemePath`, the user's and `XDG_DATA_DIRS` icon themes
(hicolor, Adwaita, breeze) or `pixmaps`. While the status is `NeedsAttention`, the
attention pixmap or name replaces them when the item provides one. SVG-only icons
and legacy XEmbed tray icons are not supported; an item without a usable image shows
its recipe's artwork or a generic symbol. Its `com.canonical.dbusmenu` menu is read
with `GetLayout` when the item registers and after `LayoutUpdated` or
`ItemsPropertiesUpdated`, keeping visible entries up to three levels deep, 96
entries and 128 bytes per label, with mnemonics removed. Property changes are
coalesced into one `GetAll` in flight per item, and unchanged reports are not sent.

Items and menus travel on the same authenticated connection as notifications, are
forwarded through `IX11Owner` or `IWaylandEvents`, and are validated again by the
host (`HostedTrayItem`, `HostedTrayMenu`). `LinuxTray` lists at most 16 icons per
session and 32 overall in the Desktop tray, before Android's indicators; a
`Passive` item starts among hidden icons, and the user's choice to hide or show an
icon is kept by application and item `Id`. A click calls `Activate`, or opens the
menu of an item that is only a menu; a middle click calls `SecondaryActivate` and
the wheel calls `Scroll`. Right-click shows the application's last reported menu,
with checks, radio items, separators and submenus, after sending `AboutToShow`;
choosing an entry sends its `clicked` event. Monochrome images are treated as
symbolic icons and take the tray's text color; others keep their colors. When a
helper or session ends, its icons disappear. Whole-desktop sessions have no
helper, so their own panels keep their tray icons.

An application session's tray icons count as its presence, as an application that
runs in the tray does on Linux desktops: the first icon ends the session's
deadline for opening a window, and a session whose launch command has completed
ends when its last window and its last icon are both gone. Choosing **Quit** in
the icon's menu therefore ends the session once the application has exited.

## Ownership

`LinuxAppearance` observes Android configuration for an application session.
`LinuxAppearanceLaunch` supplies a private authenticated preference endpoint;
`HostedAppearanceBridge` publishes changed values in the executor's namespace
and carries the helpers' requests, notification events and tray actions. X11 and
Wayland server adapters forward them without owning Android configuration,
notifications or tray icons, changing client privilege or involving frame
presentation.

`libmagicdesk_linux_settings.so` is a static executable, invoked by the selected
client executor. Its worker uses libdbus on the client's session bus and ends on
endpoint closure, bus disconnection or loss of provider ownership. Its services share
one connection that accepts messages of up to 8 MiB, such as tray pixmaps and
notification images; libdbus disconnects on a larger message, which ends the worker. Socket writes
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
invoking it inside the guest's session bus. Shroot application launches forward
the same two values with the read-only helper directory at `/tmp/magicdesk-helpers`;
the guest session runs the helper after automation, inside its own
`dbus-run-session`. Whole-desktop Shroot sessions omit the helper, and an empty
endpoint launches the command directly. Prepared chroot entry scripts follow
the same contract; see [chroot-entry.sh](../scripts/examples/chroot-entry.sh).
Neither adapter owns or installs the Linux environment. A namespace or SELinux
policy that prevents reaching the endpoint disables the optional portal, not
the display server. Credentials are removed from the launched application's
environment.

## Build And Checks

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
changes, address forwarding and refusal, notification forwarding, replacement,
truncation, actions and closures, the session-private handlers,
unavailable portal interfaces, existing-provider priority, missing-bus and
empty-endpoint fallback, a StatusNotifierItem with a dbusmenu (registration,
pixmap choice, menu flattening, every host action, menu events, property and layout
updates, removal and malformed actions), messages above 256 KiB, and exclusion of
daemon/tool build targets. Override `MAGICDESK_SETTINGS_HELPER` to select the helper
built by Gradle. The test requires `gdbus`, `dbus-run-session` and PyGObject on the
test host; these are not APK dependencies. An ARM64 Linux host or container can run
the static helper directly.
