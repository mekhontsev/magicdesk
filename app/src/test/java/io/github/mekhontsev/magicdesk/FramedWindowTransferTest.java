package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/**
 * A running task that moves from another display to a Desktop that frames its windows arrives in
 * its frame: the frame waits hidden on the Desktop's display, and the transfer that moves the
 * task shows it there, so the task never appears as a freeform window with Android's caption. The
 * Desktop's observer, which owns the frames, claims the task as one of its windows and reports the
 * transfer as the transfer command does. A Desktop that does not frame windows keeps the freeform
 * transfer.
 */
public final class FramedWindowTransferTest {
    private static final String RECT = """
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
            static final List<String> log = new ArrayList<>();
            static final Rect WINDOW = new Rect(100, 100, 900, 700);
            """;

    private static final String FRAMES = RECT + """
            static final class DesktopTransitionSurfaceProbe {
                static final class Reference { }
                static final class Result { }
            }
            static final class Root {
                final Object token;
                Root(Object token) { this.token = token; }
            }
            static final class Prepared {
                final Root root = new Root("window root");
                final Rect window;
                final WindowFrameGeometry geometry;
                Prepared(Rect window, WindowFrameGeometry geometry) {
                    this.window = window;
                    this.geometry = geometry;
                }
                Object parentToken() { return "content root"; }
                Rect content() {
                    return new Rect(window.left + geometry.border(), window.top + geometry.title(),
                            window.right - geometry.border(), window.bottom - geometry.border());
                }
            }
            static String failure;
            static final DesktopTransitionSurfaceProbe.Result OBSERVED =
                    new DesktopTransitionSurfaceProbe.Result();
            static final class TaskDisplayAreaLaunchCommand {
                static DesktopTransitionSurfaceProbe.Result moveExistingTaskIntoWindow(
                        Object service, int taskId, int sourceDisplayId, int targetDisplayId,
                        Rect bounds, Object parentToken, Object windowToken,
                        DesktopTransitionSurfaceProbe.Reference reference, int densityDpi)
                        throws ReflectiveOperationException {
                    log.add("move " + taskId + " " + sourceDisplayId + "->" + targetDisplayId
                            + " into " + parentToken + " at " + bounds + " raising " + windowToken
                            + " dpi=" + densityDpi);
                    if (failure != null) throw new IllegalStateException(failure);
                    return OBSERVED;
                }
            }
            final Object mService = new Object();
            Prepared prepare(int displayId, int taskId, Rect window, WindowFrameGeometry geometry) {
                final WindowFrameGeometry shown = geometry == null
                        ? new WindowFrameGeometry(40, 8) : geometry;
                log.add("prepare " + taskId + " on " + displayId + " at " + window + " " + shown);
                return new Prepared(window, shown);
            }
            void attach(Prepared prepared) throws ReflectiveOperationException { log.add("attach"); }
            void discard(Prepared prepared) throws ReflectiveOperationException {
                log.add("discard");
            }
            """;

    private static final String OBSERVER = RECT + """
            static final class DesktopTransitionSurfaceProbe {
                static final class Reference {
                    final String text;
                    Reference(String text) { this.text = text; }
                    static Reference parse(String[] args, int offset) {
                        return new Reference(String.join(" ",
                                Arrays.copyOfRange(args, offset, args.length)));
                    }
                }
                static final class Result { }
            }
            static final class ShellWindowFrames {
                WindowFrameGeometry style;
                RuntimeException failure;
                WindowFrameGeometry style() { return style; }
                DesktopTransitionSurfaceProbe.Result transfer(int displayId, int taskId,
                        int sourceDisplayId, Rect window, WindowFrameGeometry geometry,
                        int densityDpi, DesktopTransitionSurfaceProbe.Reference reference)
                        throws ReflectiveOperationException {
                    log.add("transfer " + taskId + " " + sourceDisplayId + "->" + displayId
                            + " at " + window + " " + geometry + " dpi=" + densityDpi
                            + (reference == null ? "" : " sampling " + reference.text));
                    if (failure != null) throw failure;
                    return new DesktopTransitionSurfaceProbe.Result();
                }
            }
            static final class ShellDesktopTaskOwnership {
                void beginArrival(int taskId) { log.add("claim " + taskId); }
                void finishArrival(int taskId, boolean arrived) {
                    log.add((arrived ? "keep " : "forget ") + taskId);
                }
            }
            static final class ShellDesktopFocusController {
                interface FocusTransfer extends AutoCloseable { @Override void close(); }
                FocusTransfer beginFocusTransfer() { return () -> log.add("focus settled"); }
            }
            static final class TaskDisplayAreaLaunchCommand {
                static String moveReport(int taskId, DesktopTransitionSurfaceProbe.Result result) {
                    return "task-freeform-move=" + taskId;
                }
            }
            static boolean arrived;
            static final class HiddenTaskApi {
                static Object findTask(Object service, int displayId, int taskId)
                        throws ReflectiveOperationException {
                    return arrived ? new Object() : null;
                }
            }
            final ShellWindowFrames mWindowFrames = new ShellWindowFrames();
            final ShellDesktopTaskOwnership mDesktopOwnership = new ShellDesktopTaskOwnership();
            final ShellDesktopFocusController mFocusController = new ShellDesktopFocusController();
            final Object mService = new Object();
            final int mConfiguredDisplayId = 7;
            boolean mClosed;
            void reportDesktopTaskOwnership() { log.add("report ownership"); }
            void retainDesktopWindows() { log.add("retain"); }
            static String usefulMessage(Throwable error) { return error.getMessage(); }
            static Fixture framing() {
                final Fixture observer = new Fixture();
                observer.mWindowFrames.style = new WindowFrameGeometry(40, 8);
                log.clear();
                return observer;
            }
            static String refusal(Fixture observer, int displayId, int sourceDisplayId) {
                try {
                    observer.transferWindowedTask(displayId, 42, sourceDisplayId, WINDOW, 320,
                            false, null);
                    return "transferred";
                } catch (IllegalArgumentException | IllegalStateException error) {
                    return error.getMessage();
                }
            }
            """;

    private static final String TRANSFER = RECT + """
            record WindowFraming(WindowFrameGeometry style, boolean decided) { }
            static final class DesktopTransitionSurfaceProbe { static final class Reference { } }
            static final Map<Integer, WindowFraming> framings = new HashMap<>();
            static final class MagicDeskRuntime {
                static WindowFraming windowFraming(int displayId) { return framings.get(displayId); }
                static String transferWindowedTask(int displayId, int taskId, int sourceDisplayId,
                        Rect bounds, DesktopTransitionSurfaceProbe.Reference reference,
                        int densityDpi) {
                    log.add("framed " + taskId + " " + sourceDisplayId + "->" + displayId
                            + " at " + bounds + " dpi=" + densityDpi);
                    return "task-freeform-move=" + taskId;
                }
            }
            static final class ShellAccess {
                static String run(String command) {
                    log.add("run " + command);
                    return "task-freeform-move=42";
                }
            }
            static String createFreeformCommand(int taskId, int sourceDisplayId,
                    int targetDisplayId, Rect bounds,
                    DesktopTransitionSurfaceProbe.Reference reference, int densityDpi) {
                return "freeform " + taskId + " " + sourceDisplayId + "->" + targetDisplayId;
            }
            static void requireTransfer(int taskId, int sourceDisplayId, int targetDisplayId) { }
            static void requireDesktopTarget(int targetDisplayId) { }
            static void requireFreeformBounds(Rect bounds) { }
            """;

    private static final String FRAMED = RECT + """
            static final class ShellWindowTransitionExecutor { enum SystemTransition { OPEN, CHANGE } }
            static final class Frame {
                final int displayId;
                Rect window;
                WindowFrameGeometry style;
                WindowFrameGeometry geometry;
                Frame(int displayId, Rect window, WindowFrameGeometry geometry) {
                    this.displayId = displayId;
                    this.window = window;
                    this.geometry = geometry;
                }
            }
            final Map<Integer, Frame> mFrames = new HashMap<>();
            WindowFrameGeometry mStyle = new WindowFrameGeometry(40, 8);
            final Rect mWorkArea = new Rect(0, 72, 3392, 2280);
            boolean mClosed;
            void place(Frame frame, Rect window, WindowFrameGeometry geometry) {
                log.add("place at " + window + " " + geometry);
                frame.window = window;
                frame.geometry = geometry;
            }
            // A window without a frame is out of this fixture's scope.
            static final class Root { Object token; }
            static final class Prepared {
                final Root root = new Root();
                Object parentToken() { return null; }
                Rect content() { return null; }
            }
            static final class FrameworkTaskSnapshot { static final int WINDOWING_MODE_MULTI_WINDOW = 6; }
            static final class HiddenTaskApi {
                static Object requireTask(Object service, int displayId, int taskId) {
                    throw new IllegalStateException("unframed window " + taskId);
                }
                static Object getTaskToken(Object task) { return task; }
            }
            static final class FrameworkWindowingApi {
                Object newTransaction() { return new Object(); }
                void reparent(Object transaction, Object token, Object parent, boolean onTop) { }
                void setWindowingMode(Object transaction, Object token, int mode) { }
                void setBounds(Object transaction, Object token, Rect bounds) { }
                void setForceTranslucent(Object transaction, Object token, boolean translucent) { }
                void reorder(Object transaction, Object token, boolean onTop) { }
                void reorder(Object transaction, Object token, boolean onTop,
                        boolean includingParents) { }
            }
            static final class FrameworkRuntime {
                static FrameworkRuntime current() { return new FrameworkRuntime(); }
                FrameworkWindowingApi windowing() { return new FrameworkWindowingApi(); }
            }
            static final class DesktopTaskDensity {
                static void apply(FrameworkWindowingApi windowing, Object transaction, Object token,
                        int densityDpi) { }
            }
            static final class TaskCaptionInsetsCommand {
                static void addCaptionInsetOperation(Object transaction, Object token,
                        boolean excluded) { }
            }
            final Object mService = new Object();
            boolean isDefaultAreaRoot(int displayId, int taskId) { return true; }
            Prepared prepare(int displayId, int taskId, Rect window, WindowFrameGeometry geometry) {
                return new Prepared();
            }
            void discard(Prepared prepared) throws ReflectiveOperationException { }
            void attach(Prepared prepared) throws ReflectiveOperationException { }
            static void submit(int displayId, FrameworkWindowingApi windowing, Object transaction,
                    ShellWindowTransitionExecutor.SystemTransition transition, String reason)
                    throws ReflectiveOperationException { }
            """;

    @Test public void aWindowThatATransferFramedIsNotPlacedAgainWhenItIsAttached() throws Exception {
        RuntimeSourceFixture.verify(FRAMED + RuntimeSourceFixture.methods(
                "ShellWindowFrames", "frame", "styled") + """
                public static void verify() throws Exception {
                    final Fixture frames = new Fixture();
                    frames.mFrames.put(42, new Frame(7, new Rect(WINDOW),
                            new WindowFrameGeometry(40, 8)));
                    frames.frame(7, 42, WINDOW, null, 320,
                            ShellWindowTransitionExecutor.SystemTransition.CHANGE);
                    check(log.isEmpty(), "a window in place was placed again: " + log);

                    frames.frame(7, 42, frames.mWorkArea, null, 320,
                            ShellWindowTransitionExecutor.SystemTransition.CHANGE);
                    check(log.equals(List.of("place at 0,72,3392,2280 "
                            + new WindowFrameGeometry(40, 0))), "a moved window: " + log);

                    log.clear();
                    frames.frame(7, 42, frames.mWorkArea, WindowFrameGeometry.NONE, 320,
                            ShellWindowTransitionExecutor.SystemTransition.CHANGE);
                    check(log.equals(List.of("place at 0,72,3392,2280 " + WindowFrameGeometry.NONE)),
                            "a window losing its title bar in place: " + log);
                }
                """);
    }

    @Test public void aTransferredTaskEntersItsFrameInTheTransitionThatShowsIt() throws Exception {
        RuntimeSourceFixture.verify(FRAMES + RuntimeSourceFixture.methods(
                "ShellWindowFrames", "transfer") + """
                public static void verify() throws Exception {
                    final Fixture frames = new Fixture();
                    check(frames.transfer(7, 42, 0, WINDOW, null, 320, null) == OBSERVED,
                            "the transfer's observation");
                    check(log.equals(List.of(
                            "prepare 42 on 7 at 100,100,900,700 WindowFrameGeometry[title=40, border=8]",
                            "move 42 0->7 into content root at 108,140,892,692 raising window root dpi=320",
                            "attach")), "the task enters its prepared frame: " + log);

                    log.clear();
                    frames.transfer(7, 43, 0, WINDOW, WindowFrameGeometry.NONE, 320, null);
                    check(log.get(1).equals(
                            "move 43 0->7 into content root at 100,100,900,700 raising window root dpi=320"),
                            "a captionless window's application fills it: " + log);

                    log.clear();
                    failure = "move failed";
                    try {
                        frames.transfer(7, 42, 0, WINDOW, null, 320, null);
                        check(false, "a failed transfer was framed");
                    } catch (IllegalStateException expected) {
                        check("move failed".equals(expected.getMessage()), "error " + expected);
                    }
                    check(log.size() == 3 && log.get(2).equals("discard"),
                            "a failed transfer leaves no frame: " + log);

                    log.clear();
                    failure = null;
                    try {
                        frames.transfer(7, 42, 7, WINDOW, null, 320, null);
                        check(false, "a task of the display was transferred");
                    } catch (IllegalArgumentException expected) {
                        check(log.isEmpty(), "a task of the display was prepared: " + log);
                    }
                }
                """);
    }

    @Test public void theObserverClaimsATransferredWindowAndReportsItsTransfer() throws Exception {
        RuntimeSourceFixture.verify(OBSERVER + RuntimeSourceFixture.methods(
                "ShellTaskObserver", "transferWindowedTask") + """
                public static void verify() throws Exception {
                    Fixture observer = framing();
                    final String report = observer.transferWindowedTask(7, 42, 0, WINDOW, 320,
                            false, " 0 120 80 ff102030 ");
                    check(report.equals("task-freeform-move=42"), "report " + report);
                    check(log.equals(List.of("claim 42", "retain",
                            "transfer 42 0->7 at 100,100,900,700 null dpi=320 sampling 0 120 80 ff102030",
                            "keep 42", "report ownership", "focus settled")),
                            "the window is claimed and kept from recents trimming before its"
                                    + " transition: " + log);

                    log.clear();
                    observer.transferWindowedTask(7, 43, 0, WINDOW, 320, true, null);
                    check(log.get(2).equals("transfer 43 0->7 at 100,100,900,700 "
                            + WindowFrameGeometry.NONE + " dpi=320"),
                            "a maximized captionless window has no title bar or border: " + log);

                    observer = framing();
                    observer.mWindowFrames.failure = new IllegalStateException("move failed");
                    arrived = false;
                    check(refusal(observer, 7, 0).equals("cannot transfer windowed task: move failed"),
                            "a failed transfer is reported");
                    check(log.equals(List.of("claim 42", "retain",
                            "transfer 42 0->7 at 100,100,900,700 null dpi=320", "forget 42",
                            "report ownership", "focus settled")),
                            "a task that went back to its source is no window: " + log);

                    log.clear();
                    arrived = true;
                    refusal(observer, 7, 0);
                    check(log.contains("keep 42") && !log.contains("forget 42"),
                            "a task that arrived stays a window: " + log);

                    observer = framing();
                    observer.mWindowFrames.style = null;
                    check(refusal(observer, 7, 0).equals("Desktop does not frame windows"),
                            "a Desktop without frames transferred a window");
                    observer = framing();
                    check(refusal(observer, 8, 0).equals("display is not configured: 8"),
                            "another Desktop's display");
                    check(refusal(observer, 7, 7).equals("invalid window transfer"),
                            "a task of the display itself");
                    check(log.isEmpty(), "a refused transfer claimed or moved a task: " + log);
                }
                """);
    }

    @Test public void aFreeformTransferToAFramingDesktopGoesThroughItsObserver() throws Exception {
        RuntimeSourceFixture.verify(TRANSFER + RuntimeSourceFixture.methods(
                "DesktopTaskTransfer", "moveFreeform", "framesWindows", "confirmMove") + """
                public static void verify() throws Exception {
                    framings.put(7, new WindowFraming(new WindowFrameGeometry(40, 8), true));
                    framings.put(8, new WindowFraming(null, true));
                    framings.put(9, new WindowFraming(null, false));
                    check(moveFreeform(42, 0, 7, WINDOW, null, 320).equals("task-freeform-move=42"),
                            "framed report");
                    check(log.equals(List.of("framed 42 0->7 at 100,100,900,700 dpi=320")),
                            "a framing Desktop receives the task in its frame: " + log);
                    for (int display : new int[] {8, 9, 10}) {
                        log.clear();
                        moveFreeform(42, 0, display, WINDOW, null, 320);
                        check(log.equals(List.of("run freeform 42 0->" + display)),
                                "display " + display + " keeps the freeform transfer: " + log);
                    }
                }
                """);
    }

    @Test public void aTransferReportCarriesItsSurfaceObservationForItsReaders() throws Exception {
        assertEquals("task-freeform-move=42\n", TaskDisplayAreaLaunchCommand.moveReport(42, null));
        final String report = TaskDisplayAreaLaunchCommand.moveReport(42,
                new DesktopTransitionSurfaceProbe.Result(true,
                        List.of("start:ff102030", "settled:ff102031"), "capture\nfailed"));
        assertTrue(report.endsWith("task-freeform-move=42\n"));
        assertTrue(DesktopTransitionSurfaceProbe.parseReportedSurfaceChange(report));
        assertEquals("start:ff102030,settled:ff102031",
                DesktopTransitionSurfaceProbe.parseReportedSamples(report));
        assertEquals("capture failed", DesktopTransitionSurfaceProbe.parseReportedError(report));
        assertFalse(DesktopTransitionSurfaceProbe.parseReportedSurfaceChange(
                TaskDisplayAreaLaunchCommand.moveReport(7, new DesktopTransitionSurfaceProbe.Result(
                        false, List.of("start:ff102030"), ""))));
    }
}
