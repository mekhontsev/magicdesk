package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/** Executes the production allocation branch without display or GPU resources. */
public final class ProtectedVirtualDisplayTest {
    @Test public void failedRemovalClosesLocalOwnersButCanRetryAndroidRelease() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                boolean mReleased, mDisplayReleased;
                int wakes;
                static class Display {
                    int calls;
                    void release() { if (++calls == 1) throw new IllegalStateException("binder"); }
                }
                static class Output {
                    int closes, detaches;
                    void setOnImageAvailableListener(Object listener, Object handler) { detaches++; }
                    void close() { closes++; }
                }
                final Display mDisplay = new Display();
                final Output mOutput = new Output();
                void releasePresentationWakeLock() { wakes++; throw new IllegalStateException("wake"); }
                public static void verify() {
                    var f = new Fixture();
                    try { f.release(); throw new AssertionError("removal accepted"); }
                    catch (IllegalStateException expected) {
                        check(expected.getMessage().equals("binder") && expected.getSuppressed().length == 1,
                                "lost Android or wake error");
                    }
                    check(f.mReleased && f.mOutput.closes == 1 && f.mOutput.detaches == 1, "live local sink");
                    f.release(); f.release();
                    check(f.mDisplay.calls == 2 && f.wakes == 1 && f.mOutput.closes == 1, "wrong retry scope");
                }
                """ + RuntimeSourceFixture.methods("FrameworkVirtualDisplayApi", "release"), "ResourceCleanup");
    }

    @Test public void permissionAndProtectedSinkFormOneCreationContract() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static final String SECURE_OUTPUT_PERMISSION = "secure-output";
                static final String UNLOCKED_DISPLAY_PERMISSION = "unlocked-display";
                static class Context {
                    boolean allowed;
                    boolean unlockedAllowed;
                    DisplayManager getSystemService(Class<?> type) { return manager; }
                }
                static final DisplayManager manager = new DisplayManager();
                static class DisplayManager {
                    static final int VIRTUAL_DISPLAY_FLAG_SECURE = 4;
                    boolean dropSecure;
                    boolean dropUnlocked;
                    int creations;
                    VirtualDisplay last;
                    VirtualDisplay createVirtualDisplay(String name, int w, int h, int dpi, Object surface, int flags) {
                        creations++;
                        return last = new VirtualDisplay((dropSecure ? flags & ~4 : flags)
                                & (dropUnlocked ? ~8 : -1));
                    }
                }
                static class Display {
                    static final int FLAG_SECURE = 4;
                    static final int FLAG_PRIVATE = 16;
                    final int flags;
                    Display(int flags) { this.flags = flags; }
                    int getFlags() { return flags; }
                }
                static class VirtualDisplay {
                    static boolean rejectRelease;
                    final Display display;
                    boolean released;
                    VirtualDisplay(int flags) { display = new Display(flags); }
                    Display getDisplay() { return display; }
                    void release() { released = true; if (rejectRelease) throw new IllegalStateException("release"); }
                }
                static class PixelFormat { static final int RGBA_8888 = 1; }
                static class ImageFormat { static final int PRIVATE = 34; }
                static class HardwareBuffer {
                    static final long USAGE_GPU_SAMPLED_IMAGE = 256, USAGE_PROTECTED_CONTENT = 16384;
                }
                static class ImageReader {
                    static int creations;
                    static ImageReader last;
                    int format; long usage; boolean closed;
                    static ImageReader newInstance(int w, int h, int format, int count) {
                        return newInstance(w, h, format, count, 3);
                    }
                    static ImageReader newInstance(int w, int h, int format, int count, long usage) {
                        creations++; last = new ImageReader(); last.format = format; last.usage = usage; return last;
                    }
                    Object getSurface() { return this; }
                    void close() { closed = true; }
                }
                static class OwnedDisplay {
                    final VirtualDisplay display; final ImageReader sink;
                    OwnedDisplay(Context c, VirtualDisplay d, ImageReader s) { display = d; sink = s; }
                }
                static boolean canCreateProtectedDisplay(Context c) { return c.allowed; }
                static boolean canCreateAlwaysUnlockedDisplay(Context c) { return c.unlockedAllowed; }
                final int mAlwaysUnlocked = 8;
                static int virtualFlag(String n) { return 8; }
                static int creationFlags(boolean privateWindow) { return privateWindow ? Display.FLAG_PRIVATE : 1; }
                public static void verify() throws Exception {
                    Fixture api = new Fixture(); Context context = new Context();
                    VirtualDisplaySpec secure = new VirtualDisplaySpec(800, 600, 160, true);
                    try { api.create(context, secure, false); throw new AssertionError("permission ignored"); }
                    catch (SecurityException expected) { }
                    check(ImageReader.creations == 0 && manager.creations == 0, "resources allocated before permission check");
                    OwnedDisplay normal = api.create(context, new VirtualDisplaySpec(800, 600, 160), false);
                    check(normal.display.display.flags == 1 && normal.sink.format == PixelFormat.RGBA_8888,
                            "ordinary creation changed without permission");
                    context.allowed = true;
                    OwnedDisplay protectedDisplay = api.create(context, secure, false);
                    check(protectedDisplay.display.display.flags == 5, "secure display flag omitted");
                    check(protectedDisplay.sink.format == ImageFormat.PRIVATE && protectedDisplay.sink.usage == 16640,
                            "protected source has a CPU-readable sink");
                    manager.dropSecure = true;
                    try { api.create(context, secure, false); throw new AssertionError("silent protection downgrade"); }
                    catch (IllegalStateException expected) { }
                    check(manager.last.released && ImageReader.last.closed, "rejected display resources leaked");
                    VirtualDisplaySpec unlocked = new VirtualDisplaySpec(800, 600, 160).withAlwaysUnlocked(true);
                    int previous = manager.creations;
                    try { api.create(context, unlocked, false); throw new AssertionError("unlock permission ignored"); }
                    catch(SecurityException expected) { }
                    check(manager.creations == previous, "unlocked display allocated before permission check");
                    context.unlockedAllowed = true;
                    OwnedDisplay background = api.create(context, unlocked, false);
                    check(background.display.display.flags == 9, "unlock flag lost or conflated with secure");
                    manager.dropUnlocked = true;
                    try { api.create(context, unlocked, false); throw new AssertionError("silent keyguard policy downgrade"); }
                    catch(IllegalStateException expected) { }
                    check(manager.last.released && ImageReader.last.closed, "unlocked failure leaked resources");
                    VirtualDisplay.rejectRelease = true;
                    try { api.create(context, unlocked, false); throw new AssertionError("silent keyguard policy downgrade"); }
                    catch (IllegalStateException expected) {
                        check(expected.getMessage().contains("always-unlocked"), "cleanup masked the creation failure");
                        check(expected.getSuppressed().length == 1, "missing cleanup failure");
                    }
                    check(ImageReader.last.closed, "display release failure leaked its frame sink");
                }
                """ + RuntimeSourceFixture.methods("FrameworkVirtualDisplayApi", "create"), "VirtualDisplaySpec", "ResourceCleanup");
    }
}
