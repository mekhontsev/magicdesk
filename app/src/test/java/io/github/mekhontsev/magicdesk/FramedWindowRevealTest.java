package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/**
 * While Desktop frames windows, a window appears in its frame: a launched window is shown framed
 * from hidden, at its content bounds from the start, and a restored or maximized window is framed
 * where it is or, from a fullscreen plane, enters a root whose frame started hidden. A window
 * entering fullscreen lets go of its frame at once. Android's own presentation remains the
 * fallback when Desktop does not frame windows or a frame fails.
 */
public final class FramedWindowRevealTest {
    private static final String STUBS = """
            static final class Rect {
                final int left, top, right, bottom;
                Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                Rect(Rect r) { this(r.left, r.top, r.right, r.bottom); }
                boolean isEmpty() { return right <= left || bottom <= top; }
                @Override public boolean equals(Object o) {
                    return o instanceof Rect r && r.left == left && r.top == top
                            && r.right == right && r.bottom == bottom;
                }
                @Override public int hashCode() { return left * 31 + top; }
                @Override public String toString() { return left + "," + top + "," + right + "," + bottom; }
            }
            record WindowFrameGeometry(int title, int border) {
                static final WindowFrameGeometry NONE = new WindowFrameGeometry(0, 0);
            }
            static final class FrameworkTaskSnapshot {
                static final int WINDOWING_MODE_FREEFORM = 5;
                static final int WINDOWING_MODE_MULTI_WINDOW = 6;
            }
            static final class DesktopTaskDensity { static final int UNCHANGED = 0; }
            static final class ShellWindowTransitionExecutor { enum SystemTransition { OPEN, CHANGE } }
            static final class Log { static void w(String tag, String message, Throwable error) { } }
            static final String TAG = "test";
            static final List<String> log = new ArrayList<>();
            static final class ShellTaskLauncher {
                interface WindowReveal {
                    Rect launchBounds();
                    int windowingMode();
                    int reveal(int displayId, int taskId) throws ReflectiveOperationException;
                }
                static WindowReveal androidWindow(Object service, Rect bounds, int density,
                        boolean captionless) {
                    final int mode = captionless ? 6 : 5;
                    return new WindowReveal() {
                        public Rect launchBounds() { return new Rect(bounds); }
                        public int windowingMode() { return mode; }
                        public int reveal(int displayId, int taskId) {
                            log.add("android " + taskId + " mode=" + mode + " at " + bounds
                                    + " dpi=" + density);
                            return mode;
                        }
                    };
                }
            }
            static final class ShellWindowFrames {
                WindowFrameGeometry style;
                Rect workArea;
                boolean fail;
                final Set<Integer> framed = new HashSet<>();
                WindowFrameGeometry style() { return style; }
                boolean isFramed(int taskId) { return framed.contains(taskId); }
                WindowFrameGeometry geometryAt(Rect window, WindowFrameGeometry geometry) {
                    if (geometry != null) return geometry;
                    return window.equals(workArea) ? new WindowFrameGeometry(style.title(), 0) : style;
                }
                static Rect content(Rect w, WindowFrameGeometry g) {
                    return new Rect(w.left + g.border(), w.top + g.title(), w.right - g.border(),
                            w.bottom - g.border());
                }
                void frame(int displayId, int taskId, Rect window, WindowFrameGeometry geometry,
                        int density, ShellWindowTransitionExecutor.SystemTransition transition)
                        throws ReflectiveOperationException {
                    if (fail) throw new IllegalStateException("frame failed");
                    log.add("frame " + taskId + " at " + window + " " + geometry + " dpi=" + density
                            + " " + transition);
                }
                static final class Prepared {
                    final int taskId;
                    final Rect window;
                    final WindowFrameGeometry geometry;
                    Prepared(int taskId, Rect window, WindowFrameGeometry geometry) {
                        this.taskId = taskId; this.window = window; this.geometry = geometry;
                    }
                    Object parentToken() { return "content" + taskId; }
                    Rect content() { return ShellWindowFrames.content(window, geometry); }
                }
                Prepared prepare(int displayId, int taskId, Rect window, WindowFrameGeometry geometry)
                        throws ReflectiveOperationException {
                    if (fail) throw new IllegalStateException("frame failed");
                    log.add("prepare " + taskId + " at " + window + " " + geometry);
                    return new Prepared(taskId, window, geometryAt(window, geometry));
                }
                void attach(Prepared prepared) throws ReflectiveOperationException {
                    log.add("attach " + prepared.taskId);
                    framed.add(prepared.taskId);
                }
                void discard(Prepared prepared) throws ReflectiveOperationException {
                    log.add("discard " + prepared.taskId);
                }
                boolean releaseFails;
                boolean release(int taskId) throws ReflectiveOperationException {
                    if (releaseFails) throw new IllegalStateException("release failed");
                    if (!framed.remove(taskId)) return false;
                    log.add("release " + taskId);
                    return true;
                }
            }
            static final class FullscreenTaskArea {
                final Set<Integer> planes = new HashSet<>();
                boolean restores = true;
                boolean enters = true;
                boolean ownsFullscreenTask(int taskId) { return planes.contains(taskId); }
                boolean restoreTask(Object service, int displayId, int taskId, Rect bounds,
                        int density, int mode, Object target) {
                    log.add("restore " + taskId + " mode=" + mode + " at " + bounds + " dpi=" + density
                            + (target == null ? "" : " into " + target));
                    return restores;
                }
                boolean beginFullscreen(Object service, int displayId, int taskId, boolean refresh,
                        int density) {
                    log.add("fullscreen " + taskId + " dpi=" + density);
                    if (enters) planes.add(taskId);
                    return enters;
                }
                boolean beginAppFullscreen(Object service, int displayId, int taskId, Rect restore,
                        boolean refresh, int density) {
                    log.add("app fullscreen " + taskId + " from " + restore + " dpi=" + density);
                    if (enters) planes.add(taskId);
                    return enters;
                }
            }
            static final class ShellDesktopTaskOwnership { void markDesktop(int taskId) { } }
            static final class ShellDesktopFocusController {
                interface FocusTransfer extends AutoCloseable { @Override void close(); }
                FocusTransfer beginFocusTransfer() { return () -> { }; }
            }
            final ShellWindowFrames mWindowFrames = new ShellWindowFrames();
            final ShellDesktopTaskOwnership mDesktopOwnership = new ShellDesktopTaskOwnership();
            final FullscreenTaskArea mFullscreenTaskArea = new FullscreenTaskArea();
            final ShellDesktopFocusController mFocusController = new ShellDesktopFocusController();
            final Object mService = new Object();
            final int mConfiguredDisplayId = 7;
            final boolean mClosed = false;
            final List<String> failures = new ArrayList<>();
            void reportFrameFailure(int taskId, Throwable error) {
                failures.add(taskId + ": " + error.getMessage());
            }
            interface Callback { void onObserverError(String message); }
            final Callback mCallback = message -> failures.add(message);
            void callCallback(Runnable call) { call.run(); }
            static String usefulMessage(Throwable error) { return error.getMessage(); }
            boolean refreshFullscreenCaption() { return false; }
            void reportDesktopTaskOwnership() { }
            void retainDesktopWindows() { log.add("retain"); }
            boolean placeFramedWindow(int displayId, int taskId, Rect bounds, WindowFrameGeometry frame) {
                log.add("place " + taskId + " at " + bounds + " " + frame);
                return true;
            }
            static final Rect WINDOW = new Rect(100, 100, 900, 700);
            static final Rect WORK = new Rect(0, 72, 3392, 2280);
            static final WindowFrameGeometry STYLE = new WindowFrameGeometry(40, 8);
            static Fixture framing() {
                Fixture observer = new Fixture();
                observer.mWindowFrames.style = STYLE;
                observer.mWindowFrames.workArea = WORK;
                log.clear();
                return observer;
            }
            """;

    private static String observer() throws Exception {
        return RuntimeSourceFixture.methods("ShellTaskObserver",
                "windowReveal", "shownWindow", "showFramedWindow", "restoreFullscreenTask",
                "maximizeCaptionlessTask", "isFramedWindow", "releaseFullscreenFrame",
                "beginFullscreenTask", "beginAppFullscreenTask");
    }

    @Test public void aLaunchedWindowAppearsInItsFrame() throws Exception {
        RuntimeSourceFixture.verify(STUBS + observer() + """
                public static void verify() throws Exception {
                    Fixture observer = framing();
                    ShellTaskLauncher.WindowReveal reveal = observer.windowReveal(WINDOW, 320, false);
                    // The application starts at its content bounds; showing the frame resizes nothing.
                    check(reveal.launchBounds().equals(new Rect(108, 140, 892, 692)),
                            "launch bounds " + reveal.launchBounds());
                    check(reveal.windowingMode() == 6, "launch mode " + reveal.windowingMode());
                    check(reveal.reveal(7, 42) == 6, "shown mode");
                    // The window waits behind HOME until it shows: it is kept from recents
                    // trimming before its frame, another task, starts.
                    check(log.equals(List.of("retain",
                            "frame 42 at 100,100,900,700 null dpi=320 OPEN")), "reveal: " + log);

                    observer = framing();
                    reveal = observer.windowReveal(WORK, 320, true);
                    check(reveal.launchBounds().equals(WORK), "a captionless window has no frame");
                    reveal.reveal(7, 43);
                    check(log.equals(List.of("retain", "frame 43 at 0,72,3392,2280 "
                            + WindowFrameGeometry.NONE + " dpi=320 OPEN")), "maximized: " + log);

                    observer = framing();
                    reveal = observer.windowReveal(WORK, 320, false);
                    check(reveal.launchBounds().equals(new Rect(0, 112, 3392, 2280)),
                            "a maximized window with a title bar has no border: " + reveal.launchBounds());
                }
                """);
    }

    @Test public void aLaunchedWindowFallsBackToAndroidWhenItCannotBeFramed() throws Exception {
        RuntimeSourceFixture.verify(STUBS + observer() + """
                public static void verify() throws Exception {
                    Fixture observer = new Fixture();
                    log.clear();
                    ShellTaskLauncher.WindowReveal reveal = observer.windowReveal(WINDOW, 320, true);
                    check(reveal.launchBounds().equals(WINDOW) && reveal.windowingMode() == 6,
                            "without frames Android shows the window");
                    check(reveal.reveal(7, 42) == 6 && log.equals(List.of("retain",
                            "android 42 mode=6 at 100,100,900,700 dpi=320")), "android: " + log);

                    observer = framing();
                    observer.mWindowFrames.fail = true;
                    reveal = observer.windowReveal(WINDOW, 320, false);
                    check(reveal.reveal(7, 44) == 5, "a failed frame shows the window freeform");
                    check(log.equals(List.of("retain",
                            "android 44 mode=5 at 100,100,900,700 dpi=320")), "fallback: " + log);
                    check(observer.failures.equals(List.of("44: frame failed")),
                            "failure: " + observer.failures);
                }
                """);
    }

    @Test public void aRestoredOrMaximizedWindowIsFramedWithoutAndroidsCaption() throws Exception {
        RuntimeSourceFixture.verify(STUBS + observer() + """
                public static void verify() throws Exception {
                    Fixture observer = framing();
                    check(observer.restoreFullscreenTask(7, 42, WINDOW, 320), "restore");
                    check(log.equals(List.of("frame 42 at 100,100,900,700 null dpi=320 CHANGE")),
                            "a window is framed where it is: " + log);

                    observer = framing();
                    observer.mFullscreenTaskArea.planes.add(42);
                    check(observer.restoreFullscreenTask(7, 42, WINDOW, 320), "restore from plane");
                    check(log.equals(List.of("prepare 42 at 100,100,900,700 null",
                            "restore 42 mode=6 at 108,140,892,692 dpi=320 into content42", "attach 42")),
                            "a fullscreen task does not leave its plane straight into its frame: " + log);

                    observer = framing();
                    observer.mFullscreenTaskArea.planes.add(42);
                    check(observer.maximizeCaptionlessTask(7, 42, WORK, 320), "maximize from plane");
                    check(log.equals(List.of("prepare 42 at 0,72,3392,2280 " + WindowFrameGeometry.NONE,
                            "restore 42 mode=6 at 0,72,3392,2280 dpi=320 into content42", "attach 42")),
                            "a fullscreen task is not maximized into its frame: " + log);

                    observer = framing();
                    observer.mWindowFrames.framed.add(42);
                    observer.mFullscreenTaskArea.planes.add(42);
                    check(observer.restoreFullscreenTask(7, 42, WINDOW, 320), "restore a stale frame");
                    check(log.get(0).equals("prepare 42 at 100,100,900,700 null"),
                            "a frame the window left for a plane was placed: " + log);

                    observer = framing();
                    check(observer.maximizeCaptionlessTask(7, 42, WORK, 320), "maximize");
                    check(log.equals(List.of("frame 42 at 0,72,3392,2280 "
                            + WindowFrameGeometry.NONE + " dpi=320 CHANGE")), "maximize: " + log);

                    observer = framing();
                    observer.mWindowFrames.framed.add(42);
                    observer.restoreFullscreenTask(7, 42, WINDOW, 320);
                    observer.maximizeCaptionlessTask(7, 42, WORK, 320);
                    check(log.equals(List.of("place 42 at 100,100,900,700 null",
                            "place 42 at 0,72,3392,2280 " + WindowFrameGeometry.NONE)),
                            "a framed window is placed: " + log);
                }
                """);
    }

    @Test public void androidPresentsWindowsThatAreNotFramed() throws Exception {
        RuntimeSourceFixture.verify(STUBS + observer() + """
                public static void verify() throws Exception {
                    Fixture observer = new Fixture();
                    log.clear();
                    observer.restoreFullscreenTask(7, 42, WINDOW, 320);
                    observer.maximizeCaptionlessTask(7, 42, WORK, 320);
                    check(log.equals(List.of("restore 42 mode=5 at 100,100,900,700 dpi=320",
                            "restore 42 mode=6 at 0,72,3392,2280 dpi=320")),
                            "without frames: " + log);

                    observer = framing();
                    observer.mWindowFrames.fail = true;
                    observer.restoreFullscreenTask(7, 42, WINDOW, 320);
                    check(log.equals(List.of("restore 42 mode=5 at 100,100,900,700 dpi=320")),
                            "a failed frame leaves Android's caption: " + log);
                    check(observer.failures.equals(List.of("42: frame failed")), "reported");

                    observer = framing();
                    observer.mFullscreenTaskArea.planes.add(42);
                    observer.mFullscreenTaskArea.restores = false;
                    check(!observer.restoreFullscreenTask(7, 42, WINDOW, 320), "plane restore failed");
                    check(log.equals(List.of("prepare 42 at 100,100,900,700 null",
                            "restore 42 mode=6 at 108,140,892,692 dpi=320 into content42", "discard 42",
                            "restore 42 mode=5 at 100,100,900,700 dpi=320")),
                            "a task that cannot leave its plane kept a frame: " + log);
                    check(observer.failures.isEmpty(), "a plane failure was reported as a frame's");

                    observer = framing();
                    observer.mFullscreenTaskArea.planes.add(42);
                    observer.mWindowFrames.fail = true;
                    observer.restoreFullscreenTask(7, 42, WINDOW, 320);
                    check(log.equals(List.of("restore 42 mode=5 at 100,100,900,700 dpi=320")),
                            "a frame that could not start kept the task in its plane: " + log);
                    check(observer.failures.equals(List.of("42: frame failed")), "reported");

                    observer = framing();
                    check(observer.restoreFullscreenTask(3, 42, WINDOW, 320), "other display");
                    check(log.equals(List.of("restore 42 mode=5 at 100,100,900,700 dpi=320")),
                            "another display's window is not framed here: " + log);
                }
                """);
    }

    @Test public void aWindowEnteringFullscreenLetsGoOfItsFrameAtOnce() throws Exception {
        RuntimeSourceFixture.verify(STUBS + observer() + """
                public static void verify() throws Exception {
                    Fixture observer = framing();
                    observer.mWindowFrames.framed.add(42);
                    check(observer.beginFullscreenTask(7, 42, 320), "fullscreen");
                    check(log.equals(List.of("fullscreen 42 dpi=320", "release 42")),
                            "the frame waited for a task sample: " + log);

                    observer = framing();
                    observer.mWindowFrames.framed.add(42);
                    check(observer.beginAppFullscreenTask(7, 42, WINDOW, 320), "app fullscreen");
                    check(log.equals(List.of("app fullscreen 42 from 100,100,900,700 dpi=320",
                            "release 42")), "an application's fullscreen kept the frame: " + log);

                    observer = framing();
                    observer.mWindowFrames.framed.add(42);
                    observer.mFullscreenTaskArea.enters = false;
                    check(!observer.beginFullscreenTask(7, 42, 320), "failed fullscreen");
                    check(log.equals(List.of("fullscreen 42 dpi=320"))
                            && observer.mWindowFrames.framed.contains(42),
                            "a window that stayed lost its frame: " + log);

                    observer = framing();
                    observer.mWindowFrames.framed.add(42);
                    observer.mWindowFrames.releaseFails = true;
                    check(observer.beginFullscreenTask(7, 42, 320),
                            "a frame that could not go undid fullscreen");
                    check(observer.failures.equals(List.of("could not release window frame 42: release failed")),
                            "reported: " + observer.failures);
                }
                """);
    }
}
