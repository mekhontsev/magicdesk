package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class RuntimeLayerSdkTest {
    @Test public void independentToolStartupDoesNotRequestShellAccess() throws Exception {
        RuntimeSourceFixture.verify("""
                static final String ACTION_START_TOOLS = "tools";
                static class MagicDeskRuntimeService {}
                static class Intent {
                    String action;
                    Intent(Object context, Class<?> type) {}
                    Intent setAction(String value) { action = value; return this; }
                }
                static class Context {
                    int starts;
                    void startForegroundService(Intent intent) {
                        check("tools".equals(intent.action), "independent tool requested Desktop");
                        starts++;
                    }
                }
                static class ShellAccess { static int resumes; static void resume() { resumes++; } }
                """ + RuntimeSourceFixture.methods("MagicDeskRuntime", "startTools") + """
                public static void verify() {
                    Context context = new Context();
                    startTools(context, false);
                    check(context.starts == 1 && ShellAccess.resumes == 0,
                            "independent X11 requested shell access");
                    startTools(context);
                    check(context.starts == 2 && ShellAccess.resumes == 1,
                            "explicit shell tool lost access setup");
                }
                """);
    }

    @Test public void displayRemovalCompletionDoesNotRequireDesktop() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Session {
                    int refreshes, reconciles;
                    void refreshOwnership() { refreshes++; }
                    void reconcileHomeLease() { reconciles++; }
                }
                Session mDesktopSession;
                List<Runnable> posted = new ArrayList<>();
                int taskUpdates;
                void postIfAlive(Runnable action) { posted.add(action); }
                void updateDesktopTasks() { taskUpdates++; }
                void drain() { for (Runnable action : posted) action.run(); posted.clear(); }
                """ + RuntimeSourceFixture.methods("MagicDeskRuntimeService",
                        "desktopTransitionFinished", "refreshDesktopTasks") + """
                public static void verify() {
                    Fixture runtime = new Fixture();
                    runtime.desktopTransitionFinished();
                    runtime.refreshDesktopTasks();
                    runtime.drain();
                    check(runtime.mDesktopSession == null && runtime.taskUpdates == 0,
                            "independent display completion promoted Desktop");
                    Session session = new Session();
                    runtime.mDesktopSession = session;
                    runtime.desktopTransitionFinished();
                    runtime.refreshDesktopTasks();
                    runtime.drain();
                    check(session.refreshes == 2 && session.reconciles == 1 && runtime.taskUpdates == 2,
                            "active Desktop no longer reconciles transitions");
                    runtime.desktopTransitionFinished();
                    runtime.refreshDesktopTasks();
                    runtime.mDesktopSession = null;
                    runtime.drain();
                    check(runtime.taskUpdates == 2, "queued callback used a destroyed coordinator");
                }
                """);
    }

    @Test public void desktopRequestFailsBeforeStartingServiceOnUnsupportedSdk() throws Exception {
        RuntimeSourceFixture.verify(capabilities() + """
                static class Intent { Intent(Object context, Class<?> type) {} }
                static class MagicDeskRuntimeService {}
                static class Context { int starts; void startForegroundService(Intent intent) { starts++; } }
                """ + RuntimeSourceFixture.methods("MagicDeskRuntime", "start") + """
                public static void verify() {
                    Context context = new Context();
                    for (int sdk = 30; sdk < 35; sdk++) {
                        Build.VERSION.SDK_INT = sdk;
                        try { start(context); throw new AssertionError("unsupported Desktop accepted: " + sdk); }
                        catch (UnsupportedOperationException expected) {}
                    }
                    check(context.starts == 0, "started service before version rejection");
                    Build.VERSION.SDK_INT = 35;
                    RuntimeLimits.desktop = false;
                    try { start(context); throw new AssertionError("disabled Desktop accepted"); }
                    catch (IllegalStateException expected) {}
                    check(context.starts == 0, "disabled Desktop started a service");
                    RuntimeLimits.desktop = true;
                    start(context);
                    check(context.starts == 1, "Android 15 Desktop no longer starts");
                }
                """);
    }

    @Test public void directDesktopIntentCannotTakeDownIndependentServices() throws Exception {
        RuntimeSourceFixture.verify(capabilities() + """
                static final int NOTIFICATION_ID = 1, START_NOT_STICKY = 2;
                static class Intent { String action; Intent(String value) { action = value; } }
                static class MagicDeskRuntime {
                    record DesktopPreparation(int displayId, CompletableFuture<Void> ready){}
                    static long preparationId(Intent i) { return 0; }
                    static DesktopPreparation claimPreparation(long id) {return null;}
                    static boolean isToolsStart(Intent i) { return i != null && "tools".equals(i.action); }
                    static boolean isAutomationStart(Intent i) { return i != null && "automation".equals(i.action); }
                """ + RuntimeSourceFixture.topLevelMethods("MagicDeskRuntime", "hasAutomation")
                        .replace("Context context", "Fixture context") + """
                }
                static class ConsoleAutoReplies {
                    static boolean panes;
                    static boolean hasPanes(Fixture context) { return panes; }
                }
                static class MagicDeskMcpPreferences {
                    static boolean enabled = true;
                    static boolean isEnabled(Object context) { return enabled; }
                }
                static class ShellAccess { static boolean isReady() { return true; } }
                static class DesktopHomeRoleLease { static Object snapshot() { return null; } }
                static class Mcp { int reconciles; void reconcile() { reconciles++; } }
                static class Input { void reconcileRuntime() {} }
                static class DesktopRuntimeBridge {
                    static SessionSnapshot getSessionSnapshot(int displayId) { return new SessionSnapshot(); }
                }
                static class SessionSnapshot { int inputDisplayId() { return -1; } }
                static class Session { void schedulePhoneTaskRecovery() {} }
                Mcp mMcpRuntime = new Mcp();
                Set<MagicDeskRuntime.DesktopPreparation> mPreparing = new HashSet<>();
                static class Tasks { void prepare(int id) {} }
                Tasks mDesktopTaskRuntime = new Tasks();
                Input mDisplayInput;
                Session mDesktopSession;
                boolean mToolsRequested, mInitialized, stopped;
                void startForeground(int id, Object notification) {}
                Object buildNotification() { return new Object(); }
                void updateNotification() {}
                void stopSelf() { stopped = true; }
                void initialize() {
                    RuntimeCapabilities.requireDesktop();
                    mInitialized = true; mDisplayInput = new Input(); mDesktopSession = new Session();
                }
                int desktopDisplayId() { return -1; }
                void updateDesktopTasks() {}
                void reportDesktopPrepared() {}
                void reportDesktopStartFailure(RuntimeException failure){throw failure;}
                """ + RuntimeSourceFixture.methods("MagicDeskRuntimeService", "onStartCommand")
                        .replace("android.os.Build", "Build") + """
                static Fixture independentStartup(int sdk) {
                    Build.VERSION.SDK_INT = sdk;
                    MagicDeskMcpPreferences.enabled = true;
                    Fixture service = new Fixture();
                    service.onStartCommand(new Intent("desktop"), 0, 1);
                    check(!service.mInitialized && !service.stopped, "Desktop broke automation");
                    check(service.mMcpRuntime.reconciles == 1, "MCP not reconciled");
                    service.onStartCommand(new Intent("tools"), 0, 2);
                    check(service.mToolsRequested && !service.mInitialized, "tools promoted Desktop");
                    MagicDeskMcpPreferences.enabled = false;
                    service.onStartCommand(null, 0, 3);
                    check(!service.stopped, "independent tools stopped");
                    ConsoleAutoReplies.panes = true;
                    Fixture replies = new Fixture();
                    replies.onStartCommand(new Intent("desktop"), 0, 1);
                    check(!replies.stopped && !replies.mInitialized, "Desktop broke standalone auto-replies");
                    ConsoleAutoReplies.panes = false;
                    replies.onStartCommand(new Intent("automation"), 0, 2);
                    check(replies.stopped, "last pane closed but service stayed alive");
                    Fixture unused = new Fixture();
                    unused.onStartCommand(new Intent("desktop"), 0, 1);
                    check(unused.stopped, "unused service remained alive");
                    return service;
                }
                public static void verify() {
                    Fixture service = independentStartup(30);
                    for (int sdk = 31; sdk < 35; sdk++) independentStartup(sdk);
                    Build.VERSION.SDK_INT = 35;
                    MagicDeskMcpPreferences.enabled = true;
                    Fixture automation = new Fixture();
                    automation.onStartCommand(new Intent("automation"), 0, 1);
                    check(!automation.mInitialized && !automation.stopped, "automation promoted Desktop");
                    check(automation.mMcpRuntime.reconciles == 1, "automation not started");
                    MagicDeskMcpPreferences.enabled = false;
                    automation.onStartCommand(new Intent("automation"), 0, 2);
                    check(automation.stopped, "disabled automation stayed alive");
                    RuntimeLimits.desktop = false;
                    service.onStartCommand(new Intent("desktop"), 0, 4);
                    check(!service.mInitialized && !service.stopped, "disabled Desktop broke tools");
                    RuntimeLimits.desktop = true;
                    service.onStartCommand(new Intent("desktop"), 0, 4);
                    check(service.mInitialized, "supported Desktop did not initialize");
                    Input input = service.mDisplayInput;
                    Session session = service.mDesktopSession;
                    service.onStartCommand(new Intent("tools"), 0, 5);
                    check(service.mInitialized && service.mDisplayInput == input
                            && service.mDesktopSession == session,
                            "opening an independent tool replaced the active Desktop runtime");
                }
                """);
    }

    private static String capabilities() throws Exception {
        return """
                static class Build { static class VERSION { static int SDK_INT = 34; } }
                static class RuntimeLimits {
                    static boolean desktop = true;
                    static RuntimeLimits active() { return new RuntimeLimits(); }
                    boolean desktopAllowed() { return desktop; }
                }
                static class RuntimeCapabilities {
                    static final int DESKTOP_MIN_SDK = 35;
                """ + RuntimeSourceFixture.methods("RuntimeCapabilities", "supportsDesktop", "requireDesktop", "allowsDesktop")
                        .replace("android.os.Build", "Build") + "}\n";
    }
}
