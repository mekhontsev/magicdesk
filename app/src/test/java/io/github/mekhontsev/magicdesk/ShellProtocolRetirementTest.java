package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ShellProtocolRetirementTest {
    @Test public void x11WindowFailureDoesNotStrandBinding() throws Exception { verify("X11ShellBinding", false); }
    @Test public void waylandWindowFailureDoesNotStrandBinding() throws Exception { verify("WaylandShellBinding", true); }

    private static void verify(String binding, boolean tasks) throws Exception {
        String method = RuntimeSourceFixture.topLevelMethods(binding, "closed");
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", method + """
            static void checkThread() {}
            boolean mClosed;
            List<String> log = new ArrayList<>();
            RuntimeException first = new IllegalStateException("window"), second = new IllegalStateException("protocol");
            class Owner {
                final String name;
                Owner(String name) { this.name = name; }
                void close() {
                    log.add(name);
                    if (name.equals("window")) throw first;
                    if (name.equals("protocol")) throw second;
                }
                void unlisten(Runnable what) { log.add(name); }
                void closed(String reason) { log.add("end:" + reason); }
            }
            Owner mScope = new Owner("scope"), mTasks = new Owner("tasks"), mNative = new Owner("protocol"),
                    mWindows = new Owner("window"), mLayout = new Owner("layout"), mListener = new Owner("listener");
            java.util.Map<?,?> mConfigured = java.util.Map.of(), mPublishedTasks = java.util.Map.of();
            Runnable mScopeChanged, mTasksChanged;
            java.util.function.Consumer<String> mEnded = mListener::closed;
            public static void verify() {
                var host = new Fixture();
                try { host.closed("lost"); throw new AssertionError("lost first failure"); }
                catch (RuntimeException failure) {
                    check(failure == host.first, "replaced primary error");
                    check(java.util.Arrays.equals(failure.getSuppressed(), new Throwable[]{host.second}),
                            "native binding close was skipped or its failure lost");
                }
                host.closed("again");
                check(host.log.equals(EXPECTED), "incomplete or repeated retirement: " + host.log);
            }
            """.replace("EXPECTED", tasks
                        ? "List.of(\"tasks\",\"scope\",\"window\",\"protocol\",\"layout\",\"end:lost\")"
                        : "List.of(\"scope\",\"window\",\"protocol\",\"layout\",\"end:lost\")"), "ResourceCleanup");
    }
}
