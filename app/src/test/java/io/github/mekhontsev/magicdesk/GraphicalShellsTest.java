package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class GraphicalShellsTest {
    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", "static "
                + RuntimeSourceFixture.nestedClass("GraphicalShells", "GraphicalShells") + """
                static class Looper { static Object myLooper() { return null; } static Object getMainLooper() { return null; } }
                static class ShellAccess { static String usefulMessage(Throwable t) { return t.getMessage(); } }
                static class DesktopShellActivity { }
                static class DesktopWorkspaceRuntime {
                    final String id; final int displayId;
                    DesktopShellActivity host = new DesktopShellActivity();
                    DesktopWorkspaceRuntime(int d) { this(d, "w"+d); }
                    DesktopWorkspaceRuntime(int d, String id) { displayId=d; this.id=id; }
                    boolean closed;
                    boolean isClosed() { return closed; }
                    DesktopShellActivity host() { return host; }
                }
                record Item(DesktopWorkspaceRuntime workspace, int activeWorkspaceDisplayId) { }
                static class DesktopRuntimeBridge {
                    static List<Item> items = java.util.stream.IntStream.range(1,4)
                            .mapToObj(i -> new Item(new DesktopWorkspaceRuntime(i), i)).toList();
                    static List<Item> getWorkspaces() { return items; }
                    static DesktopWorkspaceRuntime getWorkspaceRuntime(int i) { return items.get(i-1).workspace(); }
                }
                static class GraphicalSessions {
                    static class Session {
                        Runnable listener, closing = () -> {}; boolean stopped; int opens, closes;
                        java.util.function.Consumer<String> ended;
                        void listen(Runnable r) { listener = r; }
                        void unlisten(Runnable r) { if (r == listener) listener = null; }
                        String id() { return "s"; }
                        Session offscreen() { return this; } boolean enabled() { return false; }
                        boolean ready() { return !stopped; } boolean stopped() { return stopped; }
                        boolean canIntegrateShell() { return true; }
                        AutoCloseable bindShell(DesktopShellActivity host, java.util.function.Consumer<String> end) {
                            opens++; ended=end; return () -> { closes++; closing.run(); };
                        }
                    }
                }
                public static void verify() {
                """ + scenario + "}\n", "ShellChangeListeners", "ResourceCleanup");
    }

    @Test public void obsoleteCallbacksAndReentrantCloseCannotReleaseANewBinding() throws Exception {
        verify("""
                    var a = new GraphicalSessions.Session(); var b = new GraphicalSessions.Session();
                    var c = new GraphicalSessions.Session();
                    GraphicalShells.select(a, "w1");
                    var stale = a.listener; var ended = a.ended;
                    GraphicalShells.select(b, "w2");
                    a.stopped = true; stale.run(); ended.accept("old");
                    check(GraphicalShells.state("s").displayId() == 2 && b.closes == 0 && a.closes == 1,
                            "obsolete session notification released its replacement");
                    b.closing = () -> GraphicalShells.select(c, "w3");
                    GraphicalShells.select(a = new GraphicalSessions.Session(), "w1");
                    check(GraphicalShells.state("s").displayId() == 3 && c.opens == 1
                            && b.closes == 1 && a.opens == 0, "outer select overwrote reentrant binding");
                    var one = new int[1];
                    Runnable bad = () -> { throw new IllegalStateException("listener"); };
                    GraphicalShells.listen(bad); GraphicalShells.listen(() -> one[0]++);
                    try { GraphicalShells.release("s"); } catch (IllegalStateException expected) { }
                    check(one[0] == 1 && c.closes == 1 && c.listener == null
                            && GraphicalShells.state("s").displayId() == -1, "failed observer stranded cleanup");
                    GraphicalShells.unlisten(bad);
                    GraphicalShells.release("s");
                    check(one[0] == 1, "unchanged release notified observers");
                """);
    }

    @Test public void retiredWorkspaceCannotPublishAHostFailureOrRetainAListener() throws Exception {
        verify("""
            var session = new GraphicalSessions.Session();
            var workspace = DesktopRuntimeBridge.getWorkspaceRuntime(1);
            GraphicalShells.select(session, workspace.id);
            session.ended.accept("host lost");
            check(GraphicalShells.state("s").error().equals("host lost"), "live host failure hidden");
            GraphicalShells.select(session, workspace.id);
            workspace.closed = true;
            var oldEnd = session.ended;
            oldEnd.accept("host lost");
            check(GraphicalShells.state("s").error().isEmpty() && session.listener == null,
                    "revoked workspace published a false host failure or retained its listener");
            check(session.closes == 2, "wrong number of releases");
            var replacement = new DesktopWorkspaceRuntime(workspace.displayId, "new-residency");
            DesktopRuntimeBridge.items = List.of(new Item(replacement, replacement.displayId));
            GraphicalShells.select(session, replacement.id);
            oldEnd.accept("late host loss");
            check(GraphicalShells.state("s").workspaceId().equals(replacement.id) && session.closes == 2,
                    "stale callback unbound the replacement on the same display");
            GraphicalShells.release("s");
            """);
    }
}
