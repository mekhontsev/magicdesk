# Shell Layout

- [Ownership](#ownership)
- [Model](#model)
- [Reservations](#reservations)
- [Android Adapter](#android-adapter)
- [Application-Relative Surfaces](#application-relative-surfaces)
- [Protocol Adapters](#protocol-adapters)
- [Workspace Tasks](#workspace-tasks)
- [Verification](#verification)

## Ownership

`ShellLayout` is a protocol-neutral geometry owner for one Desktop workspace or
one nested graphical desktop. It has no Android, Binder, X11 or wlroots dependency.
The owner submits a complete committed set of surface intents and viewport bounds;
readers receive an immutable snapshot. Equal commits reuse that snapshot. Layout
runs on geometry/state changes, not on rendering, pointer motion or a polling timer.

A `ShellLayoutScope` defines the coordinate and lifetime scope. Its bindings own
complete surface sets, namespace client-local identities and release only their
own reservations. Viewport and owner-state changes can commit atomically. Scope
release revokes all bindings; delayed commits through a revoked owner are rejected.
Notifications are event-driven and do not deliver superseded snapshots after a
reentrant owner release. Surface IDs are not Android task IDs or persistent
display identities. A nested
Linux desktop must have its own layout: its panels cannot reserve space on the
Android desktop containing its viewer. Output attachment does not merge scopes.
The adapter converts its protocol coordinates and density into the scope's units
before committing them. The Android Desktop scope uses display pixels, including
the density-resolved sizes of its Views. All rectangles and edge intervals are
half-open.

The surface owner submits `mapped=false` on unmap and omits destroyed/disconnected
surfaces. Unmapped clients still receive resolved geometry for configuration, but
have no input or reservations. Releasing a scope clears all of its reservations.
Pending wire-protocol state and configure acknowledgements stay in the protocol
adapter; they are not additional mutable fields shared with layout readers.

## Model

`ShellSurface` describes identity, mapping, semantic layer, keyboard intent,
placement, paint extension, input bounds and edge reservations. Placement includes
anchors, requested size, margins and one of four reference frames:

- `OUTPUT`: the complete output rectangle;
- `CONTENT`: the stable viewport after system insets;
- `AVAILABLE`: space remaining after window reservations.
- `PANEL`: space remaining after window and shell-only reservations.

Zero size requests stretch between opposite anchors. Fixed size requests align
with one anchor or center between opposite anchors; only applicable margins affect
placement. This layout policy constrains geometry to the chosen reference frame.
It is not a complete implementation of any wire protocol's configure semantics.

Resolved content, painted and interactive bounds are separate. For example, phone
taskbar controls stay above navigation while their painted/input window continues
through that inset. Layer and keyboard intent are metadata, not grants: Android
host/focus policy decides what it can present. A theme cannot acquire exclusive
input or create a privileged Android layer by choosing an enum value.

## Reservations

`ShellReservation` preserves two distinct meanings:

- An absolute output-edge distance with a partial interval. Overlapping absolute
  reservations form a union; their depths are not added.
- A placement-relative exclusive zone including its edge margin. Panels placed
  against `AVAILABLE` or `PANEL` can stack; panels against `CONTENT` can overlap.

Mapped reserving surfaces are arranged first, then other surfaces. Higher
semantic layers take layout precedence; ties retain the owner's commit order.
Absolute regions are collected before arrangement, independently of that order.
This is layout policy, not a command to reorder Android tasks or scene nodes.

Snapshots retain each precise exclusion, its owning surface and edge. Existing
window consumers receive a conservative rectangular `workArea`, bounded to at
least one pixel even when reservations exhaust it. Region-aware consumers can use
the exclusions rather than pretending every partial strut occupies the whole edge.
`panelArea` additionally avoids shell-only reservations: an auto-hiding taskbar
does not reduce maximized windows, but Start and shell panels still avoid it.

## Android Adapter

`DesktopViewport` reads stable system-bar geometry. Native
[appearance](appearance.md) declares one to four `ShellPanel` values with stable
IDs, any output edge and unique non-spacer components. `PanelGeometry` resolves
density-independent length, alignment, thickness and gaps; zero thickness uses
the runtime's automatic measurement.

`DesktopShellLayout` commits the complete native surface set through one binding
in the workspace's shared scope. Native panels use `PANEL` placement and
placement-relative reservations, including their edge gaps. Same-edge panels
stack in composition order. Every native panel reserves shell space; only panels
with `reserveSpace` enabled and auto-hide disabled reserve application space.
Auto-hide changes that reservation without moving the panels or popup limits.
External contributions retain their own bindings in the same layout.
Native system-inset paint extends only from a resolved edge still touching stable
viewport content. An external reservation that moves the panel inward suppresses
that paint/input extension; removing the reservation restores it in the same pass.
Protocol family paint extensions remain relative to their own surfaces.

A top panel spanning its whole edge becomes a status band while the viewport has
a status-bar inset and the accessibility overlay owner is connected. Android
keeps that bar shown with freeform windows and places them below it, so the
strip holds no windows. The band uses `OUTPUT` placement from the top edge, is
at least as tall as the inset, and replaces the inset paint extension. Its
placement-relative reservation is clipped to content as usual: windows keep the
inset and move only for a band taller than it. Auto-hide does not conceal a band,
so its application reservation follows `reserveSpace` alone. Fullscreen policy,
which gives an application the whole display, conceals a band to its reveal edge
with the other panels, uncovering Android's status bar. When the overlay owner
connects or leaves, `DesktopLayoutController` re-resolves the layout.

`DesktopLayoutController` passes each panel's content, paint and output rectangles
to the existing chrome host. Window placement, popups and the icon-grid viewport
consume the shared `workArea` and `panelArea`; there is no separate native work-area
or focus manager. Translucent panel backgrounds do not reduce control opacity.

Start, overview, notifications and quick controls submit measured sizes and
`ShellPanelPlacement` intents. Popup placement resolves anchors, edge flipping and
clamping centrally. Native component popups select their owning panel and open on
its inward side on any edge. A popup of one control in a panel, such as a tray icon,
the hidden-task button or the keyboard layout, is also centered on that control
along the panel and stops its gap inside either end of the panel area. A retained
popup follows its owner's geometry and edge changes; removing or unmapping the owner dismisses it. Child popups close
before their parent. The first native panel is only the fallback for callers
without a matching component.

`DesktopPanelWindowController` materializes the resolved geometry in application
panel windows. Geometry changes update existing windows rather than detaching
them or reacquiring focus; showing the visible panel again with the same input flags,
for a new page, title or content size, also updates its window in place. Its host-token lifecycle, focus-acknowledgement gate,
IME targeting and modal-child input behavior remain platform responsibilities.
Neither keyboard intent nor a geometry binding grants focus by itself.

Sparse external panels additionally request trusted input-occlusion handling from
the existing chrome host. `FrameworkSurfaceInputApi` checks the current service's
`ACCESS_SURFACE_FLINGER` permission and commits `setTrustedOverlay` on the host's
owned organizer surface. Child windows inherit that state. The grant lives with
that host, does not alter task order/focus, and is not requested by ordinary native
panels. Missing permission/API rejects the optional request without disabling
Desktop. No global touch-security setting is changed. This SurfaceFlinger commit
does not acknowledge child-window input regions or displayed pixels; those remain
separate admission conditions for an external panel.

`DesktopPanelWindowController.ShellWindow` lends persistent child
windows in that chrome host. Ordinary popup dismissal does not release them;
explicit closure or host loss does. They borrow graphical outputs, not sessions.
`HostedShellWindows` reconciles a committed surface set against these leases.
Unmap removes a window; remap borrows a new output. Changed geometry updates the
existing window, while equal state does not restart presentation. A replacement
invalidates its previous receipt before relayout. Host loss or presentation failure
revokes the contribution rather than retaining an invisible reservation. The host
validates semantic roles, including unmapped clients; the current chrome adapter
admits `TOP` with keyboard `NONE` or `ON_DEMAND`. On-demand interaction acquires
the existing chrome focus gate before enabling the child's keyboard and IME
eligibility. Outside interaction, focus loss, hiding or closure releases that
lease. A native focusable panel takes precedence. Pointer admission is independent;
`EXCLUSIVE` and `OVERLAY` requests are rejected rather than elevated implicitly.

`ShellPresentationScope` publishes the visible semantic layers for one workspace,
separately from layout. `DesktopTaskbarRevealController` supplies the existing
fullscreen and temporary-reveal decisions. Fullscreen
conceals external `TOP` panels; edge reveal or the native Start/IME visibility
hold presents them again. Managed and independent tasks share this policy;
PiP follows the underlying HOME, windowed or fullscreen scene. Explicit phone
Home reveal presents chrome without changing application focus or ownership.
Start retains presentation for the menu's lifetime; IME retains its own visibility hold.
The native taskbar's auto-hide preference does not
hide external panels. HOME layers remain in their existing Android view hierarchy
and are naturally covered by application tasks. `OVERLAY` remains a separate
policy intent, not an admitted host role or permission to cover system UI.

The reconciler releases concealed windows and input, retaining their protocol
catalog and geometry reservations. Reveal borrows outputs with the latest geometry
and requires new pixel/input receipts. Equal policy updates do no work. Scope
closure revokes even fully concealed contributions; callbacks from released leases
cannot revive them. Policy changes use the existing task publication and reveal
events, not another task observer, polling loop or window transaction.

`DesktopHomeSurfaceHost` admits `BACKGROUND` and `BOTTOM` with keyboard `NONE`
inside the existing HOME view tree. External backgrounds paint above the native
wallpaper and below native desktop items; bottom surfaces paint above those items
but remain in HOME, below Android application tasks. System-bar backdrops retain
their native position. `DesktopShellActivity.shellSurfaceHost` routes each admitted
role to HOME or chrome; changing a role replaces the borrowed lease through the
same reconciler. Neither route creates a task or changes application focus.

The HOME adapter uses transparent
[`TextureView`](https://developer.android.com/reference/android/view/TextureView)
content so ordinary Android view ordering applies. It borrows the same graphical
output contract and `HostedPointerInput` as windowed hosts. Pixel submission and a
subsequent HOME frame commit gate local input; this is not a display-scanout receipt.
Exact input regions are hit-tested inside the view hierarchy, without changing
HOME's window-wide input region. An accepted gesture retains its release outside
the region. Native desktop empty-space gestures are a parent fallback, allowing
icons and external surfaces to receive their own input first. Native items own
their context-click actions; HOME does not intercept the
secondary button before dispatching to its children. Surface loss revokes
input; detachment, renderer failure or host closure releases the lease and reports
its end. The retained graphical session is not owned by that view.

`HostedShellSurfaceView` joins the window-layout frame and matching graphical
viewport receipt before publishing the exact touchable region. `HostedShellFrame`
translates family-local input to window pixels, clips it to the viewport and
rounds inward so fractional scaling cannot capture a transparent hole.
Geometry updates join the Android root's `SurfaceSyncGroup`; the SurfaceView's
asynchronous redraw receipt completes on matching pixel submission, before the
layout-commit receipt. This keeps popup-driven family resizing from stretching
the previous panel frame. Replacement retains the pending synchronization;
output failure, Surface loss and closure release it without admitting input.

Input readiness additionally requires an exact window-token/display/region
observation from `FrameworkInputWindowObservationSource`, followed by the
InputDispatcher receipt in `FrameworkSurfaceInputApi`. `ShellInputRegionReceipt`
owns this one-shot subscription, callback and deadline. Replacement, detachment,
owner death and closure cancel it; stale callbacks cannot re-enable input. The
deadline reports failure, never successful readiness. These event-driven receipts
allocate no worker thread, poll no state and are not requested for pointer motion
or pixel-only repaints. Ordinary application hosts retain their existing behavior.

Native panel concealment/reveal and IME visibility keep their existing presentation
policy without discarding layout intents or moving the stable viewport.
`DesktopTaskbarHost` and `DesktopChromeActivity` own one bounded child window per
panel under the same chrome token. A status band is instead a non-focusable
`TYPE_ACCESSIBILITY_OVERLAY` window from `DesktopShortcutService`'s window
context, the only application-available layer above the status bar. Overlays are
also above the keyguard and notification shade, so the chrome activity removes
band windows while it is stopped or while the observer reports a shown shade; if
the overlay rejects the window, the panel stays an ordinary child window. Themes
without a status band use the strip as the title bar of the topmost maximized
window: `DesktopTitleBand` reads the shell task catalog and supplies one extra
band surface with the window's icon and title; double-clicking it restores the
window. Android lays freeform windows out below the status bar, so a freeform
caption cannot move into the strip. While the band can host window controls, which
needs a strip that no theme panel covers and the accessibility overlay, a window
filling the work area is presented without Android's caption instead, and the band
carries its Back, minimize, restore and close controls. A window that keeps its
caption keeps its controls there, which the band would only repeat. A window that
Desktop [frames](architecture-windows.md#magicdesk-window-frames) fills the work
area the same way: without its title bar and border while the band hosts its
controls, and with its title bar, which then has them, otherwise. The band
reports that capability as unknown until the layout is measured, so maximized
windows keep their presentation meanwhile; see
[captionless maximized windows](architecture-windows.md#captionless-maximized-windows).
The band follows the stacking order, not focus: it keeps the topmost
non-minimized maximized window while a window floats above it or Desktop chrome
such as an open menu holds focus, painting its title and controls with the
theme's inactive `muted` role until the window is active again, and hides only
when a fullscreen window above covers the strip. The theme's window frame places
its controls and title; a centered title is centered on the whole strip. Reveal strips lie on each panel's physical
output edge and retain only its long-axis span. Reveal hit testing and popup
interaction-owner checks use the individual rectangles, never their bounding box:
dwelling at an edge reveals only the native panel under the pointer. While that
panel is revealed, its input spans the gap from its painted edge to the screen
edge so the pointer can reach its controls. Other gaps stay outside panel input.
Only direct pointer input can start edge dwell. An outside notification with redacted
coordinates can dismiss chrome but cannot reveal it or identify a sibling panel.
Touch reveal uses an inward gesture on the edge where it began. Wallpaper fills the physical
display independently of shell content padding.

Native backdrop opacity and optional compositor blur are presentation-only.
`UiPanelWindow` wraps the actual native panel in public Window decor, including
offset child menus inside their larger input host. `UiBackdrop` requests blur
through that Window. Rounded blur regions and their lifetime follow that
View; theme edits do not change reservations, task areas or input ownership.

Automation exposes the live native panel set at `workspaces[].ui.panels`: each
entry contains `id`, `edge`, stable content `bounds`, `paintBounds` and `outputBounds`
in display pixels. These are committed host geometry, not frame/input readiness
receipts. The singular `taskbar.bounds` remains the first panel's content bounds.

Android DisplayArea ownership, stable fullscreen planes and the task activation
gateway remain separate. No layer enum maps directly to a DisplayArea or raw
SurfaceControl z-order. See [fullscreen transitions](fullscreen-transitions.md).

## Application-Relative Surfaces

`HostedDependentWindow` provides an API-35+ Android host for a borrowed View
hierarchy outside an application's task crop. It acquires `DesktopSurfaceParent`
from an existing Desktop chrome controller; it cannot start Desktop or acquire
HOME. The parent is a non-interactive, display-sized application panel, shared by
its active leases and removed when the last lease ends.

The embedded hierarchy uses the application's `InputTransferToken`.
The host creates a bufferless ordering anchor under the application's attached
surface root, above its painted content. After that attachment commits,
`FrameworkHostedSurfaceApi` orders the borrowed hierarchy relative to the anchor,
while the structural parent supplies the uncropped space. The SurfaceView remains
the geometry and lifetime reference, not the Z-order reference. Application tasks,
fullscreen planes, windowing modes and focus commands retain their existing
owners. Anchor attachment, ordering and reparenting have separate commit receipts;
none establishes renderer or InputDispatcher readiness. Closing the borrowed host
detaches and releases the anchor, including failed or cancelled attachment.
System-owned task decorations remain outside this application-content ordering.

`HostedShellSurfaceView` supplies the existing frame and exact-input admission
path. An embedded View root reports local coordinates, so its placement owner
supplies the screen origin for input-region observation and content geometry.
Geometry changes invalidate input admission. Anchor Surface loss, Desktop host
loss or explicit closure ends the borrowed Android hierarchy. The protocol caller
retains ownership of its output, family and session and must react to that end.

`HostedFamilyWindows` connects individual X11 and Wayland application hosts to
this placement path. `HostedChildWindowPolicy` automatically admits managed
individual applications on API 35+; independent applications, whole-desktop
viewers and API-34 hosts retain in-window presentation.
The controller reads the existing Desktop task publication, not another observer.
Task ownership, anchor layout and protocol geometry trigger reconciliation.

Each protocol lends a dependent-only output linked to its owner's normal output.
The owner alone controls client size. While borrowed, dependent pixels are omitted
from the normal output; returning the lease restores its complete family renderer.
Metadata contains owner-local paint and exact input bounds, not protocol window IDs
in Android placement policy. Equal metadata and pixel-only commits do not rebuild
geometry. The Android adapter fits the family at the owner's scale, clamps it to
the workspace panel area and uniformly fits oversized families. Input uses the
same viewport. Transparent holes never acquire a bounding-box input region.

The native backend retains popup grabs, transient ancestry, modality and client
closure. Android focus is aggregated across the two View roots; held keys share
one family ledger. Unmounting a dependent presentation returns focus to its owner
without closing a client. Surface detachment revokes pending frame receipts before
Android releases the buffer queue. A new menu reuses the borrowed output with a
new Surface generation. Admission failure releases the optional presentation and
restores in-window rendering; it never starts Desktop or elevates access.

X11 publishes mapped family members other than the main window, including durable
transient dialogs. Wayland separates xdg-popup roots and their subsurfaces;
ordinary wl_subsurfaces remain part of their owning surface tree, not applications.
Transient xdg-toplevels retain their separate application hosts and protocol
parent metadata. Presenting an xdg-toplevel as a popup would incorrectly change
its configure, focus and close contract.

## Protocol Adapters

The Wayland runtime implements layer-shell admission, committed state,
configure/ack and borrowed transparent outputs. `WaylandShellBinding` connects
its typed Binder catalog to an explicitly supplied `ShellLayoutScope`. It never
starts Desktop, selects a display or merges nested scopes. An explicit binding can
borrow a host from the selected Desktop's panel controller; catalog and family
geometry events then reconcile its windows automatically. **Linux graphics** and
`graphics.set_workspace` select an existing workspace explicitly. Clearing the
selection releases shell windows and reservations, not the graphical session.
`inspect_workspace` reads this same layout, with binding-local surface IDs linked
to their graphical session, resolved reservations and confirmed managed-task
state. Native MagicDesk components have no Linux session identity. Layout and
catalog changes feed event-driven automation waits; inspection adds no task
poller and cannot grant a client admission or keyboard focus.
The adapters preserve protocol lifetimes
and coordinate conversion:

- Wayland consumes committed layer-surface state and reports geometry through
  configure/ack; mapping controls reservations. The native compositor retains
  scene, subsurface, popup and hit-testing ownership.
- X11 consumes `_NET_WM_STRUT_PARTIAL` (or the older strut when partial is absent),
  converts root-relative distances and inclusive intervals, and follows property,
  map/unmap and destruction events. DOCK/DESKTOP roles are shell surfaces, not
  ordinary application tasks. Guest-WM reservations stay inside the guest scope.

`WaylandShellLayout` translates surface units and signed margins to display
pixels using the scope owner's density, and resolved geometry back to logical
output coordinates. Positive zones reserve an unambiguous anchored edge;
nonnegative zones avoid both window and shell-only reservations, and negative zones use the complete
output. Configure requests carry the exact committed revision. The initial
configure handshake is distinct from an unmapped surface that needs no reply.

Each binding has a monotonically increasing runtime identity. Revocation releases
its surface outputs and reservations, but not application windows or the graphics
session. Both ends reject obsolete owners and geometry replies. Scope release
also notifies an empty binding, so admission cannot outlive its workspace merely
because no panel has mapped yet. A retained graphics session admits at most one
shell scope; application-recipe sessions cannot contribute shell components.
Viewport/density changes update the same binding. Pixel commits and pointer
motion do not recalculate layout or publish catalogs.
The Java bridge publishes each immutable shell catalog on the consumer's event
thread together with its callback. A fast unmap/remap cannot replace an unobserved
lifecycle state. Released owners discard queued publications.

Rendered-family geometry is a separate protocol observation. Wayland publishes
paint extents and precise input rectangles, including popups/subsurfaces, through
`WaylandViewGeometry`; it does not enlarge a panel's reservation when its menu opens.
Shell geometry follows the same revocable owner as the surface catalog.
`HostedShellPlacement` translates family-local paint extents, including negative
popup origins, relative to the panel's resolved content position at the workspace
density. Painted bounds round outward; exact input regions still round inward.
The paint extension does not enlarge the panel's reservation. An incomplete region
is not permission to capture its bounding
box. The output API provides a generation-qualified viewport/Surface receipt:
matching pixels have been queued to Android, not necessarily displayed. Hosts must
coordinate placement and input with this receipt. Android's separate cross-UID
touch-occlusion checks must also be satisfied; a region with holes is not by itself
proof that underlying application windows can receive input.

The wlroots separation of protocol state, `full_area`/`usable_area` arrangement,
scene nodes and seat focus is the reference, not an Android dependency. The
current pinned source is wlroots 0.18.2, particularly
`types/scene/layer_shell_v1.c` and `include/wlr/types/wlr_layer_shell_v1.h`.
Protocol references: [layer-shell](https://wayland.app/protocols/wlr-layer-shell-unstable-v1)
and [EWMH](https://specifications.freedesktop.org/wm/latest-single/).

## Workspace Tasks

`DesktopShellTasks` publishes the selected workspace's managed tasks from its
existing observer into `ShellTaskCatalog`. It selects them with
`DesktopManagedTaskPolicy.isControllableApplicationTask`, the predicate that
Desktop's window commands use, so the title strip can carry the controls of
every window that drops Android's caption. That set also includes the
self-test's fixtures while a self-test runs. Handles are opaque and lifetime-bound;
a removed task or changed application identity cannot inherit an old action target.
Unknown observation preserves metadata but refuses actions. Activation, close,
maximize, conceal/restore and fullscreen requests use the existing task gateway and never operate
on another workspace's tasks. Maximize and unmaximize are explicit, not toggles.

An explicitly bound Wayland session exposes these handles through
`wlr-foreign-toplevel-management`. Titles, app IDs, activation, maximized and
fullscreen and minimized state are diffed; unbinding closes handles and disables action delivery.
Minimize uses Desktop's existing concealment policy: it reorders the task behind
the desktop without changing its mode, bounds or task plane. Unminimize activates
a concealed task through the same focus gateway; repeated requests are idempotent.
This catalog is separate from layer-surface
placement and does not acquire a new task observer.

`GraphicalShells` owns revocable session/workspace associations. Workspace loss,
protocol failure and host admission failure release that contribution. Graphical
servers and ordinary application hosts retain their independent lifetimes.

## Verification

`wayland-runtime/tests/gtk-shell.c` exercises a real GTK layer-shell entry and
menu. `MAGICDESK_TEST_POPOVER=1` uses a subsurface popover instead of an xdg-popup.
`x11-runtime/tests/shell.c` exercises an EWMH dock, partial strut, entry, menu and
guest-WM takeover. Both use the production graphics session and explicit workspace
selection. Build these optional fixtures with the installed GTK development files;
GTK and gtk-layer-shell are not APK dependencies.

`wayland-runtime/tests/toplevel-client.c` lists the bound workspace's foreign
toplevels and accepts an exact title plus one semantic action. Run it with a
command deadline and observe the resulting Android task state separately; a
Wayland roundtrip confirms delivery, not completion of an Android transition.
The native `wayland-toplevel` fixture verifies protocol metadata, action mapping,
handle replacement and revocation without Android.
The [Waybar example](../scripts/examples/waybar/README.md) provides a real panel
workflow with the same workspace binding and Android/Linux task actions.

`ShellLayoutTest`, `ShellLayoutScopeTest`, `ShellPanelPlacementTest`,
`DesktopShellLayoutTest` and `DesktopViewportTest` cover pure
layout, partial/overlapping exclusions, mapped lifetime, isolated scopes,
placement margins, viewport origins, DPI-dependent panel dimensions, autohide,
multi-edge composition, navigation paint extension, owner-relative popups,
atomic viewport commits and immutable snapshots. Quick-controls fixtures retain their placement assertions.
`DesktopPanelArchitectureTest` guards Android host and focus boundaries. The
Wayland native shell fixture verifies logical output discovery, the initial
configure reply before asynchronous placement, configure deduplication,
transparent pixels, remapping, independent pointer/keyboard ownership and output
revocation. `HostedShellRedrawTest` covers matching frame-submission receipts,
replacement coalescing, stale-frame rejection, and pending redraw release on
failure, Surface loss and closure.
`WaylandShellLayoutTest` covers protocol-zone conversion, density, remapping,
oversized requests and nested-scope isolation. `ShellSurfaceCatalogTest` covers
lease revocation, obsolete configurations and catalog bounds. The native
geometry fixture covers constrained popups, synchronized subsurfaces,
input holes, publication limits and pixel-only metadata stability;
`WaylandViewGeometryTest` covers immutable snapshots and unavailable input.
`FramePresentationTest` covers generation replacement, stale acknowledgements,
release, failure, concurrent replacement, reentrant completions and viewport limits.
`HostedFamilyGeometryTest` covers owner-relative scaling, sparse input, workspace
clamping and oversized families. `HostedFamilyInputTest` verifies shared key
ownership across parent/child focus changes and detachment of borrowed surfaces.
`HostedDependentWindowTest` checks above-content root anchoring, commit ordering,
late callbacks, rejected attachment and cleanup after partial failure.
`X11FamilyGeometryTest` checks bounded, immutable native geometry publication.
The native Wayland window fixture covers dependent-output ownership, viewport
configuration before activation and same-family key/button transfer.

On RM11/API 36 with UID 2000, simulated-display checks cover X11 transient menus
and oversized dialogs, real GTK menus on X11 and Wayland, nested-menu input
outside the parent task, owner movement, live preference changes and Desktop
closure with retained graphical sessions. These checks do not establish API 34
device coverage or compatibility with every toolkit's transient-window policy.
The Android shell runtime fixture uses the Binder bridge and an isolated layout scope,
checking viewport-aligned pixels/input, Surface replacement and frame receipts;
it does not test external panels hosted over Android application tasks.
`FrameworkSurfaceInputApiTest` and `ShellDesktopChromeHostTest` cover permission
denial, invalid ownership, commit failure/interruption, optional initialization
and grant reset on host replacement. `ShellPanelInstrumentation` is a separate
debug fixture on an explicitly selected active Desktop: it borrows the normal
panel host and sets an exact two-part touchable region with the public
`AttachedSurfaceControl` API. On RM11/API 36 with service UID 2000, the input
dispatcher reports inherited `TRUSTED_OVERLAY`; mouse and touch reach both active
strips while holes pass through to a different-UID Android application without
closing the panel or stealing its keyboard focus. This verifies the Android
host capability, not Wayland frame/region synchronization or other firmware.
`HostedShellFrameTest`, `ShellFrameAdmissionTest`, `DesktopShellWindowTest`,
`FrameworkInputRegionReceiptTest` and `ShellInputRegionReceiptTest` cover geometry,
receipt ordering, replacement, permission rejection, cancellation, deadline failure
and host/owner loss. The `chrome_display` variant of `WaylandRuntimeInstrumentation`
drives a real Wayland family through the production chrome lease, checks alpha
pixels and exact input holes after movement/resizing, and sends input immediately after admission. It also
checks replacement receipts and releases borrowed hosts independently of the session.
`HostedShellWindowsTest`, `HostedShellPlacementTest` and
`WaylandShellPublicationTest` cover automatic reconciliation, pending-window
replacement, stale receipts, host failure, policy concealment, remapping, family
origins, fractional DPI and ordered lifecycle publication. The
`workspace_display` runtime fixture binds to the selected Desktop's actual layout
scope. It checks automatic placement, exact input holes, client-requested movement,
unmap/remap, unsupported-role rejection, reservation cleanup and application
survival after shell revocation. It does not select a workspace on the user's behalf.
Desktop self-tests cover existing Android geometry and fullscreen transitions;
they do not validate external Linux panel protocols or integrated-shell UX.
`DesktopHomeSurfaceHostTest` and `HostedShellTextureViewTest` cover HOME role
admission, display-relative placement, exact local hit testing, gesture completion,
receipt replacement, renderer failure and output release. The runtime fixture's
`home_layers=true` variant checks transparent HOME pixels, background-to-bottom
remapping, native control priority, input holes and keyboard isolation on the
explicitly selected Desktop. No Desktop self-test is substituted for these checks.
`ShellPresentationScopeTest` and the reconciler fixtures cover workspace isolation,
layer-selective concealment, reentrant publication, hidden-scope revocation and
late receipts. The workspace runtime fixture accepts an explicit `policy_task`
for an existing managed freeform task: the production fullscreen/restore gateways
and native Start exercise conceal/reveal while retaining the same fullscreen task
plane, panel mapping and work-area reservation.
