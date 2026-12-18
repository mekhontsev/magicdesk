package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ShellServiceShutdownTest {
    @Test public void failedOwnerCannotStrandOtherOwnersOrKeepTheServiceAlive() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static final List<String> closed = new ArrayList<>();
                static final String TAG = "";
                static class Log {
                    static void i(String t, String m) { }
                    static void e(String t, String m, Throwable cause) { }
                }
                static class System {
                    static int status = -1;
                    static void exit(int code) { status = code; }
                }
                record Owner(String name) {
                    void close() {
                        closed.add(name);
                        if (name.equals("displays")) throw new IllegalStateException(name);
                    }
                }
                final Owner mGestures = new Owner("gestures"),
                        mBackgroundWork = new Owner("work"), mUiAutomation = new Owner("ui"),
                        mVirtualDisplays = new Owner("displays"), mDisplayRecording = new Owner("recording"),
                        mDesktopDirectory = new Owner("directory"), mFileSystem = new Owner("fs"),
                        mTaskObserverManager = new Owner("observer");
                void stopInputRoutingForOwner(Object owner) { closed.add("input"); }
                record OwnedStreamSession(String name) {
                    void finish() { closed.add(name); if (name.equals("first")) throw new IllegalStateException(name); }
                }
                final Map<Integer, OwnedStreamSession> mStreams = new LinkedHashMap<>();
                public static void verify() {
                    var f = new Fixture();
                    f.mStreams.put(1, new OwnedStreamSession("first"));
                    f.mStreams.put(2, new OwnedStreamSession("second"));
                    try { f.destroy(); } catch (RuntimeException ignored) { }
                    check(closed.equals(List.of("gestures", "work", "ui", "input", "displays", "recording", "directory", "fs",
                            "observer", "first", "second")), "incomplete service shutdown: " + closed);
                    check(System.status != -1, "failed cleanup kept service alive");
                }
                """ + RuntimeSourceFixture.topLevelMethods("ShellCommandService", "destroy"), "ResourceCleanup");
    }
}
