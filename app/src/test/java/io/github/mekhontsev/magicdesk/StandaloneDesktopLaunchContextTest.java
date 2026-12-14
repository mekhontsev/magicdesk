package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class StandaloneDesktopLaunchContextTest {
    @Test public void phoneAndExternalEntriesUseTheSameOrdinaryPlacementAndDelivery() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class Intent {
                    static final int FLAG_ACTIVITY_NEW_TASK = 1;
                    void addFlags(int flags) { }
                }
                static class Context {
                    Object getPackageManager() { return null; }
                }
                enum Delivery { SHELL_INTENT, APP_PENDING_INTENT }
                static class AndroidLaunchSpec {
                    Delivery delivery;
                    Intent resolve(Object pm) { return new Intent(); }
                }
                static class InstancePolicy { Intent applyTo(Object pm, Intent intent) { return intent; } }
                static class Presentation { InstancePolicy instancePolicy = new InstancePolicy(); }
                static class DesktopLaunchRequest {
                    AndroidLaunchSpec androidLaunch;
                    AndroidShortcutSpec androidShortcut;
                    Presentation presentation = new Presentation();
                }
                static class AndroidShortcutSpec {
                    Object application; Publisher publisher; String shortcutId;
                }
                static class Publisher { String packageName; }
                static class AppProfile { static void requireCurrent(Context a, Object p) { } }
                static class AndroidIntegrationGateway { static void requireShortcutPresentation(Presentation p) { } }
                static class DesktopActivityLaunchResult {
                    interface Completion { void onComplete(Object result); }
                    static Object unmanagedAccepted(int displayId) { return displayId; }
                }
                static class TaskCommandQueue { static void execute(Runnable action) { action.run(); } }
                static class DesktopDisplayCatalog {
                    static void require(int id, String uniqueId) throws IOException {
                        if (!uniqueId.equals("display:" + id)) throw new IOException("stale display");
                    }
                }
                static class ShellAccess {
                    static Object getShortcutLaunchIntent(String p, String s) { return null; }
                }
                static class OrdinaryActivityLaunch {
                    static void requirePresentation(Presentation p) { }
                    static void send(Object token, int d, Presentation p) { throw new AssertionError("not a shortcut"); }
                }
                static class InteractiveActivityLaunch {
                    static int calls, display; static Delivery delivery;
                    static void requireDestination(Context a, int id, String unique) throws IOException {
                        DesktopDisplayCatalog.require(id, unique);
                    }
                    static void launch(Context a, Intent i, Delivery d, int id, Presentation p) {
                        calls++; display = id; delivery = d;
                    }
                }
                static class FixtureContext {
                    final Context mContext = new Context();
                    void onMain(Runnable action) { action.run(); }
                    ToolLaunchTarget mDestination; String mUniqueId;
                    boolean unavailable; int completions; Throwable failure;
                    boolean isUnavailable() { return unavailable; }
                    void failed(DesktopLaunchRequest r, Throwable e, DesktopActivityLaunchResult.Completion c) { failure = e; }
                """ + RuntimeSourceFixture.methods("StandaloneDesktopLaunchContext", "launchAndroid", "launched") + """
                }
                public static void verify() {
                    for (int display : new int[]{0, 3}) {
                        for (Delivery delivery : Delivery.values()) {
                            var context = new FixtureContext();
                            context.mDestination = ToolLaunchTarget.display(display); context.mUniqueId = "display:" + display;
                            var request = new DesktopLaunchRequest(); request.androidLaunch = new AndroidLaunchSpec();
                            request.androidLaunch.delivery = delivery;
                            int before = InteractiveActivityLaunch.calls;
                            check(context.launchAndroid(request, null, result -> context.completions++), "entry not accepted");
                            check(InteractiveActivityLaunch.calls == before + 1 && InteractiveActivityLaunch.display == display
                                    && InteractiveActivityLaunch.delivery == delivery && context.completions == 1
                                    && context.failure == null, "entry bypassed placement or lost caller identity");
                            context.mUniqueId = "stale";
                            context.launchAndroid(request, null, null);
                            check(InteractiveActivityLaunch.calls == before + 1 && context.failure != null,
                                    "stale destination dispatched an entry");
                            context.failure = null; context.unavailable = true; context.mUniqueId = "display:" + display;
                            context.launchAndroid(request, null, null);
                            check(InteractiveActivityLaunch.calls == before + 1 && context.failure != null,
                                    "queued launch disappeared when the host closed");
                            context.launched(() -> { throw new AssertionError("closed host got UI work"); },
                                    result -> context.completions++);
                            check(context.completions==2,"host closure dropped a dispatched launch receipt");
                        }
                    }
                }
                """, "ToolLaunchTarget");
    }
}
