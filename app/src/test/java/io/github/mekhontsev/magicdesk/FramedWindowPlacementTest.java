package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/**
 * Window bounds requests reach framed windows through their frames: a request that holds framed
 * windows is one transition, in which each frame places its window root, frame task and
 * application together with the request's other windows. A request without framed windows keeps
 * Android's ordinary task geometry.
 */
public final class FramedWindowPlacementTest {
    private static final String RECT = """
            static final class Rect {
                final int left, top, right, bottom;
                Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                boolean isEmpty() { return right <= left || bottom <= top; }
                public String toString() { return left + "," + top + "," + right + "," + bottom; }
            }
            static Rect at(int left) { return new Rect(left, 100, left + 500, 600); }
            """;

    @Test public void theObserverPlacesFramedAndOtherWindowsInOneTransition() throws Exception {
        RuntimeSourceFixture.verify(RECT + """
                static final List<String> log = new ArrayList<>();
                static final Object SERVICE = new Object();
                static final class FrameworkWindowingApi { }
                static final FrameworkWindowingApi WINDOWING = new FrameworkWindowingApi();
                static final class ShellWindowFrames {
                    static final class Placement {
                        final int taskId;
                        Placement(int taskId) { this.taskId = taskId; }
                        public String toString() { return "placement" + taskId; }
                    }
                    final Set<Integer> framed = new HashSet<>();
                    boolean isFramed(int taskId) { return framed.contains(taskId); }
                    Placement addPlacement(int displayId, int taskId, Rect bounds, boolean keepUnmoved,
                            FrameworkWindowingApi windowing, Object transaction) {
                        check(displayId == 7 && !keepUnmoved && transaction.equals("transaction"),
                                "a bounds request kept a frame or left its transaction");
                        if (!framed.contains(taskId)) return null;
                        log.add("frame " + taskId + "=" + bounds);
                        return new Placement(taskId);
                    }
                    void placed(List<Placement> placements) { log.add("placed " + placements); }
                }
                static boolean transitionFails;
                static final class TaskWindowingCommand {
                    interface FramedWindows {
                        boolean frames(int taskId);
                        boolean addPlacement(int taskId, Rect bounds, FrameworkWindowingApi windowing,
                                Object transaction) throws ReflectiveOperationException;
                    }
                    static void resizeBounds(Object service, int displayId, int[] taskIds, Rect[] bounds) {
                        check(service == SERVICE, "resized elsewhere");
                        log.add("task geometry " + displayId + " " + Arrays.toString(taskIds));
                    }
                    static void resizeBounds(Object service, int displayId, int[] taskIds, Rect[] bounds,
                            FramedWindows framed) throws ReflectiveOperationException {
                        check(service == SERVICE && displayId == 7, "placed elsewhere");
                        for (int i = 0; i < taskIds.length; i++) {
                            if (!framed.frames(taskIds[i])) {
                                log.add("geometry " + taskIds[i] + "=" + bounds[i]);
                            } else if (!framed.addPlacement(taskIds[i], bounds[i], WINDOWING, "transaction")) {
                                throw new IllegalStateException("framed window lost its frame");
                            }
                        }
                        if (transitionFails) throw new ReflectiveOperationException("transition did not commit");
                        log.add("committed");
                    }
                }
                static final class ShellDesktopFocusController {
                    static final class FocusTransfer implements AutoCloseable {
                        public void close() { log.add("focus settled"); }
                    }
                    FocusTransfer beginFocusTransfer() { log.add("focus transfer"); return new FocusTransfer(); }
                }
                static final class FullscreenTaskArea {
                    final Set<Integer> planes = new HashSet<>();
                    boolean ownsFullscreenTask(int taskId) { return planes.contains(taskId); }
                }
                final ShellWindowFrames mWindowFrames = new ShellWindowFrames();
                final FullscreenTaskArea mFullscreenTaskArea = new FullscreenTaskArea();
                final ShellDesktopFocusController mFocusController = new ShellDesktopFocusController();
                final Object mService = SERVICE;
                final int mConfiguredDisplayId = 7;
                """ + RuntimeSourceFixture.methods("ShellTaskObserver", "resizeDesktopWindows",
                        "framedWindows", "isFramedWindow") + """
                public static void verify() throws Exception {
                    Fixture observer = new Fixture();
                    observer.mWindowFrames.framed.add(11);
                    observer.resizeDesktopWindows(7, new int[]{10, 11, 12},
                            new Rect[]{at(0), at(1000), at(2000)});
                    check(log.equals(List.of("focus transfer", "geometry 10=0,100,500,600",
                            "frame 11=1000,100,1500,600", "geometry 12=2000,100,2500,600", "committed",
                            "placed [placement11]", "focus settled")),
                            "a framed window was not placed by its frame in the request's transition,"
                                    + " or was recorded before it committed: " + log);

                    log.clear();
                    observer.resizeDesktopWindows(7, new int[]{10, 12}, new Rect[]{at(0), at(2000)});
                    check(log.equals(List.of("task geometry 7 [10, 12]")),
                            "a request without framed windows left Android's task geometry: " + log);

                    log.clear();
                    observer.resizeDesktopWindows(3, new int[]{11}, new Rect[]{at(0)});
                    check(log.equals(List.of("task geometry 3 [11]")),
                            "a window of another display was placed by this Desktop's frames: " + log);

                    Fixture fullscreen = new Fixture();
                    fullscreen.mWindowFrames.framed.add(11);
                    fullscreen.mFullscreenTaskArea.planes.add(11);
                    log.clear();
                    fullscreen.resizeDesktopWindows(7, new int[]{11}, new Rect[]{at(0)});
                    check(log.equals(List.of("task geometry 7 [11]")),
                            "a window that left its frame for a fullscreen plane was placed by the frame");

                    log.clear();
                    transitionFails = true;
                    try {
                        observer.resizeDesktopWindows(7, new int[]{11}, new Rect[]{at(1000)});
                        check(false, "a failed placement succeeded");
                    } catch (ReflectiveOperationException expected) {
                        check(expected.getMessage().equals("transition did not commit"), "lost the cause");
                    }
                    check(!log.contains("placed [placement11]") && log.contains("focus settled"),
                            "a failed placement was recorded, or kept focus suspended: " + log);
                }
                """);
    }

    @Test public void theShellPlacesWindowsThroughTheDesktopOfTheirDisplay() throws Exception {
        RuntimeSourceFixture.verify(RECT + """
                static final Object SERVICE = new Object();
                static final List<String> placed = new ArrayList<>();
                static final class TaskObserverManager {
                    void resizeDesktopWindows(Object service, int displayId, int[] taskIds, Rect[] bounds)
                            throws ReflectiveOperationException {
                        check(service == SERVICE, "service changed");
                        placed.add(displayId + " " + Arrays.toString(taskIds) + " " + Arrays.toString(bounds));
                    }
                }
                final TaskObserverManager mTaskObserverManager = new TaskObserverManager();
                static final class HiddenTaskApi { static Object getService() { return SERVICE; } }
                static final class FailureDiagnostics {
                    static RuntimeException binderFailure(String message, Throwable error) {
                        return new IllegalStateException(message, error);
                    }
                }
                """ + RuntimeSourceFixture.methods("ShellCommandService", "resizeTaskBounds") + """
                public static void verify() {
                    Fixture shell = new Fixture();
                    shell.resizeTaskBounds(7, new int[]{10, 11, 12}, new Rect[]{at(0), at(1000), at(2000)});
                    check(placed.equals(List.of(
                            "7 [10, 11, 12] [0,100,500,600, 1000,100,1500,600, 2000,100,2500,600]")),
                            "a request was split or reordered: " + placed);

                    placed.clear();
                    for (Runnable invalid : List.<Runnable>of(
                            () -> shell.resizeTaskBounds(7, null, new Rect[0]),
                            () -> shell.resizeTaskBounds(7, new int[]{10}, null),
                            () -> shell.resizeTaskBounds(7, new int[]{10, 12}, new Rect[]{at(0)}))) {
                        try {
                            invalid.run();
                            check(false, "an invalid request was accepted");
                        } catch (IllegalStateException expected) {
                            check(expected.getCause() instanceof IllegalArgumentException, "wrong failure");
                        }
                    }
                    check(placed.isEmpty(), "an invalid request placed windows");
                }
                """);
    }

    @Test public void aDisplayWithoutADesktopPlacesFreeformWindows() throws Exception {
        RuntimeSourceFixture.verify(RECT + """
                static final List<String> log = new ArrayList<>();
                static final Object SERVICE = new Object();
                static final class TaskWindowingCommand {
                    static void resizeBounds(Object service, int displayId, int[] taskIds, Rect[] bounds) {
                        check(service == SERVICE, "resized elsewhere");
                        log.add("task geometry display=" + displayId);
                    }
                }
                static final class Observer {
                    void resizeDesktopWindows(int displayId, int[] taskIds, Rect[] bounds) {
                        log.add("desktop display=" + displayId);
                    }
                }
                static final class Session {
                    final int displayId;
                    final Observer observer = new Observer();
                    Session(int displayId) { this.displayId = displayId; }
                }
                final Object mLock = new Object();
                final Map<Object, Session> mSessions = new HashMap<>();
                """ + RuntimeSourceFixture.methods("ShellTaskObserverManager", "resizeDesktopWindows") + """
                public static void verify() throws Exception {
                    Fixture manager = new Fixture();
                    manager.mSessions.put("callback", new Session(7));
                    manager.resizeDesktopWindows(SERVICE, 7, new int[]{11}, new Rect[]{at(0)});
                    manager.resizeDesktopWindows(SERVICE, 3, new int[]{11}, new Rect[]{at(0)});
                    check(log.equals(List.of("desktop display=7", "task geometry display=3")),
                            "placements: " + log);
                }
                """);
    }
}
