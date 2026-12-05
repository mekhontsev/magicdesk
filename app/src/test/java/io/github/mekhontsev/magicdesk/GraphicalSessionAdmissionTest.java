package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class GraphicalSessionAdmissionTest {
    @Test public void waylandValidatesWorkingDirectoryBeforePublishingOrSchedulingStartup() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class Context { Context getApplicationContext() { return this; } }
                static class DesktopExecBackend { }
                static class RecentApplicationStore { static class Entry { } }
                static class GraphicalLaunchOptions {
                    String keyboardDirectory() { return ""; } String fileEnvironment() { return ""; }
                    boolean desktop() { return false; } int connectionMode() { return 0; }
                }
                static class WaylandExecution { WaylandExecution(Object... args) { } }
                static class Session {
                    static int created; String directory;
                    Session(Object... args) { ++created; }
                    String id() { return "s"; }
                    void start(String cmd, String cwd) { directory = cwd; }
                }
                static final Map<String, Session> SESSIONS = new HashMap<>();
                static class MAIN {
                    static Runnable queued; static boolean accept;
                    static boolean post(Runnable r) { if (accept) queued=r; return accept; }
                }
                public static void verify() {
                    var context = new Context(); var options = new GraphicalLaunchOptions();
                    MAIN.accept = true;
                    for (boolean app : List.of(false, true)) {
                        try {
                            if (app) startApplication(context, "test", "cmd", "relative", null, options, null);
                            else start(context, "test", "cmd", "relative", null, options, null);
                            throw new AssertionError("invalid directory accepted");
                        } catch (IllegalArgumentException expected) { }
                    }
                    check(MAIN.queued == null && SESSIONS.isEmpty() && Session.created == 0, "unowned startup");
                    MAIN.accept = false;
                    try { start(context, "test", "cmd", "/ok", null, options, null);
                        throw new AssertionError("refused queue accepted"); }
                    catch (IllegalStateException expected) { }
                    check(SESSIONS.isEmpty(), "unstartable session remained in catalog");
                    MAIN.accept = true;
                    var active = start(context, "test", "cmd", "/ok", null, options, null);
                    check(SESSIONS.get("s") == active && active.directory == null, "admission not published");
                    MAIN.queued.run();
                    check("/ok".equals(active.directory), "working directory lost");
                }
                """ + RuntimeSourceFixture.topLevelMethods("WaylandSessions", "start", "startApplication"),
                "DesktopExecWorkingDirectory", "ShellCommandLine");
    }
}
