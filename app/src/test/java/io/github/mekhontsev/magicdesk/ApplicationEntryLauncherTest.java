package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ApplicationEntryLauncherTest {
    @Test public void composedSessionKeepsDesktopPlacementWithoutSystemFreeform() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                final Fixture mActivity = this;
                int getCurrentDisplayId() { return 7; }
                Object composedWindows() { return this; }
                static class BuiltInWindowRegistry {
                    static Object composed(int id, String uniqueId) { return id == 7 ? new Object() : null; }
                    static List<Fixture> composedWorkspaces() { return List.of(new Fixture()); }
                }
                final Fixture output = this;
                final int id = 7;
                static class DesktopRuntimeBridge {
                    static boolean hasWorkspace(int id) { return false; }
                    static Set<Integer> workspaceDisplayIds() { return Set.of(); }
                }
                static class DesktopEngine {
                """ + RuntimeSourceFixture.methods("DesktopEngine", "has", "workspaceIds", "resolveToolTarget")
                + "}" + RuntimeSourceFixture.methods("DesktopSessionLaunchContext", "destination") + """
                public static void verify() {
                    var automatic = DesktopEngine.resolveToolTarget("auto", -1);
                    var session = new Fixture().destination();
                    check(automatic.desktop && automatic.displayId == 7, "automation did not find the desktop");
                    check(session.desktop && session.displayId == 7, "launch downgraded to ordinary activity");
                    check(!DesktopEngine.resolveToolTarget("display", 7).desktop, "independent launch captured");
                }
                """, "ToolLaunchTarget");
    }

    @Test public void independentCallerSurvivesUntilWindowHandoffAndReceivesAsyncFailure() throws Exception {
        RuntimeSourceFixture.verify("""
                interface BooleanSupplier extends java.util.function.BooleanSupplier { }
                interface Consumer<T> extends java.util.function.Consumer<T> { }
                static class Context { }
                static class CancellationSignal { }
                static class DesktopLaunchRequest { }
                static class ToolLaunchTarget {
                    int displayId = 7; boolean desktop;
                    void requireCurrent(java.util.function.IntPredicate active) { }
                }
                static class DesktopEngine { static boolean has(int id) { return false; } }
                static class DesktopRuntimeBridge {
                    static boolean hasWorkspace(int id) { return false; }
                    static DesktopActivityLaunchResult.Completion pending;
                    static void launchAutomationRequest(DesktopLaunchRequest r, int d, DesktopActivityLaunchResult.Completion done) {
                        pending = done;
                    }
                }
                static class InteractiveActivityLaunch {
                    static void requireDestination(Context c, int d, String u) throws IOException { }
                }
                static class Looper {
                    static Object main = new Object(), current = main;
                    static Object getMainLooper() { return main; }
                    static Object myLooper() { return current; }
                }
                static class Queue {
                    Runnable pending;
                    void post(Runnable r) { if (Looper.current == Looper.main) r.run(); else pending = r; }
                }
                static final Queue MAIN = new Queue();
                static class TaskCommandQueue { static void execute(Runnable r) { r.run(); } }
                static class StandaloneDesktopLaunchContext {
                    static CancellationSignal cancellation;
                    StandaloneDesktopLaunchContext(Context c, int d, String id, CancellationSignal signal) { cancellation = signal; }
                }
                static class DesktopActivityLaunchResult {
                    interface Completion { void onComplete(DesktopActivityLaunchResult result); }
                    String error;
                    DesktopActivityLaunchResult(String error) { this.error = error; }
                    boolean succeeded() { return error == null; }
                    IllegalStateException asException() { return new IllegalStateException(error); }
                }
                static class DesktopLaunchCoordinator {
                    static DesktopActivityLaunchResult.Completion completion;
                    DesktopLaunchCoordinator(StandaloneDesktopLaunchContext c) { }
                    boolean launch(DesktopLaunchRequest r, DesktopActivityLaunchResult.Completion done) {
                        completion = done; return true;
                    }
                }
                public static void verify() {
                    var events = new ArrayList<Throwable>();
                    boolean[] alive = {true};
                    launch(new Context(), new DesktopLaunchRequest(), new ToolLaunchTarget(), "display-7",
                            () -> alive[0], events::add);
                    check(events.isEmpty(), "acceptance closed the caller before asynchronous handoff");
                    DesktopLaunchCoordinator.completion.onComplete(new DesktopActivityLaunchResult(null));
                    check(events.size() == 1 && events.get(0) == null, "window completion lost");
                    events.clear();
                    launch(new Context(), new DesktopLaunchRequest(), new ToolLaunchTarget(), "display-7",
                            () -> alive[0], events::add);
                    DesktopLaunchCoordinator.completion.onComplete(new DesktopActivityLaunchResult("client exited"));
                    check(events.size() == 1 && events.get(0).getMessage().equals("client exited"), "failure lost");
                    events.clear();
                    launch(new Context(), new DesktopLaunchRequest(), new ToolLaunchTarget(), "display-7",
                            () -> alive[0], events::add);
                    alive[0] = false;
                    DesktopLaunchCoordinator.completion.onComplete(new DesktopActivityLaunchResult(null));
                    check(events.isEmpty(), "closed caller received a late completion");
                    alive[0] = true;
                    var cancellation = new CancellationSignal();
                    launch(new Context(), new DesktopLaunchRequest(), new ToolLaunchTarget(), "display-7",
                            cancellation, () -> alive[0], events::add);
                    check(StandaloneDesktopLaunchContext.cancellation == cancellation, "launch cancellation lost at host boundary");
                    var desktop = new ToolLaunchTarget(); desktop.desktop = true;
                    launch(new Context(), new DesktopLaunchRequest(), desktop, "display-7", () -> true, events::add);
                    check(events.isEmpty(), "managed launch reported success before its result");
                    DesktopRuntimeBridge.pending.onComplete(new DesktopActivityLaunchResult("host refused"));
                    check(events.size() == 1 && events.get(0).getMessage().equals("host refused"), "managed refusal lost");
                    DesktopRuntimeBridge.pending.onComplete(new DesktopActivityLaunchResult(null));
                    check(events.size() == 1, "duplicate result delivered");
                    events.clear();
                    launch(new Context(), new DesktopLaunchRequest(), desktop, "display-7", () -> alive[0], events::add);
                    Looper.current = null;
                    DesktopRuntimeBridge.pending.onComplete(new DesktopActivityLaunchResult(null));
                    check(events.isEmpty() && MAIN.pending != null, "worker delivered result to UI caller");
                    alive[0] = false;
                    Looper.current = Looper.main;
                    MAIN.pending.run();
                    check(events.isEmpty(), "result delivered to caller closed before UI delivery");
                }
                """ + RuntimeSourceFixture.methods("ApplicationEntryLauncher", "launch", "finishOnMain")
                        .replace("android.os.CancellationSignal", "CancellationSignal"));
    }
}
