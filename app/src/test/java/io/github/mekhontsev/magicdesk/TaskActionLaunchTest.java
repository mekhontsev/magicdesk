package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class TaskActionLaunchTest {
    @Test public void explicitAndOrdinaryLaunchesPreserveCallerExtras() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Intent {
                    static final int URI_INTENT_SCHEME = 1, FLAG_ACTIVITY_NEW_TASK = 1,
                            FLAG_ACTIVITY_NEW_DOCUMENT = 2, FLAG_ACTIVITY_MULTIPLE_TASK = 4,
                            FLAG_ACTIVITY_RESET_TASK_IF_NEEDED = 8, FLAG_ACTIVITY_CLEAR_TOP = 16,
                            FLAG_ACTIVITY_SINGLE_TOP = 32, FLAG_ACTIVITY_REORDER_TO_FRONT = 64;
                    final Map<String, Boolean> extras = new HashMap<>();
                    int flags;
                    Intent() { }
                    Intent(Intent other) { extras.putAll(other.extras); flags = other.flags; }
                    static Intent parseUri(String uri, int scheme) throws java.net.URISyntaxException {
                        return new Intent();
                    }
                    ComponentName getComponent() { return new ComponentName(); }
                    int getFlags() { return flags; }
                    Intent addFlags(int more) { flags |= more; return this; }
                    Intent putExtra(String name, boolean value) { extras.put(name, value); return this; }
                }
                static class ComponentName {
                    String getPackageName() { return "example.app"; } String getClassName() { return "example.app.Main"; }
                }
                static class PackageNameValidator { static boolean isSafe(String p) { return true; } }
                static class AppLaunchTarget { static boolean isSafeClassName(String c) { return true; } }
                public static void verify() {
                    check(createAppIntent("intent:fixture").extras.isEmpty(), "URI launch manufactured extras");
                    Intent source = new Intent().putExtra("caller", true).putExtra("start_from_heartservice_app_lock", false);
                    Intent exact = createExactAppIntent(source), ordinary = createAppIntent(source);
                    check(source != exact && source != ordinary && source.flags == 0, "modified source");
                    check(exact.flags == 0 && ordinary.flags != 0, "wrong launch flags");
                    check(source.extras.equals(exact.extras) && source.extras.equals(ordinary.extras), "overwrote caller extras");
                }
                """ + RuntimeSourceFixture.topLevelMethods("TaskDisplayAreaLaunchCommand", "createAppIntent",
                        "createExactAppIntent", "additionalLaunchFlags"));
    }

    @Test public void intentAndPendingActionsPreservePreparedPresentation() throws Exception {
        verify("""
                for (int display : new int[] {0, 104}) {
                    expectedDisplay = display;
                    for (int mode : new int[] {1, 5}) {
                        current.mode = mode;
                        current.bounds = mode == 5 ? new Rect(491, 191, 1620, 889)
                                : new Rect(0, 0, 1920, 1080);
                        for (int route = 0; route < 3; route++) {
                            dispatch(route);
                            check(submitted.display == display && submitted.task == 42,
                                    "action lost its exact destination");
                            check(submitted.mode == mode, "action inherited display windowing mode");
                            check(submitted.bounds != current.bounds
                                            && submitted.bounds.equals(current.bounds),
                                    "action replaced or borrowed mutable task geometry");
                            check(submitted.area == null, "action tried to change task-area ownership");
                            check(delivery == route, "action changed authorization transport");
                        }
                    }
                }
                check(calls == 12, "actions were retried or omitted");
                """);
    }

    @Test public void unavailablePresentationDoesNotDispatchAnAction() throws Exception {
        verify("""
                failRead = true;
                for (int route = 0; route < 3; route++) {
                    try { dispatch(route); throw new AssertionError("missing geometry accepted"); }
                    catch (ReflectiveOperationException expected) { }
                }
                check(calls == 0, "unknown presentation fell back to display defaults");
                """);
    }

    @Test public void allTransportsRequireAnObservedTaskOfTheRequestedProfileAndPackage() throws Exception {
        verify("""
                for (int route = 0; route < 3; route++) {
                    current = null;
                    reject(route);
                    current = new Task();
                    current.packageName = "other.application";
                    reject(route);
                    current = new Task();
                    for (int user : new int[]{0, -1}) { current.user = user; reject(route); }
                }
                check(calls == 0, "invalid target received an action");
                check(geometryReads == 0, "read geometry for an unrelated task");
                """);
    }

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("""
                static final Object service = new Object();
                static final Intent intent = new Intent();
                static final LaunchActivityIdentity identity = new LaunchActivityIdentity();
                static final PendingIntent pending = new PendingIntent();
                static final IActivityLaunchCallback callback = new IActivityLaunchCallback();
                static Task current = new Task();
                static ActivityOptions submitted;
                static int expectedDisplay = 104, calls, delivery, geometryReads;
                static boolean failRead;
                record Rect(int left, int top, int right, int bottom) {
                    Rect(Rect value) { this(value.left, value.top, value.right, value.bottom); }
                }
                static class Task {
                    int mode = 5, user = 10;
                    Rect bounds = new Rect(491, 191, 1620, 889);
                    String packageName = "fixture.application";
                }
                static class ComponentName { String getPackageName() { return "fixture.application"; } }
                static class LaunchActivityIdentity {
                    int mUserId = 10;
                    boolean matchesPackage(String p) { return "fixture.application".equals(p); }
                """ + RuntimeSourceFixture.methods("LaunchActivityIdentity", "ownsTask") + """
                }
                static class Intent { ComponentName getComponent() { return new ComponentName(); } }
                static class PendingIntent { }
                static class IActivityLaunchCallback { }
                static class ActivityOptions {
                    int display = -1, task = -1, mode;
                    Rect bounds;
                    Object area;
                    static ActivityOptions makeBasic() { return new ActivityOptions(); }
                    void setLaunchDisplayId(int value) { display = value; }
                    void setLaunchBounds(Rect value) { bounds = value; }
                }
                static class HiddenTaskApi {
                    static Object findTask(Object value, int display, int id) {
                        check(value == service && display == expectedDisplay && id == 42, "task query scope");
                        return current;
                    }
                    static String getTaskPackage(Object task) { return ((Task) task).packageName; }
                    static int getTaskUserId(Object task) { return ((Task) task).user; }
                    static int getTaskWindowingMode(Object task) { return ((Task) task).mode; }
                    static Rect readBounds(Object task) throws ReflectiveOperationException {
                        geometryReads++;
                        if (failRead) throw new ReflectiveOperationException("task configuration unavailable");
                        return ((Task) task).bounds;
                    }
                }
                static class FrameworkActivityLaunchApi {
                    static void setTask(ActivityOptions options, int id) { options.task = id; }
                    static void setWindowingMode(ActivityOptions options, int mode) { options.mode = mode; }
                    static void setTaskDisplayArea(ActivityOptions options, Object area) { options.area = area; }
                }
                static class FrameworkWindowingCompat {
                    static FrameworkWindowingCompat current() { return new FrameworkWindowingCompat(); }
                    void allowFlexibleLaunchSize(ActivityOptions options) { }
                }
                static void launchActivity(Object target, Intent value, ActivityOptions options) {
                    check(target == service && value == intent, "intent payload changed");
                    submitted = options; delivery = 0; calls++;
                }
                static void sendPendingIntent(IActivityLaunchCallback target, PendingIntent value,
                        ActivityOptions options) {
                    check(target == callback && value == pending, "pending callback changed");
                    submitted = options; delivery = 1; calls++;
                }
                static void sendCreatorAuthorizedPendingIntent(PendingIntent value, ActivityOptions options) {
                    check(value == pending, "creator-authorized payload changed");
                    submitted = options; delivery = 2; calls++;
                }
                static void dispatch(int route) throws ReflectiveOperationException {
                    if (route == 0) launchTaskAction(service, expectedDisplay, 42, identity, intent);
                    else if (route == 1)
                        launchPendingIntentTaskAction(service, expectedDisplay, 42, identity, pending, callback);
                    else launchCreatorAuthorizedPendingIntentTaskAction(service, expectedDisplay, 42, identity, pending);
                }
                static void reject(int route) throws ReflectiveOperationException {
                    try { dispatch(route); throw new AssertionError("invalid target accepted for route " + route); }
                    catch (IllegalArgumentException expected) { }
                }
                public static void verify() throws Exception {
                """ + scenario + "}\n" + RuntimeSourceFixture.methods("TaskDisplayAreaLaunchCommand",
                "launchTaskAction", "launchPendingIntentTaskAction", "launchCreatorAuthorizedPendingIntentTaskAction",
                "taskActionOptions", "existingTaskOptions"));
    }
}
