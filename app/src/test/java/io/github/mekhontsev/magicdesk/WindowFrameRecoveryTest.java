package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

/**
 * A framed window keeps its frame where Android would otherwise end it: a frame task is excluded
 * from recents, and Android trims such a task once it is behind HOME, as a minimized window's is.
 * A window whose frame ends anyway gets a new one in place; a window that loses its root stays on
 * its side of HOME, so a minimized window is not shown again. A frame starts hidden before its
 * window enters it, as a window leaving fullscreen does, and a window that left for fullscreen
 * lets go of its frame.
 */
public final class WindowFrameRecoveryTest {
    private static final int AREA = 1;
    private static final int OTHER_AREA = 7;

    @Test public void aRootBelowTheHomeOfItsAreaIsBehindHome() {
        // Top to bottom: a framed window, HOME, a minimized framed window.
        final List<ShellWindowFrames.RootOrder> roots = roots(
                root(30, AREA, FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD),
                root(1, AREA, FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME),
                root(20, AREA, FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD));

        assertTrue(ShellWindowFrames.behindHome(roots, 20));
        assertFalse(ShellWindowFrames.behindHome(roots, 30));
        assertFalse(ShellWindowFrames.behindHome(roots, 99));
    }

    @Test public void homeOfAnotherAreaDoesNotHideAWindow() {
        final List<ShellWindowFrames.RootOrder> roots = roots(
                root(2, OTHER_AREA, FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME),
                root(20, AREA, FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD),
                root(1, AREA, FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME));

        assertFalse(ShellWindowFrames.behindHome(roots, 20));
    }

    private static List<ShellWindowFrames.RootOrder> roots(final ShellWindowFrames.RootOrder... roots) {
        return new ArrayList<>(Arrays.asList(roots));
    }

    private static ShellWindowFrames.RootOrder root(final int id, final int area, final int type) {
        return new ShellWindowFrames.RootOrder(id, area, type == FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME);
    }

    private static final String REPAIR_STUBS = """
            static final String TAG = "test";
            static final int FRAME_RELAUNCHES = 3;
            static final long STABLE_FRAME_MILLIS = 10_000L;
            static final int WINDOWING_MODE_UNDEFINED = 0;
            static final List<String> log = new ArrayList<>();
            static final class Log {
                static void i(String tag, String message) { }
                static void w(String tag, String message, Throwable error) { }
            }
            static final class SystemClock {
                static long now = 100_000L;
                static long elapsedRealtime() { return now; }
            }
            static final class Rect {
                final int left, top, right, bottom;
                Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                Rect(Rect r) { this(r.left, r.top, r.right, r.bottom); }
                @Override public String toString() { return left + "," + top + "," + right + "," + bottom; }
                String toShortString() { return "[" + this + "]"; }
                @Override public boolean equals(Object other) {
                    return other instanceof Rect r && r.toString().equals(toString());
                }
                @Override public int hashCode() { return toString().hashCode(); }
            }
            record WindowFrameGeometry(int title, int border) { }
            static final class FrameworkTaskSnapshot { static final int WINDOWING_MODE_MULTI_WINDOW = 6; }
            /** The content of a window: inside its border, below its title bar. */
            static Rect content(Rect window, WindowFrameGeometry geometry) {
                return new Rect(window.left + geometry.border(), window.top + geometry.title(),
                        window.right - geometry.border(), window.bottom - geometry.border());
            }
            static final Map<Object, Root> ROOTS = new HashMap<>();
            /**
             * A root and the tasks in it from top to bottom. A task that is a root itself is
             * nested, and its leaves are the root's; an empty root is its own leaf.
             */
            static final class Root {
                final int taskId;
                final Object token;
                final List<Integer> leaves = new ArrayList<>();
                Root(int taskId, Integer... leaves) {
                    this.taskId = taskId;
                    token = "root" + taskId;
                    this.leaves.addAll(List.of(leaves));
                    ROOTS.put(token, this);
                }
                int[] leafTaskIds(Object service) {
                    if (leaves.isEmpty()) return new int[] {taskId};
                    final List<Integer> all = new ArrayList<>();
                    for (Integer task : leaves) {
                        final Root nested = ROOTS.get("root" + task);
                        if (nested == null) all.add(task);
                        else for (int leaf : nested.leafTaskIds(service)) all.add(leaf);
                    }
                    return all.stream().mapToInt(Integer::intValue).toArray();
                }
                int[] childTaskIds() { return leaves.stream().mapToInt(Integer::intValue).toArray(); }
                Root nestedIn(Root parent) { return this; }
            }
            static final class FrameworkRootTaskApi {
                static int nextRoot = 90;
                static Root create(Object service, int displayId, int mode) {
                    log.add("create root " + nextRoot + " mode=" + mode);
                    return new Root(nextRoot++);
                }
            }
            static final class Frame {
                int displayId;
                final int appTaskId;
                final Root root;
                final Root content;
                int frameTaskId;
                long startedAt = SystemClock.now;
                int relaunches;
                Rect window = new Rect(100, 100, 900, 700);
                WindowFrameGeometry geometry = new WindowFrameGeometry(71, 16);
                WindowFrameGeometry style = geometry;
                Frame(int appTaskId, Root root, Root content, int frameTaskId) {
                    this.appTaskId = appTaskId; this.root = root; this.content = content;
                    this.frameTaskId = frameTaskId;
                }
                Frame(int displayId, int appTaskId, Root root, Root content, int frameTaskId,
                        Rect window, WindowFrameGeometry style, WindowFrameGeometry geometry) {
                    this(appTaskId, root, content, frameTaskId);
                    this.displayId = displayId; this.window = window; this.style = style;
                    this.geometry = geometry;
                }
            }
            static final class Transaction {
                final List<String> operations = new ArrayList<>();
                final List<Runnable> effects = new ArrayList<>();
                @Override public String toString() { return operations.toString(); }
            }
            static final class FrameworkWindowingApi {
                boolean exempts;
                boolean supportsRecentsTrimExemption() { return exempts; }
                Object newTransaction() { return new Transaction(); }
                Class<?> transactionClass() { return Transaction.class; }
                void setWindowingMode(Object t, Object token, int mode) {
                    ((Transaction) t).operations.add("mode " + token + "=" + mode);
                }
                void setBounds(Object t, Object token, Rect bounds) {
                    ((Transaction) t).operations.add("bounds " + token + "=" + bounds);
                }
                void setFocusable(Object t, Object token, boolean focusable) {
                    ((Transaction) t).operations.add("focusable " + token + "=" + focusable);
                }
                void setForceTranslucent(Object t, Object token, boolean translucent) {
                    ((Transaction) t).operations.add("translucent " + token + "=" + translucent);
                }
                void reorder(Object t, Object token, boolean onTop) {
                    ((Transaction) t).operations.add("reorder " + token + " top=" + onTop);
                }
                void reorder(Object t, Object token, boolean onTop, boolean includingParents) {
                    ((Transaction) t).operations.add("reorder " + token + " top=" + onTop
                            + (includingParents ? " with parents" : ""));
                }
                void reparent(Object t, Object token, Object parent, boolean onTop) {
                    ((Transaction) t).operations.add("reparent " + token + " to " + parent
                            + " top=" + onTop);
                    final Integer task = Integer.valueOf(((String) token).substring(4));
                    ((Transaction) t).effects.add(() -> {
                        for (Root root : ROOTS.values()) root.leaves.remove(task);
                        if (onTop) ROOTS.get(parent).leaves.add(0, task);
                        else ROOTS.get(parent).leaves.add(task);
                    });
                }
            }
            static final FrameworkWindowingApi WINDOWING = new FrameworkWindowingApi();
            static final class FrameworkRuntime {
                static FrameworkRuntime current() { return new FrameworkRuntime(); }
                FrameworkWindowingApi windowing() { return WINDOWING; }
            }
            static final class HiddenTaskApi {
                static Object requireTaskToken(Object service, int displayId, int taskId)
                        throws ReflectiveOperationException {
                    return "task" + taskId;
                }
                static Object requireTask(Object service, int displayId, int taskId) {
                    return "task" + taskId;
                }
                static Object getTaskToken(Object task) { return task; }
            }
            static final class DesktopTaskDensity {
                static void apply(FrameworkWindowingApi windowing, Object t, Object token, int dpi) {
                    ((Transaction) t).operations.add("density " + token + "=" + dpi);
                }
            }
            static final class TaskCaptionInsetsCommand {
                static void addCaptionInsetOperation(Object t, Object token, boolean exclude) {
                    ((Transaction) t).operations.add("caption " + token + " excluded=" + exclude);
                }
            }
            static final class ShellWindowTransitionExecutor {
                enum SystemTransition { OPEN, CHANGE }
                static void applyAtomic(Object service, Class<?> type, Object transaction) {
                    log.add("apply " + transaction);
                    for (Runnable effect : ((Transaction) transaction).effects) effect.run();
                }
            }
            interface Listener { void onError(String error); }
            final Object mService = new Object();
            final Map<Integer, Frame> mFrames = new LinkedHashMap<>();
            final Set<Integer> mPreparedRoots = new HashSet<>();
            final Set<Integer> mPendingRepairs = new HashSet<>();
            final List<String> errors = new ArrayList<>();
            final Listener mListener = errors::add;
            boolean mClosed;
            WindowFrameGeometry mStyle;
            Rect mWorkArea;
            /** Roots behind HOME. */
            final Set<Integer> behind = new HashSet<>();
            boolean launchFails;
            boolean transitionFails;
            int nextTask = 50;
            boolean isBehindHome(int displayId, int rootTaskId) { return behind.contains(rootTaskId); }
            boolean isDefaultAreaRoot(int displayId, int taskId) { return true; }
            void place(Frame frame, Rect window, WindowFrameGeometry geometry) {
                log.add("place " + frame.appTaskId + " at " + window + " " + geometry);
            }
            int launchFrame(int displayId, int appTaskId, Root root, WindowFrameGeometry geometry)
                    throws ReflectiveOperationException {
                if (launchFails) throw new IllegalStateException("frame did not start");
                final int task = nextTask++;
                root.leaves.add(task);
                log.add("launch frame " + task + " for " + appTaskId + " in " + root.taskId
                        + " " + geometry);
                return task;
            }
            void dismantle(int displayId, Root root, Root content, int frameTaskId, int appTaskId,
                    Rect window) throws ReflectiveOperationException {
                log.add("dismantle " + appTaskId + " root " + root.taskId + " content "
                        + (content == null ? -1 : content.taskId) + " frame " + frameTaskId);
            }
            /** Applies a transaction; a failing transition fails after WM applied it. */
            void submit(int displayId, FrameworkWindowingApi windowing, Object transaction,
                    ShellWindowTransitionExecutor.SystemTransition transition, String reason)
                    throws ReflectiveOperationException {
                log.add(reason + " " + transaction);
                for (Runnable effect : ((Transaction) transaction).effects) effect.run();
                if (transitionFails) throw new IllegalStateException("transition did not commit");
            }
            """;

    private static void verifyRepair(final String scenario) throws Exception {
        RuntimeSourceFixture.verify(REPAIR_STUBS + RuntimeSourceFixture.methods("ShellWindowFrames",
                        "repair", "minimizeMovedToBack", "canRelaunchFrame", "relaunchFrame",
                        "contains")
                .replace("FrameworkRootTaskApi.Root", "Root") + """
                /** The frame of a window ends, and the window is repaired. */
                void frameEnds(Frame frame) {
                    frame.root.leaves.remove(Integer.valueOf(frame.frameTaskId));
                    repair(frame.appTaskId);
                }
                public static void verify() throws Exception {
                    Fixture frames = new Fixture();
                    // The window root holds its content root above its frame; the content root
                    // holds the application.
                    Root root = new Root(11, 13, 12);
                    Root content = new Root(13, 10);
                    Frame frame = new Frame(10, root, content, 12);
                    frames.mFrames.put(10, frame);
                """ + scenario + "}\n");
    }

    private static void verifyFraming(final String scenario) throws Exception {
        RuntimeSourceFixture.verify(REPAIR_STUBS + (RuntimeSourceFixture.methods("ShellWindowFrames",
                        "frame", "prepare", "attach", "discard", "release", "styled", "contains")
                + RuntimeSourceFixture.nestedClass("ShellWindowFrames", "Prepared"))
                .replace("FrameworkRootTaskApi.Root", "Root") + """
                static final class ShellWindowFrames {
                    static Rect content(Rect window, WindowFrameGeometry geometry) {
                        return Fixture.content(window, geometry);
                    }
                }
                public static void verify() throws Exception {
                    Fixture frames = new Fixture();
                    frames.mStyle = new WindowFrameGeometry(71, 16);
                """ + scenario + "}\n");
    }

    private static void verifyPlacement(final String scenario) throws Exception {
        RuntimeSourceFixture.verify(REPAIR_STUBS + (RuntimeSourceFixture.methods("ShellWindowFrames",
                        "addPlacement", "placed", "addBounds", "styled")
                + RuntimeSourceFixture.nestedClass("ShellWindowFrames", "Placement"))
                .replace("FrameworkRootTaskApi.Root", "Root") + """
                public static void verify() throws Exception {
                    Fixture frames = new Fixture();
                    frames.mWorkArea = new Rect(0, 105, 3392, 2273);
                    Frame frame = new Frame(0, 10, new Root(11, 13, 12), new Root(13, 10), 12,
                            new Rect(100, 100, 900, 700), new WindowFrameGeometry(71, 16),
                            new WindowFrameGeometry(71, 16));
                    frames.mFrames.put(10, frame);
                    Transaction transaction = new Transaction();
                """ + scenario + "}\n");
    }

    @Test public void aRestoredWindowMovesWithItsFrameOnceTheTransactionCommits() throws Exception {
        verifyPlacement("""
                final Placement placement = frames.addPlacement(0, 10, new Rect(200, 200, 1000, 800),
                        true, WINDOWING, transaction);
                check(placement != null && transaction.operations.equals(List.of(
                        "bounds root11=200,200,1000,800", "bounds task12=200,200,1000,800",
                        "bounds root13=216,271,984,784", "bounds task10=216,271,984,784")),
                        "the roots, frame and application did not move together: " + transaction);
                check(frame.window.toString().equals("100,100,900,700"),
                        "a window was recorded where its transaction had not yet put it");
                frames.placed(List.of(placement));
                check(frame.window.toString().equals("200,200,1000,800")
                        && frame.geometry.equals(new WindowFrameGeometry(71, 16)),
                        "the restored window was not recorded with its frame's title bar and border");
                """);
    }

    @Test public void aWindowRestoredWhereItIsKeepsItsFrame() throws Exception {
        verifyPlacement("""
                // A maximized window without a title bar has its controls in the title strip.
                frame.window = new Rect(0, 105, 3392, 2273);
                frame.geometry = new WindowFrameGeometry(0, 0);
                final Placement placement = frames.addPlacement(0, 10, new Rect(0, 105, 3392, 2273),
                        true, WINDOWING, transaction);
                check(transaction.operations.contains("bounds task10=0,105,3392,2273")
                        && transaction.operations.contains("bounds root13=0,105,3392,2273"),
                        "a maximized window would gain a title bar on restore: " + transaction);
                frames.placed(List.of(placement));
                check(frame.geometry.equals(new WindowFrameGeometry(0, 0)),
                        "a restored maximized window took a title bar: " + frame.geometry);

                // A window restored to fill the work area from elsewhere is maximized with its title bar.
                frame.window = new Rect(100, 100, 900, 700);
                frame.geometry = new WindowFrameGeometry(71, 16);
                Transaction moved = new Transaction();
                frames.placed(List.of(frames.addPlacement(0, 10, new Rect(0, 105, 3392, 2273),
                        true, WINDOWING, moved)));
                check(moved.operations.contains("bounds task10=0,176,3392,2273")
                        && frame.geometry.equals(new WindowFrameGeometry(71, 0)),
                        "a window moved to fill the work area: " + moved + " " + frame.geometry);
                """);
    }

    @Test public void aWindowPlacedWhereItIsTakesItsTitleBarBack() throws Exception {
        verifyPlacement("""
                // A bounds request places a window with its frame's own title bar and border, even
                // a maximized window that it leaves where it is.
                frame.window = new Rect(0, 105, 3392, 2273);
                frame.geometry = new WindowFrameGeometry(0, 0);
                frames.placed(List.of(frames.addPlacement(0, 10, new Rect(0, 105, 3392, 2273),
                        false, WINDOWING, transaction)));
                check(transaction.operations.contains("bounds task10=0,176,3392,2273")
                        && frame.geometry.equals(new WindowFrameGeometry(71, 0)),
                        "a placed window kept the frame of a maximized window: " + transaction
                                + " " + frame.geometry);

                frame.window = new Rect(100, 100, 900, 700);
                frame.geometry = new WindowFrameGeometry(0, 0);
                Transaction placed = new Transaction();
                frames.placed(List.of(frames.addPlacement(0, 10, new Rect(100, 100, 900, 700),
                        false, WINDOWING, placed)));
                check(placed.operations.contains("bounds task10=116,171,884,684")
                        && frame.geometry.equals(new WindowFrameGeometry(71, 16)),
                        "a placed window lacks its title bar and border: " + placed + " " + frame.geometry);
                """);
    }

    @Test public void onlyAFramedWindowOfTheDisplayHasAPlacement() throws Exception {
        verifyPlacement("""
                check(frames.addPlacement(0, 99, new Rect(200, 200, 1000, 800), true, WINDOWING,
                        transaction) == null, "a window without a frame was placed by a frame");
                check(frames.addPlacement(3, 10, new Rect(200, 200, 1000, 800), false, WINDOWING,
                        transaction) == null, "a frame placed a window of another display");
                check(transaction.operations.isEmpty(), "a placement without a frame: " + transaction);
                """);
    }

    @Test public void aFrameThatWentBeforeItsRestoreCommittedStaysGone() throws Exception {
        verifyPlacement("""
                final Placement placement = frames.addPlacement(0, 10, new Rect(200, 200, 1000, 800),
                        true, WINDOWING, transaction);
                frames.mFrames.remove(10);
                frames.placed(List.of(placement));
                check(frames.mFrames.isEmpty(), "a released frame came back");
                Frame replaced = new Frame(0, 10, new Root(21, 23, 22), new Root(23, 10), 22,
                        new Rect(100, 100, 900, 700), new WindowFrameGeometry(71, 16),
                        new WindowFrameGeometry(71, 16));
                frames.mFrames.put(10, replaced);
                frames.placed(List.of(placement));
                check(replaced.window.toString().equals("100,100,900,700"),
                        "a new frame took the placement of the frame it replaced");
                """);
    }

    @Test public void aFramedApplicationIsMultiWindowInItsOwnRight() throws Exception {
        verifyFraming("""
                frames.frame(0, 10, new Rect(100, 100, 900, 700), null, 316,
                        ShellWindowTransitionExecutor.SystemTransition.OPEN);
                check(log.equals(List.of("create root 90 mode=6",
                        "apply [bounds root90=100,100,900,700]",
                        "launch frame 50 for 10 in 90 WindowFrameGeometry[title=71, border=16]",
                        "create root 91 mode=6",
                        "apply [mode task50=0, bounds task50=100,100,900,700, focusable task50=false,"
                                + " reparent root91 to root90 top=true, bounds root91=116,171,884,684]",
                        "frame-desktop-window [reparent task10 to root91 top=true, mode task10=6,"
                                + " bounds task10=116,171,884,684, density task10=316,"
                                + " translucent task10=false, caption task10 excluded=true,"
                                + " reorder root90 top=true with parents]")),
                        "the application would show as a fullscreen task once Android moved it"
                                + " out of its root, or its frame changed as it showed, or the"
                                + " launched window stayed behind another display's focus: " + log);
                final Frame frame = frames.mFrames.get(10);
                check(frame != null && frame.root.leaves.equals(List.of(91, 50))
                        && frame.content.taskId == 91 && frame.content.leaves.equals(List.of(10))
                        && frame.frameTaskId == 50, "the window did not enter its frame");
                """);
    }

    @Test public void aWindowFramedWhereItIsKeepsItsDisplaysPlace() throws Exception {
        verifyFraming("""
                // Framing a window of a display that another display's focus leaves behind does
                // not take that focus; only a launched window rises with its display.
                frames.frame(0, 10, new Rect(100, 100, 900, 700), null, 316,
                        ShellWindowTransitionExecutor.SystemTransition.CHANGE);
                final String change = log.get(log.size() - 1);
                check(change.startsWith("frame-desktop-window [")
                        && change.endsWith(", reorder root90 top=true]"),
                        "a window framed in place moved its display: " + log);
                """);
    }

    @Test public void anApplicationFillsItsContentRootWhereverAndroidResetsItsBounds()
            throws Exception {
        verifyFraming("""
                // Android may reset the bounds of a task that an Activity starts in, and a task in
                // a root that an organizer created then fills its parent: the content root, which
                // starts at the content bounds above the frame, never the window root.
                frames.prepare(0, 10, new Rect(100, 100, 900, 700), null);
                check(log.contains("apply [mode task50=0, bounds task50=100,100,900,700,"
                                + " focusable task50=false, reparent root91 to root90 top=true,"
                                + " bounds root91=116,171,884,684]")
                        && ROOTS.get("root90").leaves.equals(List.of(91, 50)),
                        "the content root is not above the frame at the content bounds: " + log);
                """);
    }

    @Test public void aWindowLeavingFullscreenEntersAFrameThatStartedHidden() throws Exception {
        verifyFraming("""
                final Prepared prepared = frames.prepare(0, 10, new Rect(100, 100, 900, 700), null);
                check(log.equals(List.of("create root 90 mode=6",
                        "apply [bounds root90=100,100,900,700]",
                        "launch frame 50 for 10 in 90 WindowFrameGeometry[title=71, border=16]",
                        "create root 91 mode=6",
                        "apply [mode task50=0, bounds task50=100,100,900,700, focusable task50=false,"
                                + " reparent root91 to root90 top=true, bounds root91=116,171,884,684]")),
                        "the frame did not start hidden: " + log);
                check(prepared.parentToken().equals("root91")
                        && prepared.content().toString().equals("116,171,884,684"),
                        "the application would not enter its window's content root");
                check(!frames.mFrames.containsKey(10), "a window was taken on before it entered its root");
                // The application entering the window root itself would fill the window.
                ROOTS.get("root90").leaves.add(0, 10);
                try {
                    frames.attach(prepared);
                    check(false, "a window outside its content root was taken on");
                } catch (IllegalStateException expected) {
                    check(!frames.mFrames.containsKey(10), "a window outside its content root was kept");
                }
                ROOTS.get("root90").leaves.remove(Integer.valueOf(10));
                log.clear();
                final Prepared again = frames.prepare(0, 10, new Rect(100, 100, 900, 700), null);
                // The fullscreen plane's restore moves the application into the content root.
                ROOTS.get("root93").leaves.add(0, 10);
                frames.attach(again);
                final Frame frame = frames.mFrames.get(10);
                check(frame != null && frame.root.taskId == 92 && frame.content.taskId == 93
                        && frame.frameTaskId == 51
                        && frame.window.toString().equals("100,100,900,700")
                        && frame.geometry.equals(new WindowFrameGeometry(71, 16))
                        && frame.style.equals(new WindowFrameGeometry(71, 16)),
                        "the window was not taken on with its frame");
                """);
    }

    @Test public void aPreparedRootTheApplicationDidNotEnterGoes() throws Exception {
        verifyFraming("""
                Prepared prepared = frames.prepare(0, 10, new Rect(100, 100, 900, 700), null);
                log.clear();
                try {
                    frames.attach(prepared);
                    check(false, "a window that did not enter its root was taken on");
                } catch (IllegalStateException expected) {
                    check(log.equals(List.of("dismantle -1 root 90 content 91 frame 50")),
                            "the roots stayed, or an application elsewhere was moved: " + log);
                    check(!frames.mFrames.containsKey(10), "a frame without its window was kept");
                }

                prepared = frames.prepare(0, 10, new Rect(100, 100, 900, 700), null);
                ROOTS.get("root93").leaves.add(0, 10);
                log.clear();
                frames.discard(prepared);
                check(log.equals(List.of("dismantle 10 root 92 content 93 frame 51")),
                        "an application inside a discarded root was left there: " + log);

                prepared = frames.prepare(0, 10, new Rect(100, 100, 900, 700), null);
                ROOTS.get("root95").leaves.add(0, 10);
                frames.mClosed = true;
                log.clear();
                try {
                    frames.attach(prepared);
                    check(false, "closed frames took on a window");
                } catch (IllegalStateException expected) {
                    check(log.equals(List.of("dismantle 10 root 94 content 95 frame 52"))
                            && !frames.mFrames.containsKey(10),
                            "closed frames kept a root: " + log);
                }
                """);
    }

    @Test public void aPreparedRootIsKnownUntilItsWindowEntersOrItGoes() throws Exception {
        verifyFraming("""
                // A prepared root holds a frame without its window, which no orphan sweep may take.
                Prepared prepared = frames.prepare(0, 10, new Rect(100, 100, 900, 700), null);
                check(frames.mPreparedRoots.equals(Set.of(90)), "a prepared root was not known");
                ROOTS.get("root91").leaves.add(0, 10);
                frames.attach(prepared);
                check(frames.mPreparedRoots.isEmpty(), "an attached root stayed prepared");

                frames.mFrames.clear();
                prepared = frames.prepare(0, 10, new Rect(100, 100, 900, 700), null);
                check(frames.mPreparedRoots.equals(Set.of(92)), "a second prepared root was not known");
                frames.discard(prepared);
                check(frames.mPreparedRoots.isEmpty(), "a discarded root stayed prepared");

                prepared = frames.prepare(0, 10, new Rect(100, 100, 900, 700), null);
                try {
                    frames.attach(prepared);
                    check(false, "a window that did not enter its root was taken on");
                } catch (IllegalStateException expected) {
                    check(frames.mPreparedRoots.isEmpty(), "a root that went stayed prepared");
                }

                frames.launchFails = true;
                try {
                    frames.prepare(0, 10, new Rect(100, 100, 900, 700), null);
                    check(false, "a frame that did not start was prepared");
                } catch (IllegalStateException expected) {
                    check(frames.mPreparedRoots.isEmpty(), "the root of a frame that did not start stayed");
                }
                """);
    }

    @Test public void aFrameThatCannotStartLeavesNoRoot() throws Exception {
        verifyFraming("""
                frames.launchFails = true;
                try {
                    frames.prepare(0, 10, new Rect(100, 100, 900, 700), null);
                    check(false, "a frame that did not start was prepared");
                } catch (IllegalStateException expected) {
                    check(log.get(log.size() - 1).equals("dismantle -1 root 90 content -1 frame -1"),
                            "the root of a frame that did not start was left: " + log);
                }
                """);
    }

    @Test public void aWindowThatLeftForFullscreenLetsGoOfItsFrame() throws Exception {
        verifyFraming("""
                final Root root = new Root(11, 13, 12);
                final Root content = new Root(13, 10);
                frames.mFrames.put(10, new Frame(10, root, content, 12));
                check(!frames.release(10) && log.isEmpty() && frames.mFrames.containsKey(10),
                        "a window in its frame was let go: " + log);
                content.leaves.remove(Integer.valueOf(10));
                check(frames.release(10), "a window in a fullscreen plane kept its frame");
                check(log.equals(List.of("dismantle 10 root 11 content 13 frame 12"))
                        && !frames.mFrames.containsKey(10),
                        "the frame and root of a fullscreen window remained: " + log);
                check(!frames.release(10), "a window without a frame was let go");
                """);
    }

    @Test public void aFrameTheWindowLeftGoesBeforeItGetsANewOne() throws Exception {
        verifyFraming("""
                frames.mFrames.put(10, new Frame(10, new Root(11, 13, 12), new Root(13), 12));
                frames.prepare(0, 10, new Rect(100, 100, 900, 700), null);
                check(log.get(0).equals("dismantle 10 root 11 content 13 frame 12")
                        && log.get(1).equals("create root 90 mode=6"),
                        "a stale frame was not removed first: " + log);
                log.clear();
                frames.mFrames.put(20, new Frame(20, new Root(21, 23, 22), new Root(23, 20), 22));
                try {
                    frames.prepare(0, 20, new Rect(100, 100, 900, 700), null);
                    check(false, "a framed window got a second frame");
                } catch (IllegalStateException expected) {
                    check(log.isEmpty() && frames.mFrames.containsKey(20),
                            "a framed window lost its frame: " + log);
                }
                """);
    }

    @Test public void anExemptMinimizedWindowGetsANewFrameWhereItIs() throws Exception {
        verifyRepair("""
                WINDOWING.exempts = true;
                frames.behind.add(11);
                SystemClock.now += 60_000L;
                frames.frameEnds(frame);
                check(log.equals(List.of(
                        "create root 90 mode=6",
                        "apply [bounds root90=100,100,900,700]",
                        "launch frame 50 for 10 in 90 WindowFrameGeometry[title=71, border=16]",
                        "replace-window-frame [mode task50=0, bounds task50=100,100,900,700,"
                                + " focusable task50=false, reparent task50 to root11 top=false]",
                        "dismantle 10 root 90 content -1 frame -1")),
                        "the frame was not staged hidden and moved into the window: " + log);
                check(root.leaves.equals(List.of(13, 50)),
                        "the new frame is not below the content root: " + root.leaves);
                check(frame.frameTaskId == 50 && frame.startedAt == SystemClock.now,
                        "the window does not know its new frame");
                check(frames.mFrames.get(10) == frame, "the window lost its frame record");
                check(frames.errors.isEmpty(), "errors: " + frames.errors);
                """);
    }

    @Test public void aShownWindowGetsANewFrameWithoutAnExemption() throws Exception {
        verifyRepair("""
                WINDOWING.exempts = false;
                frames.frameEnds(frame);
                check(frame.frameTaskId == 50 && root.leaves.equals(List.of(13, 50)),
                        "a shown window was not given a new frame: " + log);
                """);
    }

    @Test public void aMinimizedWindowWithoutAnExemptionLosesItsRoot() throws Exception {
        verifyRepair("""
                WINDOWING.exempts = false;
                frames.behind.add(11);
                frames.frameEnds(frame);
                check(log.equals(List.of("dismantle 10 root 11 content 13 frame 12")),
                        "a frame Android trims again was relaunched: " + log);
                check(!frames.mFrames.containsKey(10), "the window kept a dismantled frame");
                """);
    }

    @Test public void framesThatEndAsTheyStartAreNotReplacedForever() throws Exception {
        verifyRepair("""
                WINDOWING.exempts = true;
                for (int i = 0; i < FRAME_RELAUNCHES; i++) {
                    frames.frameEnds(frame);
                    SystemClock.now += STABLE_FRAME_MILLIS - 1;
                }
                check(frame.relaunches == FRAME_RELAUNCHES, "relaunches=" + frame.relaunches);
                final int last = frame.frameTaskId;
                log.clear();
                frames.frameEnds(frame);
                check(log.equals(List.of("dismantle 10 root 11 content 13 frame " + last)),
                        "a failing frame looped: " + log);
                check(!frames.mFrames.containsKey(10), "the window kept a dismantled frame");
                """);
    }

    @Test public void aFrameThatLastedMayBeReplacedAgain() throws Exception {
        verifyRepair("""
                WINDOWING.exempts = true;
                for (int i = 0; i < FRAME_RELAUNCHES; i++) frames.frameEnds(frame);
                SystemClock.now += STABLE_FRAME_MILLIS;
                frames.frameEnds(frame);
                check(frames.mFrames.get(10) == frame && frame.relaunches == 1
                        && frame.frameTaskId == 50 + FRAME_RELAUNCHES,
                        "a frame trimmed after it lasted was not replaced: " + log);
                """);
    }

    @Test public void aFrameThatCannotStartLeavesAFreeformWindow() throws Exception {
        verifyRepair("""
                WINDOWING.exempts = true;
                frames.launchFails = true;
                frames.frameEnds(frame);
                check(log.equals(List.of("create root 90 mode=6",
                        "apply [bounds root90=100,100,900,700]",
                        "dismantle 10 root 90 content -1 frame -1",
                        "dismantle 10 root 11 content 13 frame 12")),
                        "a failed replacement left a staging root or a frameless window: " + log);
                check(!frames.mFrames.containsKey(10), "the window kept a dismantled frame");
                check(frames.errors.isEmpty(), "a recovered window was reported: " + frames.errors);
                """);
    }

    @Test public void aFrameThatEnteredTheRootBeforeItsTransitionFailedGoesWithIt() throws Exception {
        verifyRepair("""
                WINDOWING.exempts = true;
                frames.transitionFails = true;
                frames.frameEnds(frame);
                check(root.leaves.equals(List.of(13, 50)), "fixture: " + root.leaves);
                check(log.get(log.size() - 2).equals("dismantle 10 root 90 content -1 frame 50")
                        && log.get(log.size() - 1).equals("dismantle 10 root 11 content 13 frame 50"),
                        "the new frame was left in the window's root: " + log);
                check(!frames.mFrames.containsKey(10), "the window kept a dismantled frame");
                """);
    }

    @Test public void anApplicationThatMovedItselfToTheBackMinimizesItsWindow() throws Exception {
        verifyRepair("""
                // Back in its root Activity: Android moves the application behind HOME and
                // leaves the roots, with the frame, where they are.
                content.leaves.remove(Integer.valueOf(10));
                frames.behind.add(10);
                frames.repair(10);
                // The root goes behind HOME at once, which lets the application's own transition
                // finish; the minimizing transition queues behind that one.
                check(log.equals(List.of("apply [reorder root11 top=false]",
                        "minimize-moved-to-back [reparent task10 to root13 top=true,"
                        + " mode task10=6, bounds task10=116,171,884,684, reorder root11 top=false]")),
                        "the window did not minimize as a whole: " + log);
                check(content.leaves.equals(List.of(10)) && root.leaves.equals(List.of(13, 12)),
                        "the application is not in its content root above its frame: "
                                + root.leaves + " " + content.leaves);
                check(frames.mFrames.get(10) == frame && frame.frameTaskId == 12,
                        "the minimized window lost its frame");
                """);
    }

    @Test public void aWindowThatCannotMinimizeBecomesAFreeformWindow() throws Exception {
        verifyRepair("""
                content.leaves.remove(Integer.valueOf(10));
                frames.behind.add(10);
                frames.transitionFails = true;
                frames.repair(10);
                check(log.get(log.size() - 1).equals("dismantle 10 root 11 content 13 frame 12"),
                        "a failed minimize left the window: " + log);
                check(!frames.mFrames.containsKey(10), "the window kept a dismantled frame");
                """);
    }

    @Test public void anApplicationMovedBehindHomeWithoutItsFrameLosesItsRoot() throws Exception {
        verifyRepair("""
                root.leaves.remove(Integer.valueOf(12));
                content.leaves.clear();
                frames.behind.add(10);
                frames.repair(10);
                check(log.equals(List.of("dismantle 10 root 11 content 13 frame 12")),
                        "a window without a frame was minimized into its root: " + log);
                """);
    }

    @Test public void anApplicationThatLeftItsRootTakesNoNewFrame() throws Exception {
        verifyRepair("""
                WINDOWING.exempts = true;
                content.leaves.remove(Integer.valueOf(10));
                frames.repair(10);
                check(log.equals(List.of("dismantle 10 root 11 content 13 frame 12")),
                        "a frame was relaunched for an application elsewhere: " + log);
                """);
    }

    @Test public void aStaleSampleChangesNothing() throws Exception {
        verifyRepair("""
                frames.repair(10);
                check(log.isEmpty() && frame.frameTaskId == 12, "a framed window was repaired: " + log);
                """);
    }

    private static final String LIFECYCLE_STUBS = """
            static final List<String> log = new ArrayList<>();
            static final int WINDOWING_MODE_FREEFORM = 5;
            static final long TIMEOUT_MILLIS = 5_000L;
            static final long INTERVAL_MILLIS = 50L;
            static final class Rect {
                final int left, top, right, bottom;
                Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                @Override public String toString() { return left + "," + top + "," + right + "," + bottom; }
            }
            record WindowFrameGeometry(int title, int border) { }
            static final class Root {
                final int taskId;
                final Object token = "root";
                int[] leaves;
                Root(int taskId, int... leaves) { this.taskId = taskId; this.leaves = leaves; }
                int[] leafTaskIds(Object service) { return leaves; }
                boolean isEmpty(Object service) { return true; }
                boolean close(Object service) {
                    log.add("delete root " + taskId);
                    return true;
                }
            }
            static final class FrameworkWindowingApi {
                boolean exempts;
                boolean supportsRecentsTrimExemption() { return exempts; }
                Object newTransaction() { return new ArrayList<String>(); }
                Class<?> transactionClass() { return ArrayList.class; }
                @SuppressWarnings("unchecked")
                void setTaskTrimmableFromRecents(Object t, Object token, boolean trimmable) {
                    ((List<String>) t).add("trimmable " + token + "=" + trimmable);
                }
                @SuppressWarnings("unchecked")
                void reparent(Object t, Object token, Object parent, boolean onTop) {
                    ((List<String>) t).add("reparent " + token + " to " + parent + " top=" + onTop);
                }
                @SuppressWarnings("unchecked")
                void setWindowingMode(Object t, Object token, int mode) {
                    ((List<String>) t).add("mode " + token + "=" + mode);
                }
                @SuppressWarnings("unchecked")
                void setBounds(Object t, Object token, Rect bounds) {
                    ((List<String>) t).add("bounds " + token + "=" + bounds);
                }
                @SuppressWarnings("unchecked")
                void removeTask(Object t, Object token) { ((List<String>) t).add("remove " + token); }
            }
            static final FrameworkWindowingApi WINDOWING = new FrameworkWindowingApi();
            static final class FrameworkRuntime {
                static FrameworkRuntime current() { return new FrameworkRuntime(); }
                FrameworkWindowingApi windowing() { return WINDOWING; }
            }
            static final class HiddenTaskApi {
                static Object requireTaskToken(Object service, int displayId, int taskId) {
                    return "task" + taskId;
                }
                static Set<Integer> closed = new HashSet<>();
                static Object findTask(Object service, int displayId, int taskId) {
                    return closed.contains(taskId) ? null : "task" + taskId;
                }
                static Object getTaskToken(Object task) { return task; }
            }
            static final class TaskCaptionInsetsCommand {
                static void addCaptionInsetOperation(Object t, Object token, boolean exclude) { }
            }
            static final class ShellWindowTransitionExecutor {
                enum SystemTransition { CHANGE }
                static void applyAtomic(Object service, Class<?> type, Object transaction) {
                    log.add("apply " + transaction);
                }
            }
            static final class BoundedStateAwaiter {
                enum Reason { TASK_APPEARANCE, TASK_REMOVAL }
                static <T> T awaitFramework(Reason reason, long timeout, long interval,
                        java.util.function.Supplier<T> read, java.util.function.Predicate<T> done) {
                    final T value = read.get();
                    check(done.test(value), "awaited state was not reached");
                    return value;
                }
            }
            static final class ActivityOptions {
                static ActivityOptions makeBasic() { return new ActivityOptions(); }
                void setLaunchDisplayId(int displayId) { }
            }
            static final class FrameworkActivityLaunchApi {
                static Root launchInto;
                static void setRootTask(ActivityOptions options, Object token) { }
                static void avoidMoveToFront(ActivityOptions options) { }
                static int startActivity(Object service, Object intent, ActivityOptions options) {
                    final int[] leaves = launchInto.leaves;
                    final int[] next = Arrays.copyOf(leaves, leaves.length + 1);
                    next[leaves.length] = 77;
                    launchInto.leaves = next;
                    return 0;
                }
            }
            static final class WindowFrameActivity {
                static Object createIntent(int displayId, int appTaskId, WindowFrameGeometry geometry) {
                    return "frame for " + appTaskId;
                }
            }
            final Object mService = new Object();
            /** Roots behind HOME. */
            final Set<Integer> behind = new HashSet<>();
            boolean isBehindHome(int displayId, int rootTaskId) { return behind.contains(rootTaskId); }
            void submit(int displayId, FrameworkWindowingApi windowing, Object transaction,
                    ShellWindowTransitionExecutor.SystemTransition transition, String reason) {
                log.add(reason + " " + transaction);
            }
            """;

    private static void verifyLifecycle(final String scenario) throws Exception {
        RuntimeSourceFixture.verify(LIFECYCLE_STUBS + RuntimeSourceFixture.methods(
                        "ShellWindowFrames", "launchFrame", "exemptFromRecentsTrimming",
                        "childOf", "dismantle", "delete", "contains")
                .replace("FrameworkRootTaskApi.Root", "Root") + """
                public static void verify() throws Exception {
                    Fixture frames = new Fixture();
                """ + scenario + "}\n");
    }

    @Test public void aNewFrameIsExemptFromRecentsTrimmingBeforeItShows() throws Exception {
        verifyLifecycle("""
                WINDOWING.exempts = true;
                Root root = new Root(11, 10);
                FrameworkActivityLaunchApi.launchInto = root;
                final int frame = frames.launchFrame(0, 10, root, new WindowFrameGeometry(71, 16));
                check(frame == 77, "the application was taken for its frame: " + frame);
                check(log.equals(List.of("apply [trimmable task77=false]")),
                        "the frame was left to recents trimming: " + log);
                """);
    }

    @Test public void withoutAnExemptionAFrameStillStarts() throws Exception {
        verifyLifecycle("""
                WINDOWING.exempts = false;
                Root root = new Root(11, 11);
                FrameworkActivityLaunchApi.launchInto = root;
                check(frames.launchFrame(0, 10, root, new WindowFrameGeometry(71, 16)) == 77,
                        "frame did not start");
                check(log.isEmpty(), "an unsupported exemption was applied: " + log);
                """);
    }

    @Test public void aWindowBehindHomeStaysThereWithoutItsFrame() throws Exception {
        verifyLifecycle("""
                Root root = new Root(11, 10, 12);
                frames.behind.add(11);
                frames.dismantle(0, root, null, 12, 10, new Rect(100, 100, 900, 700));
                check(log.equals(List.of("unframe-desktop-window [reparent task10 to null top=false,"
                        + " mode task10=5, bounds task10=100,100,900,700, remove task12]",
                        "delete root 11")),
                        "a minimized window was shown again: " + log);
                log.clear();
                frames.behind.clear();
                frames.dismantle(0, root, null, 12, 10, new Rect(100, 100, 900, 700));
                check(log.equals(List.of("unframe-desktop-window [reparent task10 to null top=true,"
                        + " mode task10=5, bounds task10=100,100,900,700, remove task12]",
                        "delete root 11")),
                        "a shown window left the top: " + log);
                """);
    }

    @Test public void anApplicationMovedBehindHomeBecomesAFreeformWindowThere() throws Exception {
        verifyLifecycle("""
                Root root = new Root(11, 12);
                frames.behind.add(10);
                frames.dismantle(0, root, null, 12, 10, new Rect(100, 100, 900, 700));
                check(log.equals(List.of("unframe-desktop-window [mode task10=5,"
                        + " bounds task10=100,100,900,700, remove task12]", "delete root 11")),
                        "an application behind HOME was not left a freeform window there: " + log);
                """);
    }

    @Test public void aRootWithoutAWindowOnlyLosesItsFrame() throws Exception {
        verifyLifecycle("""
                frames.dismantle(0, new Root(11, 12), null, 12, -1, new Rect(100, 100, 900, 700));
                check(log.equals(List.of("unframe-desktop-window [remove task12]", "delete root 11")),
                        "a root without a window changed an application: " + log);
                """);
    }

    @Test public void anApplicationElsewhereIsLeftAlone() throws Exception {
        verifyLifecycle("""
                Root root = new Root(11, 12);
                frames.dismantle(0, root, null, 12, 10, new Rect(100, 100, 900, 700));
                check(log.equals(List.of("unframe-desktop-window [remove task12]", "delete root 11")),
                        "an application that left for another place was changed: " + log);
                log.clear();
                HiddenTaskApi.closed.add(10);
                frames.behind.add(10);
                frames.dismantle(0, new Root(13, 14), null, 14, 10, new Rect(100, 100, 900, 700));
                check(log.equals(List.of("unframe-desktop-window [remove task14]", "delete root 13")),
                        "a closed application was changed: " + log);
                """);
    }

    @Test public void aContentRootGoesBeforeItsWindowRoot() throws Exception {
        verifyLifecycle("""
                // Android deletes only an empty root: the window root holds its content root.
                frames.dismantle(0, new Root(11, 10, 12), new Root(13, 10), 12, 10,
                        new Rect(100, 100, 900, 700));
                check(log.equals(List.of("unframe-desktop-window [reparent task10 to null top=true,"
                        + " mode task10=5, bounds task10=100,100,900,700, remove task12]",
                        "delete root 13", "delete root 11")),
                        "the window root went before its content root: " + log);
                """);
    }
}
