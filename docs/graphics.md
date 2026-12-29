# Hosted Graphics

`hosted-runtime/src/main/cpp/graphics` owns the shared X11/Wayland composition
backend. It uses Android's Vulkan driver when the required capabilities are
available and retains a software backend. It does not require Desktop, root,
Termux, a DRM device, or EGL. The Android baseline is API 30.

- [Renderer and GPU settings](#renderer-and-gpu-settings)
- [Boundaries](#boundaries) and [hosted process handoff](#hosted-process-handoff)
- [Android windows in Linux](#android-windows-in-linux)
- [Application startup](#application-startup) and [rendering](#rendering)
- [Viewers and offscreen sessions](#viewers-and-offscreen-sessions)
- [Linux buffer import](#linux-buffer-import)
- [Video decoding](#video-decoding)
- [Protocol adapters](#protocol-adapters)
- [Completion and failure](#completion-and-failure)
- [Validation](#validation)

## Renderer and GPU Settings

**Settings > Linux graphics > Renderer** selects **Automatic** (default) or
**Software** for new X11 and Wayland sessions. Software bypasses Vulkan
initialization in the compositor, Android frame presenter and X11 DMA-copy
accelerator. It can be selected before starting Linux, without Desktop or
privileged access. Existing sessions and replacement viewers retain the mode
captured at session creation; stop and start a session to change its renderer.
This controls MagicDesk's rendering, not the Linux application's Mesa driver.

**Settings > Linux graphics > System Vulkan (Venus) for Shroot** selects
Android's Vulkan driver for new Shroot X11 and Wayland sessions (User or Shell).
Leave it off to use the distribution's current profile, including Turnip on
Adreno or PanVK on Mali.
The option does not change native Termux, PRoot, capsules, ordinary terminal
sessions or the Android compositor. Restart the
graphical session, not the phone, after changing it.

Venus runs a per-session renderer under MagicDesk's ordinary app UID. Only
the selected executor UID may connect. A read-only launch profile selects the
bundled ARM64 Venus ICD (glibc symbols through 2.27). OpenGL applications
use Zink. When ShrootKit has published a Mesa prefix with its GLX and EGL
providers, Venus uses that pair instead of reverting to the distribution's
Mesa. Otherwise the distribution must supply Zink. The guest also needs its Vulkan
loader and the ICD's X11/XCB, xshmfence, Wayland client (1.21+), DRM, zlib and Expat
dependencies. MagicDesk builds the [driver and renderer](../native/venus)
together; the guest does not need a private Mesa build.
The graphical launcher checks the guest driver before starting the application;
an incompatible driver is an error, not an automatic switch to software.
The compatibility report distinguishes the configured choice from the last
observed Android device or guest initialization result. Android or Mesa
offering Vulkan alone does not guarantee compatible memory sharing.

One ICD serves both X11 and Wayland. If the driver lacks explicit DRM format
modifiers or the Wayland compositor lacks the DMA-BUF protocol, Mesa copies
GPU-rendered frames through `wl_shm` instead of assuming a linear DMA-BUF
layout. On X11, DRI3 remains the direct path. When an X server such as nested
Xwayland offers Present but not DRI3, Mesa uploads GPU-rendered images to
ordinary pixmaps. Present still controls pacing and buffer release. These
choices are per surface; the compositor's normal DMA-BUF checks still apply.

Presenting a frame is different from importing another process's DMA-BUF.
The bundled Venus transport (vtest) does not implement that import. A nested
KWin that needs it for OpenGL may use QPainter and offer only shared-memory
buffers to its Wayland clients. This does not imply software rendering inside
those applications. For example, on Ubuntu 26.04 with KWin 6.6.7 and the
updated ShrootKit Zink driver, VS Code kept its GPU sandbox in both modes.
Its native Wayland window used software composition; `code --ozone-platform=x11`
enabled GPU composition through Xwayland.

Device coverage: on Adreno 840, Ubuntu 26.04 in both User and Shell presented
Vulkan and Zink OpenGL frames on X11, and Vulkan and Zink OpenGL ES frames
on Wayland through `wl_shm`. Mali and direct Wayland DMA-BUF presentation
with Venus remain unverified.

The compatibility report's **Linux graphics (passive)** section reads Android's
[declared Vulkan features](https://developer.android.com/reference/android/content/pm/PackageManager#FEATURE_VULKAN_HARDWARE_VERSION)
and the last ordinary X11/Wayland compositor startup observations. Successful
Vulkan initialization records the selected device, vendor/device IDs, API version
and raw vendor-encoded driver version. `linearDmaBufImport` records whether the
selected renderer can accept linear DMA-BUFs at startup. Vulkan can be available
without that capability. This flag does not identify the transport a client
used or guarantee that a specific buffer can be imported. Software observations
distinguish explicit selection from automatic fallback. Each protocol retains
one app-private record, with its time, app version and firmware match, across
session and app restarts.
Missing observations are unknown, not evidence that Vulkan is unsupported.
Report collection never loads or calls a graphics driver, starts a probe process,
or enumerates additional devices. It is not a complete driver inventory or a
guest Mesa report; compositor initialization does not prove presentation support.

When the initial command exits with an error before window handoff, Apps and
Start can display its stderr. Desktop launchers may also print setup errors on
stdout, which is included only in the local dialog, not in the session or report.

If an X11 or Wayland launcher fails or times out waiting for its main window,
open **Diagnostics** before restarting MagicDesk. **Last failed Linux window
launch** shows the protocol, time, reason and up to 8 KiB of the initial
command's stderr, even if it never exited. Only the latest failure is kept in
memory. This section excludes stdout and later commands. It is not exported
by MCP diagnostics. Review application messages before sharing a report.

## Boundaries

App-side launches pass `GraphicalLaunchOptions` directly to both session backends.
Connection mode, file-environment identity, keyboard data and startup class are
runtime configuration, independent of optional Recent history. A launch without
a persisted shortcut retains those options without creating a history entry.

`GraphicalPreferences` owns the app-private renderer default. Each launch captures
an immutable `HostedRenderer` and passes it to the native device and every
borrowed output; render workers never read preferences or a global current mode.

### Hosted Process Handoff

The host registers a receiver for the lifetime of a pending launch, before
starting the process. It requires both the selected executor UID and the
per-launch nonce, never just a matching package or session name. On API 34+
the sender opts into attributed broadcasts. On API 30-33 a package-directed
broadcast only routes a `Messenger` handshake. Both sides check Android's
`Message.sendingUid`: the helper verifies the host before sending its own
payload, and the host verifies the executor. Closing admission invalidates
late announcements. This applies to X11, Wayland and executor-owned sockets.

### Android Windows In Linux

In the visible viewer of a full Linux desktop, look for **Android Apps** in
the Linux menu or run `magicdesk-android` in a terminal in that desktop. The
launcher is installed in the session runtime directory, not in the user's
home. If a desktop replaces its inherited PATH or application search path,
run `"$MAGICDESK_ANDROID"` from the same session. Use the display of the
running desktop: for example, the Wayland socket inside KWin, not the socket
KWin uses to display its own output on Android. A console opened before
Plasma starts may also lack its menu environment (`XDG_MENU_PREFIX`).

You can skip the picker with `magicdesk-android PACKAGE`. Use `--fullscreen`
with or without a package. To publish app launchers in new sessions, enable
sharing names and icons in **Settings → Linux graphics**. The Linux menu
and `magicdesk-android --list` use a snapshot of the current profile at
startup. The latter prints package names and labels, separated by a tab.
Menu grouping depends on the desktop. Each launcher has its own matching
X11 WM_CLASS and Wayland app ID. After approval an X11 window can publish
its own app icon via `_NET_WM_ICON` even when the full menu is not shared.
No launch permission is exported.

To adjust one Android app, long-press it in MagicDesk's **Applications**
on the phone and choose **Interface scale > Custom**. This uses the same
[app profile](getting-started.md#scale-and-output) as MagicDesk Desktop.
The percentage applies to the density supplied by the X11 or Wayland client,
within the private display's 80-640 DPI range. **System** follows that client
again. Open windows update without resizing the Linux desktop. Lowering
the percentage gives the app more logical space, but the app decides
which layouts and orientations it supports.

1. Select an Android application in the MagicDesk viewer or request it
   directly. MagicDesk checks the current launcher entry. The Android prompt
   identifies the package and asks to share that window with the Linux
   desktop. A request from Linux cannot specify an arbitrary Android Intent,
   task, profile or display. Only share windows with a trusted session:
   its programs can see the pixels and send input. You may allow new windows
   of that installation for this session. This never approves moving a task.
2. Android runs the app on a private, non-secure virtual display. The client
   is an X11 toplevel or Wayland xdg-toplevel, not an Android freeform window.
   The initial size is up to 900 by 700 logical units, normally within
   three quarters of the available width and height. X11 converts the
   limits to screen pixels using its DPI; Wayland uses logical units directly.
   The Linux window manager controls decorations, placement, stacking and
   focus. **F11** requests fullscreen or a return to a normal window. When
   Android reports a change in the app's immersive request, the client can
   follow it. Leaving fullscreen manually takes precedence; an app cannot
   undo fullscreen you requested. A Wayland compositor without server
   decorations may require its window management shortcuts. No Android
   HOME or WMShell is involved.
3. If an app only supports a single task, approve moving that task instead.
   Selecting it again in the same session requests activation from the window
   manager. Wayland activation requires compositor support and a launch token.
   Closing the Linux window normally returns a borrowed task behind the
   viewer on its original display, or on the phone if that display is gone.
   A task created for the window ends with it. An app that exits cannot be
   restored. Disconnecting just the whole-desktop viewer retains the session.

The command is provided by MagicDesk, not by a distribution or by Shroot.
Native Termux, guest desktops and [connected Linux Capsules](capsules.md#optional-magicdesk-connection)
use the same client. A desktop and each connected capsule have separate
launch endpoints and approvals, independent of AT-SPI. A capsule must opt
in to window requests; it gets the picker, not the app catalog. A single
Linux application cannot request windows. Approval requires a focused viewer, the current Android
profile and the privileged service. Failure of display, placement or input
support does not grant another identity or make Linux depend on that service.
Loss of the owning service can destroy the private display. Reopen the app
after reconnecting; a replacement service cannot inherit the old window grant.
Android excludes secure surfaces from the virtual display. An app can set
`FLAG_SECURE` on just one screen, leaving a black window until the user
navigates back. The window protocol does not provide a shell or general
filesystem access.

**Copy and paste.** X11 uses the focused viewer's clipboard. A Wayland desktop
running inside another compositor can have a separate selection. In that case,
use **Ctrl+V** in the Android window to request plain text from the inner
desktop. Focusing the window alone does not import it. Text copied in the
focused Android app is offered to that desktop. This additional path does not
export sensitive clips, file grants or private URIs. It requires a Wayland
data device (version 3). The desktop may lose the selection when its source
window closes.

**Drop into an Android app.** Drop local files, PNG data or text from Linux
onto the app window. Confirm the recipient and content in the viewer. A
single file uses the app's Android open handler, falling back to sharing.
Text and multiple files use sharing. The app must provide a matching public
handler. The result acknowledges Android dispatch, not what the app does
afterwards. This is not a drop into a specific Android control.

**Drag out of an Android app.** Start a cross-app drag in the app, move
outside its window and release over a Linux drop target. Confirm the copy
in the viewer. Android must offer plain text or grant read access to the
selected content URIs. Local rearrangements, sensitive clips and drags
without a file grant cannot export files. Linux receives local copies in
the session, not the Android URIs. Neither direction uses the clipboard.

The receiver on the private display is non-focusing. A drop needs both a
release in the viewer and a matching request from the Linux window.
X11 routes the confirmed drop at the release point through the server.
Wayland starts a copy drag with the original pointer serial, including
inside a nested compositor. The client can negotiate formats before the
drop, but receives no data until confirmation. Closing the window or
losing the viewer cancels pending confirmation.

XDND and Wayland negotiate copy only. A dedicated descriptor carries the
selected format, never the clipboard or frame stream. File lists use the
session's existing file access; only read grants for exported copies cross
into the target app. A capsule has a separate filesystem, so its Android
windows cannot exchange file paths via the host desktop. Inline data such
as plain text does not need that mapping. The original stays in Linux. An expired or cancelled
request cannot select another task. The inline limit is 65,536 characters;
X11 selection data (including a file list, not the files) is limited to 1 MiB.

Each authorized connection owns one task observation and one display.
The private drag receiver starts behind the selected task. It cannot
authorize a window or keep one open after the selected task leaves.
Its drop target is transparent to both display and input except while
holding an accepted drag.
Closing removes the receiver's presentation on the UI thread before the
service commits pending transitions and releases the display. Returning
a borrowed task already includes that commit.
The host checks the top task before attaching output. If another task of the
same app briefly takes over (for example, to handle a link), the host suspends
frames and input until Android commits the transition. Only the original task
can resume the window. A different package or profile, or a replacement task
that remains on top, ends the connection. Focus loss releases keys.
Only a current cross-app drag can retain its original pointer stream while
a system drag panel takes focus. Detaching the viewer or receiving a client
visibility suspension drops
the frame producer, not the task. There is no frame polling. An ImageReader
copies the latest Android image into a three-slot shared XRGB pool, with a
generation on every release. X11 uses local MIT-SHM 1.2; Wayland uses
`wl_shm`. Replaced pools cannot release slots in a new generation. This path
is not zero-copy. Resizing reconfigures the Android display, so a resizable
app can lay out more content rather than stretching an old screenshot.
Apps can still impose their own orientation or layout restrictions.
The buffer limit is 4,194,304 pixels per frame. Wayland
reduces the integer buffer scale before exceeding it. Larger windows retain
their logical size: the client reduces frame resolution and density together,
scales the image via XRender or Wayland viewporter and maps input back to
frame coordinates. Without viewporter the Wayland surface can be smaller.
Adjacent resizes in a single read share one display reconfiguration;
input preserves its position
relative to size changes. Up to four clients, including pending requests,
share a session worker.

### Application Startup

The server, a client command and the Android window have separate lifetimes.
`HostedClientCommand` delivers one result for an attempt, including failures
to dispatch the command or transfer its connection. Only the initial command
sets the launch result. `HostedApplicationLifetime` also keeps the session alive
until additional commands have delivered their results, without treating them
as part of startup.

`HostedApplicationStartup` owns the window request and any callers that join it.
Once the server is ready, the request waits up to 60 seconds for the primary
window or an X11 redirect. A splash or parented dialog does not consume that
request. A failed initial command ends the wait with its error; a successful
exit can precede a child opening the window. An active tray client can remain
without a window. Once the primary window is submitted, Android placement owns
the receipt. A late command failure cannot revoke it or kill surviving windows.

An X11 desktop presents its root output as soon as the server is ready. A
Wayland desktop needs the nested compositor's mapped toplevel. Closing either
viewer retains the session. Logging out of a desktop started from **Apps**
ends its dedicated server once the commands have exited and no client
windows or tray icons remain. An X11 root desktop need never create a separate
client window. A Shroot desktop's foreground command must stay alive until
logout. MagicDesk uses `--exit-with-command` so that remaining background
services in that launch cannot keep the desktop alive after logout. This
does not affect other launches in the same environment or individual apps
whose launchers may exit before a window appears.
Creating a server explicitly in **Linux graphics**
or with `graphics.start` requests no application window: even a failed startup
command leaves that server available for another client.

### Rendering

- `MdgDevice` owns rendering resources on one serialized worker/event loop.
  Devices are independent; there is no process-global rendering lock.
- `MdgImage` retains an AHardwareBuffer, imports a linear DMA-BUF, or owns/borrows CPU storage. Pixel format,
  row stride and acquire fences are explicit. Imported images retain their
  contents across partial updates.
- Borrowed CPU views are read on every submission. A retained CPU snapshot
  instead copies the first image and accepts explicit updates from full-size
  buffers. Vulkan uploads only pending regions, combining fragmented damage
  into a bounded set. Deferred or cancelled passes do not retire damage.
  Private transfer images use RGBA storage with a sampled-view channel swap
  for BGRA/BGRX. Imported Android attachments keep their native format.
- `MdgPass` records clipped textured quads and solid rectangles, with premultiplied
  alpha, nearest/bilinear filtering and all eight orthogonal transforms. A draw
  outside the target or clip takes no command slot or source-buffer lease. Three
  reusable command slots retain their images through GPU completion. Descriptor
  sets and staging storage are reused, growing only when capacity is insufficient.
- `MdgSurface` owns Android WSI presentation. Buffer acquisition and presentation
  run on an output worker, never while holding a producer's pixel mutex. The
  software output uses the public ANativeWindow buffer API. Unsupported WSI
  capabilities select this output path without requiring a different protocol host.
- `MdgReadback` converts a retained image into CPU-readable RGBA storage without
  waiting on the compositor event loop. It returns owned readiness fences for
  producer completion, available command slots and target completion. The caller
  observes those events, retains the producer lease, and may cancel or replace
  the request. Same-sized target storage is reused; submitted GPU work retains
  resources independently of cancellation. Reading consumes the ready result.

The Vulkan backend dynamically loads the system driver and checks required
extensions. Device enumeration queries the count before requesting handles;
zero devices or a failed enumeration selects software without a handle request
for an empty list. AHardwareBuffer is the Android interchange allocation, not a claim
that arbitrary Linux DMA-BUFs are compatible with the device's driver. The
graphics library does not bundle Mesa or a device-specific driver. Native buffer
references follow the [Vulkan AHardwareBuffer import contract](https://docs.vulkan.org/refpages/latest/refpages/source/VkImportAndroidHardwareBufferInfoANDROID.html).

## Viewers and Offscreen Sessions

Retained X11/Wayland sessions can render without an Android Activity or display.
**Linux graphics** lists active sessions and can attach a viewer, select
offscreen output, request normal client closure, or force-stop the session.
These controls share the actual protocol session owners with MCP and CLI.
Opening a whole desktop again on the same display brings its viewer forward.
Opening it on a different display creates a separate viewer for that display.
Closing a whole-desktop viewer retains its session, like detaching a PTY window.
If its display disconnects, the viewer closes instead of following Android's
automatic move to the phone. Reopen it from **Linux graphics**. Moving it
while both displays are connected transfers the viewer to the new display.
Individual application windows follow Android's placement policy.

The viewer follows the display that hosts its Android task. If a separate
Presentation shows a virtual display on a monitor, disconnecting that monitor
does not close the virtual display or the windows on it.

On the phone or an external display, a fullscreen whole-desktop viewer
asks Android to hide the system bars. On a touchscreen, swipe from the edge
to reveal them. The on-screen keyboard still reserves its space. Opening an
individual Linux application or moving the viewer into a window does not
request this mode.

`HostedOffscreen` is an explicit non-Activity output host, owned by each protocol
session. It borrows the same native output/input adapter as a viewer.
`HostedImageOutput` consumes frames through a public `ImageReader` Surface,
retaining only the latest frame; no per-frame CPU pixel copy is performed.
Capture reads that retained frame, with row/pixel stride handling, only on demand.
Both Vulkan and software presentation retain their existing renderer paths.
No extra display server, Android VirtualDisplay or renderer privilege is needed.

X11 uses its desktop output. Wayland uses mapped top-level windows and dialogs,
respecting client size constraints; a nested desktop is one normal client.
Wayland opens each offscreen target at its fitted pixel size and unit scale.
Each client owns the area of its dedicated output. The host therefore grants
fullscreen and maximize requests without resizing or creating Android tasks.
Check the content viewport separately from the output size: the client can
draw decorations or submit a smaller buffer.
Reattaching a viewer restores the destination display scale and user adjustment.
Outputs and Android viewers are exclusive presentation modes. Handoff waits for
viewer teardown before acquiring offscreen surfaces; opening a viewer releases
offscreen ownership. Desktop shell integration must be detached explicitly.
Admission is bounded to eight outputs and 16 megapixels per session, with at most
8192 pixels per axis. Allocation failures are visible and require reconfiguration,
not an automatic retry loop. Session shutdown releases outputs and retained images.

Automation uses the ordinary capture/input commands with an explicit graphical
target, independently of Android focus, display input or privileged screenshot
access. Executor authorization remains unchanged. See
[offscreen automation](automation.md#graphics-without-an-android-screen).

### Interface Scale

The Android display sets the baseline; **Interface scale** adjusts it for a
Linux application or session (50-200%, 100% for automatic). `HostedUiScale`
uses Android density divided by 160, clamped to 1-8. It limits the automatic
scale to keep 600 logical units on the short side of the **display** and 800
on the long side when possible. The user adjustment applies afterwards.

The reference area is the maximum display area available to the host, less
stable status bars, navigation bars and cutouts. A launch without a target
uses the launch context's display metrics until a viewer attaches. A new
display or density can change scale. Resizing a window, showing its caption
or opening the keyboard changes the space for content, not the scale.
For example, at 2x, shrinking a Wayland surface from 2000x1200 to 1000x600
offers an unconstrained client 500x300 logical units instead of 1000x600.
Client size limits and fitting the rendered buffer are separate decisions.

This applies to individual applications and whole-desktop viewers.
[X11](x11.md#interface-scale) has one DPI per server;
[Wayland](wayland.md) has a scale per application output. Integrated shell
surfaces follow their Android layout scope instead.

## Video Decoding

Linux video decoding is independent of the viewer and Android display
renderer. It requires a compatible Shroot render node, the guest VA-API
driver and an Android hardware decoder. Installing the APK alone does not
install the guest libraries. Select Turnip or PanVK in ShrootKit to build
the private stack, including on resume. See the [guest probes](../native/video/tests/README.md)
for profile checks and independent software comparisons.

**Settings > Linux graphics > Hardware video decoding for Shroot** is on by
default. Turn it off to compare playback without Android hardware decoding.
Start a new User or Shell session after changing it. For manual commands
open a new console; for a Linux desktop, log out and start it again. Existing
sessions keep their original choice even if they first play video later.
The switch does not change Mesa, the display renderer or the installed
libraries. An application decides whether to use VA-API or fall back to
software. Each Linux Capsule has its own switch under **Linux settings**.
With the provider disabled, the graphics stack can still use DMA-BUF
discovery but Shroot does not publish its queue-capable PCI adapter. A
software decoder selected by one application does not affect other clients.

The executor admits only its own UID on a private packet socket. For User,
MagicDesk owns both admission and MediaCodec. For Shell, the command service
hands off accepted sockets to MagicDesk; the decoder still runs as the app.
A Linux Capsule owns both under its own UID without connecting to MagicDesk.
Neither User nor a capsule needs Shizuku. The provider does not grant access
to other services or require the guest command bridge.

The guest queries hardware support before exposing a VA profile. On first
use the provider checks each candidate with a single coded picture. It must
return a readable YUV_420_888 image with the expected timestamp, crop and
chroma values without another input or end-of-stream. VA clients own presentation order. Android
decoders that hold pictures for reordering need a supported coded-order
control; the low-latency feature alone does not guarantee this behavior.

VA supplies pictures on demand, not at a declared playback rate. A client
can wait for each surface before submitting the next picture. Where the
codec publishes a measured rate range for the requested size, the provider
uses its upper estimate as an optional `operating-rate` scheduling hint
after startup. This does not set playback speed, advertise a frame rate
to the guest or require the codec to honor the hint.

The driver accepts eight-bit 4:2:0 video. Profile support is not a guarantee
that every stream can be reconstructed from VA parameters:

- VP9 Profile 0 includes materialization of hidden reference pictures.
- H.264 Constrained Baseline, Main and High require progressive pictures
  and picture order count type 0 or 2.
- HEVC Main accepts one temporal layer with reference sets in the slices.
  VA supplies counts but not the contents of sets indexed from the SPS.
- AV1 Profile 0 supports key and inter pictures without film grain or
  super-resolution. The next input map identifies the updated reference
  slots. An early reader receives the frame immediately; if later needed,
  the decoder updates its references without writing to the exported frame.

Each VA context owns one codec queue. Submission and completion are distinct:
the client can export a DMA-BUF while a decode is running, but must call
`vaSyncSurface` before reading it. The provider copies planar or interleaved
image rows to linear NV12 under DMA-BUF write synchronization. It returns
the packet and surface together. Reusing the packet, reading the surface or
destroying its context waits for the outstanding decode. Exported handles
outlive the decoder. This is not zero-copy decoding. Successful decode does
not establish GPU import, browser composition or display cadence.

## Linux Buffer Import

`MdgLinearDmaBuf` describes one explicitly linear RGBA/RGBX/BGRA/BGRX plane,
including its byte offset and stride. The optional Vulkan transfer importer
retains the FD and copies its pixels into a reusable GPU texture. When native
Vulkan buffer requirements exceed the producer's allocation, it imports only
complete rows that fit and uploads the remaining suffix through cached staging
storage. Only that suffix is CPU-mapped/read; a small allocation can consist
entirely of the suffix. Actual Vulkan requirements are checked again for the
prefix. It does not reinterpret tiled allocations as linear or
construct Android hardware-buffer handles from raw FDs. Imported DMA-BUF images
are sampling sources, not render targets or CPU-readable images.

Capability discovery checks external-memory extensions and transfer-buffer
import support independently of compositor startup. Each allocation must also
pass layout, size, memory-type and kernel synchronization checks. Ordinary
memfds and unsupported layouts are rejected. The software
backend does not claim DMA-BUF support; existing SHM/AHardwareBuffer paths remain
independent.

On kernels with the sync-file bridge, every submission exports the producer's implicit write fences into a Vulkan
wait semaphore and publishes its completion as an implicit read fence. The
producer must honor those read fences before overwriting or recycling storage,
and retain the consumer's buffer lease through submission.
This uses the kernel's [DMA-BUF sync-file bridge](https://kernel.org/doc/html/next/driver-api/dma-buf.html),
not a settling delay. A CPU suffix needs completed producer writes: submission
returns `MDG_SUBMIT_DEFERRED` with an owned fence without changing pixels or
publishing a completion. The caller observes that event and retries the retained
recording, or cancels it. Wayland cancels the unsent pass, preserves scene damage
and watches the fence for that output only; replacement content can supersede the
wait. Other outputs and protocol dispatch remain independent. Pixel-lock workers
can use the bounded blocking submission helper. DMA-BUF CPU cache synchronization
brackets the suffix copy after readiness, not before it.

When the bridge returns `ENOTTY` or `ENOSYS`, a caller-provided buffer lease
enables completion-owned imports. The producer must publish its writes to the
DMA-BUF reservation or finish them before handoff. DMA-BUF readiness is observed
without blocking the compositor; it cannot detect unpublished KGSL work.
Queued reads retain the lease through real GPU completion, including cancelled
readbacks. The serialized owner observes the completion FD even when no further
frame is requested. Wayland maps these leases to `wlr_buffer` locks, so
`wl_buffer.release` cannot authorize premature reuse. Event-loop destruction
detaches observers; renderer teardown drains GPU work before releasing leases.
Permission failures are not treated as missing features. Modern imports do not
retain completion leases or register these observers.

The common Mesa recipe patches Zink and Vulkan WSI to finish an actual sync-file
dependency when kernel fence publication is unavailable. This producer-side
fallback is not a Shroot ioctl interposer and does not intercept ordinary IO.
The `turnip-completion-v1` recipe profile admits Shroot's discovery node on the
older bridge contract. PanVK uses the Mali Kbase device directly and does
not enable this node. Installed Mesa must be rebuilt with the current recipe;
updating only the APK does not change its producer synchronization.

GPU resources are cached per import/command
slot; fence FDs have per-submission ownership. A failed read-fence publication
after submission rejects the frame and disables that GPU owner without releasing
in-flight resources or starting a racing software copy.

Import rejection reports the failing operation and its errno/Vulkan result,
with available/required byte counts for layout and allocation checks. Buffer
contents and file paths are not included.

Wayland exposes these capabilities through `linux-dmabuf` v3. Its focused
protocol adapter imports only the four advertised RGB formats with an explicit
linear modifier, validates buffer parameters and owns the client's allocation as
a `wlr_buffer`. Textures retain that buffer while used by the scene; submitted
GPU work independently retains its imported image. With native synchronization
it publishes implicit read fences, which the producer must honor even after
`wl_buffer.release`. Completion-owned imports instead delay that release until
GPU reads finish. Imports retain their buffer FDs at creation; readiness and
completion FDs have per-submission ownership.

Version 3 does not require DRM feedback. wlroots' feedback implementation needs
a real DRM device identity, which an Android Vulkan driver need not expose; the
adapter uses wlroots' buffer/renderer interfaces without changing wlroots or
pretending that KGSL is a DRM render node. Clients binding v1/v2 receive no
formats because those versions cannot negotiate explicit modifiers. A renderer
without DMA-BUF support exposes no DMA-BUF global. SHM remains available.

## Protocol Adapters

### Client GL Loaders

Client EGL/GL libraries belong to the selected Linux environment, not the APK.
Mesa's Wayland EGL loader normally discovers a DRM render node through compositor
feedback or `wl_drm`. Android KGSL plus Vulkan WSI does not supply that identity.
Consequently, installing a working Vulkan driver does not by itself make EGL's
default Zink path work. Software GL remains independent of this limitation.

The [ShrootKit Mesa patch](https://github.com/mekhontsev/shrootkit#graphics-profiles)
routes explicitly selected Zink through Kopper. A non-DRM EGLDevice uses the
Gallium driver's acceleration capability and physical-device UUID rather than
assuming that a swrast loader means software rendering. Hardware devices do not
advertise nonexistent DRM nodes; CPU drivers retain the software device. The
same admission path handles Wayland, X11 and surfaceless contexts. On RM11/API 36,
Termux Mesa/Turnip with this client patch
reports OpenGL 4.6 and GLES 3.2 on Adreno 840; GTK4's GL renderer and GLArea present
linear DMA-BUFs and respond to pointer input. The unmodified loader fails before
that path; forcing only `GALLIUM_DRIVER=zink` can instead produce empty SHM frames.
This is a tested client-side patch, not a bundled driver or general Mesa support
claim. Different GPUs and distribution builds require their own checks.

The [Linux installer](shroot.md#linux-installer) builds a complete,
private Linux client stack for `--gpu turnip` (Adreno/KGSL) or `--gpu panvk`
(Mali/Kbase). Each build uses one pinned archive for its Vulkan driver, Zink
(OpenGL on Vulkan) and Mesa EGL/GLX. The Kbase port presents GPU-rendered
frames through shared memory by default.
To inspect each driver's version and checksum, run these commands in the
host console with [ShrootKit](shroot.md#linux-installer) saved as `~/shrootkit`:

```sh
sh ~/shrootkit --print-mesa-source turnip
sh ~/shrootkit --print-mesa-source panvk
```

Use `--print-mesa-patch` with the same driver name to see its changes.
To [update a driver](shroot.md#graphics-drivers), resume the recipe with the
desired profile. Installing an APK alone does not rebuild Mesa.

The native Mesa recipe uses a bounded 1 GB C/C++ compiler cache per Linux environment at
`/var/cache/magicdesk/mesa/ccache`. The first build fills it; later recipes
can reuse unchanged compilations, but still link and stage a separate driver
before activation. Updating PanVK's source or build options does not invalidate
the Turnip build, and vice versa. Removing this cache costs build time, not
the installed driver. Only the trusted installer build on NixOS uses the guest cache;
ordinary sandboxed Nix builds do not need access to it.

Private Mesa libraries carry loader search paths for their own directory and
the installed prefix. GBM locates its backend through `$ORIGIN/gbm`, so moving
the stack into a Flatpak extension does not leave an inaccessible host path in
the allocator. These are build options, not an additional Mesa source patch.
Successful activation on conventional Linux distributions publishes owned Vulkan and EGL manifests in
`/etc/vulkan/icd.d` and `/etc/glvnd/egl_vendor.d`, with absolute library paths.
The private EGL manifest uses an absolute path too. This lets capability-bearing
executables, including KWin with `cap_sys_nice`, discover the same stack even
when the loader removes `LD_LIBRARY_PATH` and Vulkan ignores environment
overrides. Distribution manifests and system libraries remain untouched;
software selection removes only MagicDesk's two manifests.

The GLX patch advertises callbacks from the effective loader backend, including
when an application sets `LIBGL_KOPPER_DISABLE`. The private Mesa profile explicitly
selects Zink for both Kopper and the software-presentation frontend. Disabling
Kopper does not disable GPU rendering: the frontend can present a readback of
the GPU image. That fallback requires an actual presentation callback. Kopper's
loader-less DRI winsys advertises none, so flushing its offscreen images remains
a no-op instead of dereferencing absent loader functions. The GLX fixture checks
both GPU readback and actual X11 pixels, not just the renderer string.

On Wayland, Turnip prefers `linux-dmabuf` v3 or newer. When
that protocol is unavailable, it uses `wl_shm` if advertised by the compositor.
PanVK on Kbase uses `wl_shm` by default. In both cases the GPU still renders
the frame. For shared-memory presentation the driver waits for the image to finish
before sharing its pixels, which costs bandwidth. Turnip selects the transport
per Wayland connection for Vulkan and Zink, including a nested Weston desktop.
It does not retry a rejected DMA-BUF as SHM.

If Turnip cannot present Weston's first frame, try a separate
Wayland desktop entry with this command:

```ini
Exec=env LIBGL_KOPPER_DISABLE=true magicdesk-desktop-session weston
```

Launch it from MagicDesk so Weston receives its parent Wayland connection.
This keeps the GL compositor and Zink GPU rendering but allows a copy through
shared memory instead of a Vulkan swapchain. It costs bandwidth, so keep the
override local to the affected entry. If only a native Wayland OpenGL client
fails inside a Pixman desktop, apply the variable to that client instead.
Check the renderer and visible output: `vulkaninfo` alone cannot test either
the application's swapchain or the nested compositor.

For Vulkan X11 surfaces without DRI3, the Turnip patch uses GPU rendering
with CPU-readable presentation images when the X server supports Present.
Readback is uploaded to ordinary X pixmaps; Present completion and idle events
retain frame pacing and image ownership. This is not zero-copy presentation.
DRI3 and DMA-BUF Wayland surfaces retain their existing paths. The XCB and Xlib
fixtures exercise immediate, mailbox and FIFO presentation; SteamOS DDNet also
renders through Turnip with this path. Installing the APK alone does not update
the guest driver.

The same patch implements Turnip KGSL calibrated timestamps with
`IOCTL_KGSL_READ_CALIBRATED_TIMESTAMPS`. Extension discovery probes the selected
device: if the ioctl is unavailable or denied, neither the KHR nor EXT calibrated
timestamp extension is advertised. Ordinary GPU timestamp queries remain
available; Zink can use its queue-query fallback. This policy belongs to the
client driver, not a KWin-specific timer override in MagicDesk.

To test the EGL loader patch independently, build a separate EGL vendor
library using the exact installed Mesa version and
the environment's normal build patches (including Termux's Android-detection
patch). Select it for the test process through a private GLVND JSON file and
`__EGL_VENDOR_LIBRARY_FILENAMES`; do not replace the system vendor library.
Use `MESA_LOADER_DRIVER_OVERRIDE=zink`, the intended Vulkan ICD and no
`LIBGL_ALWAYS_SOFTWARE`. Check `eglinfo -B -p wayland`, actual pixels, input and
`WAYLAND_DEBUG=client` buffer submissions. A renderer string alone is not proof
that the client presented a frame.

### Guest Desktop Services

To run a Shroot desktop as a particular Linux user or boot its system services
alongside it, long-press its entry in **Apps** and choose **Launch options**.
See [service sessions](shroot.md#systemd-openrc-and-runit) for scope and shutdown.

`magicdesk-desktop-session` reuses an inherited D-Bus session, or creates a
private one when launched directly. When that bus belongs to a running systemd
user manager, the desktop runs in its own transient scope bound to
`graphical-session.target`. Scope lifetime supplies the dependency required by
session services such as desktop portals; closing one session does not manually
stop the shared target. OpenRC, runit and private D-Bus launches do not acquire a
systemd dependency.

The recipe's fallback Weston configuration invokes
`magicdesk-desktop-session --ready` after compositor startup to publish the child
display and audio endpoints for D-Bus activation. User and distribution Weston
configuration take precedence. A custom `[autolaunch]` program should invoke the
same ready hook before starting applications. The hook publishes only the
explicit display/audio variables, not the whole process environment.

### Flatpak GPU Drivers

Flatpak clients need a GL extension inside their runtime; host driver paths and
environment variables alone are insufficient. The private Mesa recipe installs
`magicdesk-flatpak-gl`, which first tries to reuse the selected Mesa build.
It reads installed ARM64 runtime
metadata, relocates the EGL/Vulkan manifests, and publishes Flatpak's automatically
selected local `org.freedesktop.Platform.GL.host` extension. The helper runs after
graphics setup, on desktop-session startup and through a Flatpak install/update
trigger. It can also be run manually inside the guest:

```sh
magicdesk-flatpak-gl
```

These automatic paths only publish already-built libraries; they never install
an SDK or compile a second Mesa, even when an SDK is already installed.
NixOS uses the same publisher with Nix-resolved tools and immutable output
identity. With `services.flatpak.enable`, its trigger directory retains the
distribution's triggers and adds the GL publisher for both user installations
and the system helper. The applications profile also exports this directory for
direct Shroot sessions without PAM. Nix store contents remain unchanged.
Graphics profiles share environment cleanup: reapplying or switching profiles
removes only previously owned library paths and clears the prior driver
overrides, retaining unrelated caller library paths.

Each runtime sharing a GL branch must pass a sandboxed loader/dlopen check,
including nested GBM backends, before
publication. The probe is a small shared module with no linked libc dependency;
the target runtime's loader supplies its C functions. This also permits checking
glibc runtimes from a musl distribution. Success requires the probe's explicit
completion marker, not merely a zero loader exit code.
A runtime commit change repeats admission without copying unchanged
Mesa libraries. This detects missing dependencies/symbols, not every possible
driver/runtime incompatibility. If the distribution's Mesa is incompatible
(for example, it requires a newer libc), the helper checks completed SDK
builds from the same recipe in that Flatpak installation. A build with
verified provenance can be reused after removing the SDK or the sources.
Only the chosen driver is copied into a new extension.

If no completed driver is suitable, allow a separate compilation with:

```sh
magicdesk-flatpak-gl --build-sdk
```

No host libc or binary Python modules enter that SDK build. This is optional
preparation, not part of the distribution installation or desktop launch.
It requires the retained source/build configuration from the FHS Mesa recipe.
Nix-managed Mesa does not retain that SDK build tree; an incompatible Nix output
must be replaced with a compatible Mesa build, not silently rebuilt in Flatpak.

For compilation the SDK must be installed in the same user/system installation. A missing
SDK produces its exact `flatpak install` command; run it, then repeat
`magicdesk-flatpak-gl --build-sdk`. The helper does not start nested installation transactions
from Flatpak's trigger. SDK builds retain their objects on failure and reuse a
completed prefix keyed by source/configuration and SDK deployment; changing the
compiler job count does not invalidate it. Each consuming runtime must still pass
the loader check before publication. These builds can take as long as the original
Mesa build, but they are not repeated on ordinary application launches.

If no candidate passes, preparation reports the failure and withdraws the
owned extension; independently installed `GL.host` directories are not replaced.
New Mesa builds replace the extension atomically. Old bundles remain under the
installation's `.magicdesk-gl/retired-*` directory because running sandboxes can
still use them; they are not automatically reclaimed.

The helper adds Flatpak global `unset-environment` entries for inherited host
`VK_DRIVER_FILES`, `VK_ICD_FILENAMES`, `__EGL_VENDOR_LIBRARY_FILENAMES`,
`__GLX_VENDOR_LIBRARY_NAME`, `LIBGL_DRIVERS_PATH` and `GBM_BACKENDS_PATH`.
Runtime loader discovery then selects the extension's
libraries, not inaccessible `/opt` paths. Existing explicit global driver choices,
per-app overrides and filesystem permissions remain intact. These unsets also
remain useful if the selected host GPU profile later changes.

Verify the install trigger with sandboxed Chromium and the GPU watchdog
enabled. Check WebGL pixels with Zink/Turnip, pointer input in the Wayland
window and normal exit. This checks Zink/OpenGL, not Chromium's separate
ANGLE/Vulkan Wayland output path, other runtime ABIs or document portals.

### Snap GPU Drivers

The FHS Mesa recipe also installs `magicdesk-snap-gpu`. This installs the helper,
not snapd or the content snap: preparation runs explicitly once the selected
Linux has the prerequisites. It is not an application-launch hook. Run it as root **inside the
selected Linux**, with systemd/snapd running, the application's GPU provider
and base mounted (`mesa-2404` with `core24`, or `mesa-2604` with `core26`),
and `python3` available. Only creating a new bundle requires `bubblewrap`
and `squashfs-tools`. Close GPU
Snap applications before preparation or changing the selected Mesa build:

```sh
sudo magicdesk-snap-gpu --jobs 2
```

The helper reuses the selected Mesa prefix from `/etc/magicdesk/mesa-prefix`.
For each supported installed provider it checks the libraries with that base's
actual loader, then packs a matching local content snap. Apps using different
generations can coexist. Use `snap connections APP` to see which provider an
app uses; `--provider mesa-2604`, for example, prepares just that provider.
No Mesa or browser rebuild is performed. `--build-only` packages without installing or changing
connections; `--prefix PATH` selects another completed recipe build explicitly.

The local snap connects to the official provider's matching `kernel-gpu`
plug. Its component monitor publishes the driver, and applications retain their
usual `gpu-2404` or `gpu-2604` connection. This follows the provider's
[kernel GPU content contract](https://github.com/canonical/mesa-2404), not a
Firefox-specific mount or runtime exception. Absolute host driver paths are
replaced with paths inside the mounted content. The helper will not replace an
already connected third-party provider. A bounded inotify wait checks the
monitor's publication marker; starting its service alone is not success.
If the requested content is not yet published, preparation restarts the monitor
through snapd so it acquires the updated content mount. An unchanged, already
published bundle does not restart the service.

`snap install --dangerous` here admits the locally built unsigned driver package;
it does not request classic/devmode or disable the application's seccomp sandbox.
Shroot's existing AppArmor limitations still apply. Re-run preparation after
changing Mesa or the base/provider revision. Matching installed content
does not require a cached package. A cached package can be installed without
rebuilding it. Remove the override with
`sudo snap disconnect mesa-2404:kernel-gpu-2404 magicdesk-gpu-2404:kernel-gpu-2404`
(use `2604` for both names on core26) and restart the applications.

Check the application inside its own snap with a fresh and a reused profile.
Verify WebGL pixels, keyboard and pointer input, downloads, file selection and
normal exit. Vulkan enumeration alone does not verify presentation, video
decoding or Firefox's native compositor. Each Mesa/base combination must pass
ABI admission; copying libraries does not resolve a glibc version mismatch.

### Server Composition

The installer's optional KWin patch is a Linux client-side nested-compositor
adapter. It accepts DMA-BUF v3 format/modifier events without inventing a DRM
device. A Wayland EGL display and linear DMA-heap allocator feed KWin's existing
`EglSwapchain`; the normal DRM/GBM path remains independent. The adapter tests
allocation, EGL image import and synchronization before it accepts a renderer.
Its nested Wayland server publishes v3 import formats without DRM feedback.
Internal Qt windows use the backend's allocator rather than assuming GBM.
DRM syncobj and DMA-BUF screencasting require an actual DRM device.
DMA-BUF reservation fences cover output reuse and sampled client buffers.
With Turnip, fence waits are queued on the GPU. KWin 6.8 can use the same
linear buffers with a software EGL device: when it cannot export native fences,
it waits for incoming sync files and finishes its own rendering before handoff.
This does not put CPU waits on the accelerated path.
Software composition remains selectable in the Linux installer. These changes
do not alter MagicDesk's renderer identity, Android hosts or display ownership.
An unavailable forced OpenGL backend fails startup with a nonzero exit status;
it does not silently start a QPainter workspace.

On Ubuntu 26.04 ARM64 with KWin 6.6.7, a nested Plasma desktop reports
OpenGL 4.6 through Zink/Turnip on Adreno 840 (Mesa 26.3.1). This is the
compositor's own renderer, reported by `org.kde.KWin.supportInformation`
after Plasma Shell starts, not the renderer of a separate test application.
On NixOS 26.11, the same KWin 6.8.4 build runs Plasma Wayland with either
Zink/Turnip on Adreno 840 or llvmpipe. Both sessions reported OpenGL ES 3.2
with Mesa 26.3.1 and presented a nested Wayland client.

X11's native `LorieGraphics` contract receives a host-owned implementation from
`x11-runtime`. The engine owns X protocol, output selection, window families and
Present ordering; it does not know Java classes or MagicDesk placement. Its
shared pixel mutex covers producer access through rendering completion. Android
buffer acquisition and presentation occur outside that mutex. Present serials
are acknowledged only after reading their source buffers has completed. A
missing registration waits for the registration event without consuming the
queued copy. Output snapshots reuse storage rather than allocate every frame.

The optional X11 EXA linear-DMA-BUF copy accelerator remains a separate
producer-side operation. It writes X pixmaps and falls back to Xorg CPU copies;
it is not a second window compositor or Android presentation path.
X11's DRI3 export additionally promotes private CPU pixmaps to live linear
DMA-heap storage when a client requests it. The X engine owns this allocation,
row-stride publication and CPU cache synchronization; the shared renderer still
borrows buffers through its existing interfaces. Export does not inspect private
Android hardware-buffer handles or require a DRM render node.

Wayland implements wlroots' renderer and allocator interfaces. The
[Android build patches](wayland.md#build) do not replace those interfaces.
SHM clients are uploaded into textures; composition targets retained
HardwareBuffers. Linear DMA-BUF clients use the optional GPU transfer importer.
Client GL/Vulkan acceleration and compositor acceleration are separate
capabilities; an advertised layout still requires a compatible client allocation.

`HostedFrame` carries a HardwareBuffer with an acquire sync-fd across Binder,
or a sealed RGBA memfd for software-only storage. One outstanding frame per
output limits producer work. The wlroots buffer remains locked until the host
finishes reading it. `HostedFramePresenter` owns the Android output worker,
generation checks and imported-buffer cache. Within a producer, a serial
identifies each allocation across repeated Binder deliveries, independent
of descriptor numbers, dimensions or the address of a wrapper. The presenter
draws the source into Android's swapchain; this is a GPU copy, not direct
scanout or CPU readback. Android's WSI
acquire fence is waited on that worker; it is not exported as a cross-process
semaphore. Session control and input remain independent of the output queue.

## Completion And Failure

Sync-fd export distinguishes an already completed operation from descriptor
duplication failure. A timeout does not authorize buffer reuse. Queued resources
remain retained through completion or device teardown; device loss cannot race
a CPU fallback against submitted GPU work. The software backend can be selected
explicitly in native fixtures and is used when Vulkan initialization is unavailable.
Output failures reject their presentation receipt rather than granting input
admission without pixels. Renderer teardown records backend/frame counters for
diagnosis without per-frame logging.

## Validation

Passive-report fixtures cover absent declarations, level zero, persisted per-protocol
observations, stale firmware, bounded text and storage failures. Native fixtures
assert that reading startup metadata makes no further Vulkan calls and that explicit
software mode never loads Vulkan. Android 16 checks cover X11 and Wayland startup
records in both modes, including retention after session closure.

### Desktop viewers

With managed Desktop off, check Termux X11 (GTK) and Wayland (nested
Weston) on a virtual display. Open two viewers for the same session,
disconnect and reconnect, move a viewer to the phone and switch to
offscreen rendering and back. Removing a separate output must leave the
virtual source live. Test physical HDMI disconnection separately.

### Android windows inside Linux

Use the privileged service with a full X11 or Wayland desktop. Android 16
coverage includes native Termux (Xfwm and Weston) and Ubuntu (X11 and Plasma
Wayland) under UID 2000. Check:

- Launch by name and icon from the session menu. Open concurrent windows,
  minimize and reactivate one, and return a borrowed task with its state intact.
- Open a link through a temporary task of the same app. Verify that the
  original task resumes in the same Linux window. Close during the handoff
  and check that the task returns and its private display disappears.
- Start in fullscreen, toggle with F11 and confirm reuse of the same task.
  Resizing must change task bounds without replacing the document or changing
  text size. Reopen the viewer on the phone after detaching a wired output.
- Copy plain text both ways. Drop a file into Android without changing the
  clipboard and verify the contents of a file dropped back into Linux. Check
  cancellation, missing read grants and release inside the Android window.

The X11 3840x2160 case uses an oversized window, not a physical 4K monitor.
Injected input does not establish physical mouse behavior. Immersive requests
depend on firmware. Testing the API 30-33 `Messenger` handshake on Android 16
does not qualify those Android releases.

### Offscreen rendering

Offscreen checks on RM11 / Android 16 cover Termux X11 and Wayland,
Alpine/Shroot and Ubuntu/PRoot clients, captured frames, pointer and keyboard
input, client close confirmation and cancellation, and Wayland handoff to a
virtual-display viewer and back without restarting the client. Unit fixtures
cover pixel strides, size limits, session closure and input release after
errors. A SteamOS Shell Plasma session exercises browser, editor, portal
and process-tree shutdown, not sustained performance. API 34 offscreen
graphics still need device coverage.

### Rendering and transport

Native fixtures compare GPU/software colors, partial updates, RGBA/BGRA imports,
clipping, blending, lifetime and transforms. The Wayland renderer fixture compares
its results to wlroots' Pixman implementation. Android instrumentation checks the
cross-UID frame path, visible pixels, input, transparency and Surface replacement.
Desktop self-tests do not replace these checks. Device coverage on one Android
release is not proof of compatibility on another.

The Vulkan enumeration fixture substitutes loader responses to check count-first
startup, empty lists, changing counts, partial results, errors and resource cleanup.
It does not emulate firmware crashes inside the loader or driver.

The Android `graphics-dmabuf-test` fixture uses separate producer and consumer
Vulkan devices, GPU-written linear buffers, nonzero offsets, padded rows and all
four formats. It queues producer overwrites before waiting for consumer readback
to exercise acquire/release synchronization, and checks invalid-FD rejection,
structured import errors and retained-buffer lifetime. Test-owned imports also
exercise a CPU suffix, fully staged small images, deferred/cancelled submissions
and nonblocking submission of an independent output while a producer is gated.
Readback fixtures cover software/GPU pixels, target reuse, replacement and
cancellation before producer completion. Its default capability skip is distinct from a pass;
`--required` makes unavailable DMA-BUF support a test failure.

`graphics-dmabuf-explicit-test` checks a possible synchronization transport,
not an enabled compositor fallback. Before either Vulkan device is created,
seccomp denies the two Linux 6.0 DMA-BUF sync-file ioctls. Two processes then
exchange real buffer and `SYNC_FD` descriptors over `SCM_RIGHTS`. GPU gates
check both acquire ordering and queued reuse before reader completion; CPU
readback verifies all 64 frames. Polling the DMA-BUF itself is observed separately:
it can report ready while the explicit GPU fences remain pending. Neither
that observation nor CPU cache synchronization replaces a missing dependency.

By default both processes use the production Android Vulkan device. Optional
`MDG_TEST_PRODUCER_VULKAN` and `MDG_TEST_CONSUMER_VULKAN` absolute loader paths
select test-only headless devices, allowing Mesa/Turnip interoperability checks
without requiring Android surface extensions from the Linux-oriented loader.
Set `VK_DRIVER_FILES` for that loader as usual; these variables have no effect
outside this fixture. The native-device variant supports `--required` as above.

Exercise both directions between Android and Turnip as well as matching
drivers. Denying ioctls does not validate a physical device on another
kernel, cross-UID permissions, Flatpak or a Wayland protocol. An explicit
transport needs per-commit acquire fences and consumer completion/reuse
ownership across every participating client and compositor. The sync-file
protocol alone does not serve clients expecting `linux-drm-syncobj-v1`.
Chromium also has a
[worker-fence-wait fallback](https://github.com/chromium/chromium/blob/156.0.8078.47/ui/ozone/platform/wayland/gpu/gbm_surfaceless_wayland.cc#L174),
but that alone does not establish the receiver's completion contract or remove
Zink's shared-buffer implicit-fence dependency.

`graphics-dmabuf-lease-test` checks completion-owned imports with native ioctls,
missing-ioctl errors and permission denial. It covers exact pixels, cancellation,
GPU-gated submission, readback cancellation and balanced ownership. Native
imports invoke no lease/completion notification callbacks. The Mesa helper test
checks the native single-ioctl path, interrupted waits, actual completion,
invalid descriptors and failure propagation. For end-to-end coverage, deny the
bridge in both client and compositor. Check cold start, animation, video
playback, reload and normal exit in sandboxed Chromium on Alpine and Debian.

`wayland-dmabuf-test` exercises protocol advertisement, asynchronous/immediate
creation, invalid requests, all four GPU-produced formats, scene retention,
release and destruction of client protocol objects. Its software case checks
that no unsupported global is exposed. Its completion-owned case stalls the GPU,
requires Wayland roundtrips to continue, then checks idle buffer release only
after GPU completion and event-loop-before-renderer destruction.
Android instrumentation accepts
`-e dmabuf true` with `wayland-window-test` to verify GPU-produced client pixels
through the compositor, cross-UID transport and Android Surface, with input and
closure through the same host contracts as SHM clients.

The Android-only `graphics-native-handle-test` probes the optional VNDK
`AHardwareBuffer_createFromHandle` entry point without adding a production
dependency on it. A separate process sends Android allocation metadata, native
handle FDs and a producer fence. The consumer clones the handle, closes the
received FDs, releases the AHardwareBuffer wrapper and verifies GPU/software
sampling after the producer exits, for RGBA, RGBX and BGRA. Missing entry points
return the explicit capability-skip status 77; failed imports or pixels fail.

MagicDesk does not advertise `android_wlegl`. Its
[protocol](https://github.com/libhybris/libhybris/blob/master/hybris/platforms/common/wayland-android.xml)
transports Android allocation metadata but has no acquire/release-fence messages.
A production adapter needs a compatible client allocator and completion-safe
buffer recycling, not only a successful handle import. Recipe Mesa clients use
the existing linear DMA-BUF path; an Android native-handle protocol alone does
not change their allocations. The private import capability is defined by
[AOSP's VNDK contract](https://android.googlesource.com/platform/frameworks/native/+/refs/heads/main/libs/nativewindow/include/vndk/hardware_buffer.h),
not guaranteed by Android API level or vendor identity.
