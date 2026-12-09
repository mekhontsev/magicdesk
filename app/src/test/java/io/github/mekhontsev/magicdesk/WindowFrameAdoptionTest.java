package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.nio.file.Files;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

/**
 * Android keeps a window root when the privileged service that framed it ends, with the frame and
 * the application inside. The next service takes such a window on as a session first configures
 * its display, recognizing the root by its frame, whose intent data names the application it
 * frames, so the window keeps its frame, mode and place. A window that the session does not frame
 * returns to freeform, and a root left with only its frame goes. Roots that are not MagicDesk's,
 * and roots that a window is still entering, are left alone.
 */
public final class WindowFrameAdoptionTest {
    @Test public void aRootWithAFrameAndItsApplicationInItsContentRootIsAWindow() {
        // The content root 13 holds the application, so it is no leaf of its own.
        assertEquals(new ShellWindowFrames.Orphan(11, 12, 13, 10),
                ShellWindowFrames.orphan(11, new int[] {12, 10}, 13, Map.of(12, 10)));
        assertEquals(new ShellWindowFrames.Orphan(11, 12, 13, 10),
                ShellWindowFrames.orphan(11, new int[] {10, 12}, 13, Map.of(12, 10)));
    }

    @Test public void aRootLeftWithOnlyItsFrameIsAnOrphanFrame() {
        assertEquals(new ShellWindowFrames.Orphan(11, 12, -1, -1),
                ShellWindowFrames.orphan(11, new int[] {12}, -1, Map.of(12, 10)));
        // An empty content root is a leaf of its own.
        assertEquals(new ShellWindowFrames.Orphan(11, 12, 13, -1),
                ShellWindowFrames.orphan(11, new int[] {12, 13}, 13, Map.of(12, 10)));
        assertEquals(new ShellWindowFrames.Orphan(11, 12, 13, -1),
                ShellWindowFrames.orphan(11, new int[] {13, 12}, 13, Map.of(12, 10)));
    }

    @Test public void onlyAFrameBesideTheApplicationItWasStartedForMakesAWindow() {
        // A frame beside another application, two frames, a third task, no frame, or no leaves.
        assertNull(ShellWindowFrames.orphan(11, new int[] {12, 14}, 13, Map.of(12, 10)));
        assertNull(ShellWindowFrames.orphan(11, new int[] {12, 14}, 13, Map.of(12, 10, 14, 10)));
        assertNull(ShellWindowFrames.orphan(11, new int[] {12, 10, 14}, 13, Map.of(12, 10)));
        assertNull(ShellWindowFrames.orphan(11, new int[] {10, 14}, 13, Map.of()));
        assertNull(ShellWindowFrames.orphan(11, new int[0], 13, Map.of(12, 10)));
        assertNull(ShellWindowFrames.orphan(11, new int[] {13}, 13, Map.of(12, 10)));
        assertNull(ShellWindowFrames.orphan(11, null, 13, Map.of(12, 10)));
    }

    @Test public void anApplicationOutsideAContentRootMakesNoWindow() {
        // Beside its frame in a root without a content root, or beside an empty content root.
        assertNull(ShellWindowFrames.orphan(11, new int[] {12, 10}, -1, Map.of(12, 10)));
        assertNull(ShellWindowFrames.orphan(11, new int[] {12, 10, 13}, 13, Map.of(12, 10)));
    }

    @Test public void aFrameTaskThatIsItsOwnRootHoldsNoWindow() {
        assertNull(ShellWindowFrames.orphan(12, new int[] {12}, -1, Map.of(12, 10)));
    }

    @Test public void aFrameNamesTheApplicationItFramesInItsIntentData() throws Exception {
        RuntimeSourceFixture.verify("static final String SCHEME = \"" + frameScheme() + "\";\n"
                + RuntimeSourceFixture.methods("WindowFrameActivity", "frameData", "framedTaskId")
                + """
                public static void verify() {
                    check(framedTaskId(frameData(0, 3326), 0) == 3326
                            && framedTaskId(frameData(2, 7), 2) == 7,
                            "a frame's data did not name its application");
                    check(framedTaskId(frameData(2, 7), 0) == -1 && framedTaskId(frameData(0, 7), 10) == -1,
                            "a frame of another display named an application");
                    check(framedTaskId(null, 0) == -1
                            && framedTaskId("content://media/0/7", 0) == -1
                            && framedTaskId(frameData(0, 7) + "/8", 0) == -1
                            && framedTaskId(SCHEME + ":0/", 0) == -1
                            && framedTaskId(SCHEME + ":0/-4", 0) == -1,
                            "data that is no frame's named an application");
                }
                """);
    }

    @Test public void windowsWaitUntilDesktopDecidesWhetherItFramesWindows() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                RuntimeSourceFixture.methods("ShellTaskObserver", "settlesOrphanFrames") + """
                public static void verify() {
                    final WindowFraming framed = WindowFraming.framed(new WindowFrameGeometry(71, 16));
                    // After a privileged service restart Desktop cannot say whether the device frames
                    // windows until its setup audit returns; the windows must not return to freeform.
                    check(!settlesOrphanFrames(false, WindowFraming.UNDECIDED),
                            "framed windows were settled before Desktop decided its framing");
                    check(settlesOrphanFrames(false, framed),
                            "framed windows were not taken on once the session framed windows");
                    check(settlesOrphanFrames(false, WindowFraming.UNFRAMED),
                            "framed windows waited in a session that frames none");
                    check(!settlesOrphanFrames(true, framed)
                            && !settlesOrphanFrames(true, WindowFraming.UNFRAMED),
                            "framed windows were settled twice");
                }
                """, "WindowFraming", "WindowFrameGeometry", "ShellBounds");
    }

    @Test public void framedWindowsOfAServiceThatEndedAreTakenOnAsTheyAre() throws Exception {
        verifyAdoption("""
                window(11, 12, 10, new Rect(100, 100, 900, 700), new Rect(116, 171, 884, 684));
                // A maximized window whose controls the title strip carries.
                window(21, 22, 20, WORK, WORK);
                // A maximized window with its title bar.
                window(81, 82, 80, WORK, new Rect(0, 176, 3392, 2273));
                // A window root left with only its frame, and one with its frame and empty
                // content root.
                frame(32, 30);
                root(31, 6, 1, new Rect(200, 200, 600, 600), 32);
                frame(35, 33);
                CONTENT.put(34, 1034);
                root(34, 6, 1, new Rect(200, 200, 600, 600), 35, 1034);
                // A root whose application sits beside its frame, without a content root.
                app(90, new Rect(116, 171, 884, 684));
                frame(92, 90);
                root(91, 6, 1, new Rect(100, 100, 900, 700), 92, 90);
                // A multi-window root of another owner.
                app(40, new Rect(0, 105, 1696, 2273));
                root(41, 6, 1, new Rect(0, 105, 1696, 2273), 40);
                // A root still waiting for its window, one of another task area and one whose frame
                // belongs to another display.
                window(51, 52, 50, new Rect(100, 100, 900, 700), new Rect(116, 171, 884, 684));
                frames.mPreparedRoots.add(51);
                app(60, new Rect(116, 171, 884, 684));
                frame(62, 60);
                root(61, 6, 7, new Rect(100, 100, 900, 700), 62, 60);
                app(70, new Rect(116, 171, 884, 684));
                TASKS.add(new Task(72, new Intent(FRAME, WindowFrameActivity.frameData(3, 70)), null));
                root(71, 6, 1, new Rect(100, 100, 900, 700), 72, 70);
                // HOME, a fullscreen root.
                root(1, 1, 1, WORK, 1);

                final int[] windows = frames.adopt(0);
                check(Arrays.equals(windows, new int[] {10, 20, 80}),
                        "the windows taken on: " + Arrays.toString(windows));
                check(frames.mFrames.keySet().equals(Set.of(10, 20, 80)),
                        "frames recorded: " + frames.mFrames.keySet());
                final Frame floating = frames.mFrames.get(10);
                check(floating.root.taskId == 11 && floating.content.taskId == 1011
                        && floating.frameTaskId == 12
                        && floating.window.toString().equals("100,100,900,700")
                        && floating.geometry.equals(new WindowFrameGeometry(71, 16))
                        && floating.style.equals(new WindowFrameGeometry(71, 16)),
                        "a floating window lost its frame");
                check(frames.mFrames.get(20).geometry.equals(WindowFrameGeometry.NONE),
                        "a maximized window without a title bar gained one");
                check(frames.mFrames.get(80).geometry.equals(new WindowFrameGeometry(71, 0)),
                        "a maximized window lost its title bar");
                check(log.equals(List.of(
                        "dismantle root 31 content -1 frame 32 app -1 at 200,200,600,600",
                        "dismantle root 34 content 1034 frame 35 app -1 at 200,200,600,600")),
                        "only the roots left with their frame may change: " + log);
                check(frames.errors.isEmpty(), "errors: " + frames.errors);
                """);
    }

    @Test public void aWindowTakesDesktopsOwnTitleBarAndBorder() throws Exception {
        verifyAdoption("""
                // The service that framed these windows used a smaller title bar and border.
                window(11, 12, 10, new Rect(100, 100, 900, 700), new Rect(112, 160, 888, 688));
                window(21, 22, 20, WORK, new Rect(0, 165, 3392, 2273));
                window(31, 32, 30, WORK, WORK);
                final int[] windows = frames.adopt(0);
                check(Arrays.equals(windows, new int[] {10, 20, 30}),
                        "the windows taken on: " + Arrays.toString(windows));
                check(log.equals(List.of(
                        "place 10 at 100,100,900,700 WindowFrameGeometry[title=71, border=16]",
                        "place 20 at 0,105,3392,2273 WindowFrameGeometry[title=71, border=0]")),
                        "windows did not take Desktop's own frame: " + log);
                """);
    }

    @Test public void aWindowThatCannotBeFramedReturnsToFreeform() throws Exception {
        verifyAdoption("""
                window(11, 12, 10, new Rect(100, 100, 900, 700), new Rect(116, 171, 884, 684));
                // An application that does not sit in its frame.
                window(21, 22, 20, new Rect(100, 100, 900, 700), new Rect(116, 171, 880, 684));
                // An application without a running activity.
                frame(32, 30);
                CONTENT.put(31, 1031);
                root(31, 6, 1, new Rect(100, 100, 900, 700), 32, 30);
                int[] windows = frames.adopt(0);
                check(Arrays.equals(windows, new int[] {10, 20})
                        && frames.mFrames.keySet().equals(Set.of(10)),
                        "windows: " + Arrays.toString(windows) + " frames: " + frames.mFrames.keySet());
                check(log.equals(List.of(
                        "dismantle root 21 content 1021 frame 22 app 20 at 100,100,900,700")),
                        "a window outside its frame was not returned to freeform: " + log);

                // While Desktop does not frame windows, every window returns to freeform.
                Fixture system = new Fixture();
                system.mStyle = null;
                log.clear();
                windows = system.adopt(0);
                check(Arrays.equals(windows, new int[] {10, 20}) && system.mFrames.isEmpty(),
                        "windows: " + Arrays.toString(windows));
                check(log.equals(List.of(
                        "dismantle root 11 content 1011 frame 12 app 10 at 100,100,900,700",
                        "dismantle root 21 content 1021 frame 22 app 20 at 100,100,900,700")),
                        "a window kept its frame while Desktop frames none: " + log);
                """);
    }

    @Test public void aRootThatCannotBeTakenOnLeavesTheOthers() throws Exception {
        verifyAdoption("""
                window(66, 67, 65, new Rect(100, 100, 900, 700), new Rect(116, 171, 884, 684));
                window(11, 12, 10, new Rect(100, 100, 900, 700), new Rect(116, 171, 884, 684));
                window(21, 22, 20, new Rect(100, 100, 900, 700), new Rect(116, 171, 884, 684));
                GONE.add(21);
                frames.mFrames.put(30, new Frame(0, 30, new Root(31), new Root(1031), 32, WORK,
                        new WindowFrameGeometry(71, 16), new WindowFrameGeometry(71, 0)));
                window(31, 32, 30, WORK, new Rect(0, 176, 3392, 2273));
                final int[] windows = frames.adopt(0);
                check(Arrays.equals(windows, new int[] {10}),
                        "the windows taken on: " + Arrays.toString(windows));
                check(frames.errors.size() == 1 && frames.errors.get(0).contains("66"),
                        "a failed root was not reported: " + frames.errors);
                check(frames.mFrames.keySet().equals(Set.of(30, 10)) && log.isEmpty(),
                        "a framed window was taken on again, or a root that went was: "
                                + frames.mFrames.keySet() + " " + log);

                frames.mClosed = true;
                check(frames.adopt(0).length == 0, "closed frames took on a window");
                """);
    }

    private static void verifyAdoption(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", STUBS
                + "static final class WindowFrameActivity {\n"
                + "static final String SCHEME = \"" + frameScheme() + "\";\n"
                + RuntimeSourceFixture.methods("WindowFrameActivity", "frameData", "framedTaskId")
                + "static boolean isFrameComponentName(String name) { return FRAME.equals(name); }\n}\n"
                + (RuntimeSourceFixture.methods("ShellWindowFrames", "adopt", "adoptOrphan", "orphan",
                        "holdsFrame", "frameBetween", "styled", "contains", "isInfrastructure")
                + RuntimeSourceFixture.nestedClass("ShellWindowFrames", "Orphan"))
                        .replace("FrameworkRootTaskApi.Root", "Root")
                + """
                public static void verify() throws Exception {
                    TASKS.clear();
                    ROOT_INFOS.clear();
                    CONTENT.clear();
                    GONE.clear();
                    log.clear();
                    Fixture frames = new Fixture();
                    class Scenario {
                        void app(int id, Rect bounds) {
                            TASKS.add(new Task(id, new Intent("com.example/.Main", null), bounds));
                        }
                        void frame(int id, int appTaskId) {
                            TASKS.add(new Task(id, new Intent(FRAME,
                                    WindowFrameActivity.frameData(0, appTaskId)), null));
                        }
                        void root(int id, int mode, int area, Rect bounds, Integer... leaves) {
                            ROOT_INFOS.add(new RootInfo(id, mode, area, bounds,
                                    Arrays.stream(leaves).mapToInt(Integer::intValue).toArray()));
                        }
                        /**
                         * A framed window: its root, frame and application, frame at the bottom;
                         * its content root holds the application and is no leaf of its own.
                         */
                        void window(int root, int frame, int app, Rect window, Rect content) {
                            app(app, content);
                            frame(frame, app);
                            CONTENT.put(root, 1000 + root);
                            root(root, 6, 1, window, frame, app);
                        }
                        void run() throws Exception {
                """ + scenario + """
                        }
                    }
                    new Scenario().run();
                }
                """, "WindowFrameGeometry", "ShellBounds");
    }

    /** The scheme of a frame's intent data, as {@link WindowFrameActivity} declares it. */
    private static String frameScheme() throws Exception {
        final Matcher scheme = Pattern.compile("String SCHEME = \"([^\"]+)\";").matcher(
                Files.readString(RuntimeSourceFixture.sourcePath("WindowFrameActivity")));
        if (!scheme.find()) throw new AssertionError("WindowFrameActivity declares no frame scheme");
        return scheme.group(1);
    }

    private static final String STUBS = """
            static final String TAG = "test";
            static final List<String> log = new ArrayList<>();
            static final class Log {
                static void i(String tag, String message) { }
                static void w(String tag, String message, Throwable error) { }
            }
            static final class Rect {
                final int left, top, right, bottom;
                Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                boolean isEmpty() { return right <= left || bottom <= top; }
                @Override public boolean equals(Object o) {
                    return o instanceof Rect r && r.toString().equals(toString());
                }
                @Override public int hashCode() { return toString().hashCode(); }
                @Override public String toString() { return left + "," + top + "," + right + "," + bottom; }
                String toShortString() { return "[" + this + "]"; }
            }
            static final Rect WORK = new Rect(0, 105, 3392, 2273);
            static final class FrameworkTaskSnapshot { static final int WINDOWING_MODE_MULTI_WINDOW = 6; }
            static final class TaskDisplayAreaHandle {
                enum Parent {
                    DEFAULT_TASK_CONTAINER;
                    int featureId() { return 1; }
                }
            }
            static final String FRAME = "app/frame";
            static final class ComponentName {
                final String name;
                ComponentName(String name) { this.name = name; }
                String flattenToString() { return name; }
            }
            static final class Intent {
                final ComponentName component;
                final String data;
                Intent(String component, String data) {
                    this.component = new ComponentName(component);
                    this.data = data;
                }
                ComponentName getComponent() { return component; }
                String getDataString() { return data; }
            }
            record Task(int id, Intent intent, Rect bounds) { }
            record RootInfo(int id, int mode, int area, Rect bounds, int[] leaves) { }
            static final List<Task> TASKS = new ArrayList<>();
            static final List<RootInfo> ROOT_INFOS = new ArrayList<>();
            static final class HiddenTaskApi {
                static List<?> getTasks(Object service, int displayId, int max) {
                    check(max == Integer.MAX_VALUE, "minimized windows were not inventoried");
                    return TASKS;
                }
                static List<?> getRootTaskInfos(Object service, int displayId) { return ROOT_INFOS; }
                static int getTaskId(Object task) {
                    return task instanceof Task t ? t.id() : ((RootInfo) task).id();
                }
                static Intent getTaskBaseIntent(Object task) { return ((Task) task).intent(); }
                static int getTaskWindowingMode(Object root) { return ((RootInfo) root).mode(); }
                static int getTaskDisplayAreaFeatureId(Object root) { return ((RootInfo) root).area(); }
                static int[] getRootTaskChildTaskIds(Object root) { return ((RootInfo) root).leaves(); }
                static Rect readBounds(Object task) {
                    return task instanceof Task t ? t.bounds() : ((RootInfo) task).bounds();
                }
            }
            /** The content root in each window root. */
            static final Map<Integer, Integer> CONTENT = new HashMap<>();
            static final class Root {
                final int taskId;
                Root(int taskId) { this.taskId = taskId; }
                List<Root> nestedRoots() {
                    return CONTENT.containsKey(taskId) ? List.of(new Root(CONTENT.get(taskId)))
                            : List.of();
                }
            }
            /** Roots that went before they were taken on. */
            static final Set<Integer> GONE = new HashSet<>();
            static final class FrameworkRootTaskApi {
                static Root existing(Object service, int displayId, int rootTaskId)
                        throws ReflectiveOperationException {
                    if (rootTaskId == 66) throw new IllegalStateException("root 66 is unavailable");
                    return GONE.contains(rootTaskId) ? null : new Root(rootTaskId);
                }
            }
            static final class Frame {
                final int displayId;
                final int appTaskId;
                final Root root;
                final Root content;
                int frameTaskId;
                Rect window;
                WindowFrameGeometry style;
                WindowFrameGeometry geometry;
                Frame(int displayId, int appTaskId, Root root, Root content, int frameTaskId,
                        Rect window, WindowFrameGeometry style, WindowFrameGeometry geometry) {
                    this.displayId = displayId; this.appTaskId = appTaskId; this.root = root;
                    this.content = content; this.frameTaskId = frameTaskId; this.window = window;
                    this.style = style; this.geometry = geometry;
                }
            }
            interface Listener { void onError(String error); }
            final Object mService = new Object();
            final Map<Integer, Frame> mFrames = new LinkedHashMap<>();
            final Set<Integer> mPreparedRoots = new HashSet<>();
            final List<String> errors = new ArrayList<>();
            final Listener mListener = errors::add;
            boolean mClosed;
            WindowFrameGeometry mStyle = new WindowFrameGeometry(71, 16);
            Rect mWorkArea = WORK;
            void dismantle(int displayId, Root root, Root content, int frameTaskId, int appTaskId,
                    Rect window) throws ReflectiveOperationException {
                log.add("dismantle root " + root.taskId + " content "
                        + (content == null ? -1 : content.taskId) + " frame " + frameTaskId
                        + " app " + appTaskId + " at " + window);
            }
            void place(Frame frame, Rect window, WindowFrameGeometry geometry)
                    throws ReflectiveOperationException {
                log.add("place " + frame.appTaskId + " at " + window + " " + geometry);
                frame.window = window;
                frame.geometry = geometry;
            }
            """;
}
