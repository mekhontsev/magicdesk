package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/**
 * A Desktop window that leaves Desktop, as before a move to another display, reaches Android as
 * the freeform window it was: its frame goes before its fullscreen plane, if any, is released.
 */
public final class FramedWindowReleaseTest {
    private static final String STUBS = """
            static final String TAG = "test";
            static final List<String> log = new ArrayList<>();
            static final class Log { static void w(String tag, String message, Throwable error) { } }
            static final class FrameworkTaskSnapshot { static final int WINDOWING_MODE_FULLSCREEN = 1; }
            static final class HiddenTaskApi {
                static Object findTask(Object service, int displayId, int taskId)
                        throws ReflectiveOperationException {
                    return "task" + taskId;
                }
                static int getTaskWindowingMode(Object task) throws ReflectiveOperationException {
                    return 6;
                }
                record DisplayTasks(Object service, int displayId) {
                    Object find(int taskId) throws ReflectiveOperationException {
                        return findTask(service, displayId, taskId);
                    }
                }
            }
            static final class Ownership {
                final Set<Integer> desktop = new HashSet<>(List.of(10, 11));
                boolean isDesktopHostTask(int taskId) { return taskId == 1; }
                boolean isRememberedDesktopTask(int taskId) { return desktop.contains(taskId); }
                void beginRelease(int[] taskIds) { log.add("begin release " + Arrays.toString(taskIds)); }
                void finishRelease(int[] taskIds, long sequence) {
                    log.add("finish release " + Arrays.toString(taskIds));
                }
                void markDesktop(int taskId) { log.add("keep " + taskId); }
            }
            static final class Forgetful {
                void release(int taskId) { }
                void forget(int taskId) { }
                void onTaskRemoved(int taskId) { }
            }
            static final class Frames {
                int failing = -1;
                boolean unframe(int taskId) throws ReflectiveOperationException {
                    if (taskId == failing) throw new IllegalStateException("unframe failed");
                    log.add("unframe " + taskId);
                    return true;
                }
            }
            static final class FullscreenTaskArea {
                boolean ownsFullscreenTask(int taskId) { return false; }
                void releaseToAndroid(Object service, int displayId, int[] taskIds)
                        throws ReflectiveOperationException {
                    log.add("release to android " + Arrays.toString(taskIds));
                }
            }
            static final class Observations { long nextSampleSequence() { return 1L; } }
            static final class ShellDesktopFocusController {
                interface FocusTransfer extends AutoCloseable { @Override void close(); }
                FocusTransfer beginFocusTransfer() { return () -> { }; }
            }
            final Object mService = new Object();
            final int mConfiguredDisplayId = 7;
            final boolean mClosed = false;
            final Ownership mDesktopOwnership = new Ownership();
            final Forgetful mFreeformPolicy = new Forgetful();
            final Forgetful mMigrationGuard = new Forgetful();
            final Forgetful mTaskActivityModeGuard = new Forgetful();
            final Forgetful mFreeformCleanup = new Forgetful();
            final Frames mWindowFrames = new Frames();
            final FullscreenTaskArea mFullscreenTaskArea = new FullscreenTaskArea();
            final Observations mTaskObservations = new Observations();
            final ShellDesktopFocusController mFocusController = new ShellDesktopFocusController();
            void reportDesktopTaskOwnership() { }
            void signalChange(String reason) { }
            static String usefulMessage(Throwable error) { return error.getMessage(); }
            """;

    @Test public void framesGoBeforeTheWindowsReachAndroid() throws Exception {
        RuntimeSourceFixture.verify(STUBS + RuntimeSourceFixture.methods("ShellTaskObserver",
                "releaseDesktopTasks") + """
                public static void verify() throws Exception {
                    Fixture observer = new Fixture();
                    observer.releaseDesktopTasks(new int[]{10, 11});
                    check(log.equals(List.of("begin release [10, 11]", "unframe 10", "unframe 11",
                            "release to android [10, 11]", "finish release [10, 11]")),
                            "Android received a window with its frame: " + log);

                    log.clear();
                    observer = new Fixture();
                    observer.mWindowFrames.failing = 11;
                    try {
                        observer.releaseDesktopTasks(new int[]{10, 11});
                        check(false, "a window that kept its frame was released");
                    } catch (IllegalStateException expected) {
                        check(!log.contains("release to android [10, 11]"),
                                "a window that kept its frame reached Android: " + log);
                        check(log.contains("keep 10") && log.contains("keep 11"),
                                "windows that stayed were no longer Desktop's: " + log);
                    }
                }
                """);
    }
}
