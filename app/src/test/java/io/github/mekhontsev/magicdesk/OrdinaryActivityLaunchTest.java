package io.github.mekhontsev.magicdesk;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public final class OrdinaryActivityLaunchTest {
    @Test public void interactiveDisplayLaunchAndOwnTaskReuseNeedNoPrivilegedService() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Intent {
                    static final int FLAG_ACTIVITY_NEW_TASK = 1, FLAG_ACTIVITY_MULTIPLE_TASK = 2;
                    int flags; Component component;
                    int getFlags() { return flags; } Component getComponent() { return component; }
                }
                record Component(String pkg, String name) {
                    String getPackageName() { return pkg; } String getClassName() { return name; }
                }
                static class BuiltInDesktopAppCatalog {
                    static Object findComponent(String name) { return name.equals("settings") ? name : null; }
                }
                static class Context {
                    String getPackageName() { return "magicdesk"; }
                    ActivityManager manager = new ActivityManager();
                    <T> T getSystemService(Class<T> type) { return type.cast(manager); }
                    int starts, notedAtStart;
                    int destination; boolean denied;
                    PackageManager packages = new PackageManager();
                    PackageManager getPackageManager() { return packages; }
                    void startActivity(Intent intent, Object options) {
                        if (denied) throw new SecurityException("launch denied");
                        notedAtStart = IndependentActivityLaunches.notes.size();
                        starts++; destination = ((ActivityOptions) options).display;
                    }
                }
                static class PackageManager {
                    static final String FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS = "secondary";
                    boolean secondary = true;
                    boolean hasSystemFeature(String feature) { return secondary; }
                }
                static class Activity extends Context {
                    boolean finishing, destroyed; Display display = new Display();
                    boolean isFinishing() { return finishing; }
                    boolean isDestroyed() { return destroyed; }
                    Display getDisplay() { return display; }
                }
                static class Display { int id; int getDisplayId() { return id; } }
                static class ActivityOptions {
                    int display;
                    static ActivityOptions makeBasic() { return new ActivityOptions(); }
                    void setLaunchDisplayId(int display) { this.display = display; }
                    Object toBundle() { return this; }
                }
                static class ActivityManager {
                    static boolean allowed = true;
                    boolean isActivityStartAllowedOnDisplay(Context c, int d, Intent i) { return allowed; }
                    List<AppTask> tasks = new ArrayList<>();
                    List<AppTask> getAppTasks() { return tasks; }
                    static class RecentTaskInfo { int taskId = 42, displayId; }
                    static class AppTask {
                        RecentTaskInfo info = new RecentTaskInfo(); int moves;
                        RecentTaskInfo getTaskInfo() { return info; }
                        void moveToFront() { moves++; }
                    }
                }
                static class BuiltInWindowRegistry {
                    static int display;
                    static boolean isTaskOnDisplay(int task, int target) { return display == target; }
                }
                static class DesktopRuntimeBridge {
                    static boolean active; static boolean hasWorkspaces() { return active; }
                }
                static class DesktopDisplayCatalog {
                    static int queries;
                    static void require(int display, String unique) throws IOException {
                        queries++;
                        if (display != 0 && display != 3 || unique != null && !unique.equals("display:" + display))
                            throw new IOException("stale display");
                    }
                }
                static class ShellAccess { static boolean ready; static boolean isReady() { return ready; } }
                static class AndroidLaunchSpec { enum Delivery { SHELL_INTENT, APP_PENDING_INTENT } }
                enum DesktopLaunchMode { AUTO, WINDOWED, FULLSCREEN }
                static class DesktopLaunchPresentation {
                    DesktopLaunchMode mode = DesktopLaunchMode.AUTO;
                    int preferredTaskId = -1;
                    static DesktopLaunchPresentation automatic() { return new DesktopLaunchPresentation(); }
                }
                static int privilegedLaunches;
                static class IndependentActivityLaunches {
                    static List<String> notes = new ArrayList<>();
                    static void note(int display, String pkg) { notes.add(display + ":" + pkg); }
                }
                static class OrdinaryActivityLaunch {
                    static String targetPackage(Intent i) { return i.component == null ? null : i.component.pkg(); }
                    static void requirePresentation(DesktopLaunchPresentation p) {
                        if (p.mode == DesktopLaunchMode.WINDOWED && !ShellAccess.ready)
                            throw new IllegalStateException("Shell required");
                    }
                    static void launch(Context c, Intent i, AndroidLaunchSpec.Delivery d, int display,
                            DesktopLaunchPresentation p) {
                        privilegedLaunches++;
                    }
                }
                """ + "static " + RuntimeSourceFixture.nestedClass("DisplayActivityDeniedException", "DisplayActivityDeniedException")
                + "static class AndroidAppTasks {" + RuntimeSourceFixture.methods("AndroidAppTasks", "info", "find", "raise") + "}"
                + RuntimeSourceFixture.nestedClass("InteractiveActivityLaunch", "OwnTaskResult")
                + RuntimeSourceFixture.methods("InteractiveActivityLaunch", "canLaunchLocally",
                        "isPhoneActivity", "requireDestination", "requirePublicLaunch", "launch", "launchLocally", "showOwnTask")
                        .replace("android.content.pm.PackageManager", "PackageManager") + """
                public static void verify() throws Exception {
                    Activity activity = new Activity(); Intent intent = new Intent();
                    requireDestination(activity, 0, null);
                    for (var delivery : AndroidLaunchSpec.Delivery.values()) launch(activity, intent, delivery, 0);
                    check(activity.starts == 2 && privilegedLaunches == 0 && DesktopDisplayCatalog.queries == 0,
                            "phone tools touched privileged service");
                    check(IndependentActivityLaunches.notes.equals(List.of("0:null", "0:null"))
                            && activity.notedAtStart == 2, "local launch was not recorded before it started");
                    var automatic = DesktopLaunchPresentation.automatic();
                    check(showOwnTask(activity, 42, 0, automatic) == OwnTaskResult.MISSING, "missing window not distinguished");
                    var task = new ActivityManager.AppTask(); activity.manager.tasks.add(task);
                    check(showOwnTask(activity, 42, 0, automatic) == OwnTaskResult.SHOWN && task.moves == 1, "own task not reused");
                    for (int display : new int[] {-1, 3}) {
                        BuiltInWindowRegistry.display = display;
                        check(showOwnTask(activity, 42, 0, automatic) == OwnTaskResult.NEEDS_PLACEMENT && task.moves == 1,
                                "unknown or external task raised on wrong display");
                    }
                    requireDestination(activity, 0, "display:0");
                    requireDestination(activity, 3, "display:3");
                    for (String unique : new String[] {"phone", "stale"}) {
                        try { requireDestination(activity, 0, unique); throw new AssertionError("pin ignored"); }
                        catch (IOException expected) { }
                    }
                    check(!canLaunchLocally(new Context(), 0), "background got foreground privilege");
                    activity.finishing = true; check(!canLaunchLocally(activity, 0), "dead host allowed");
                    activity.finishing = false; activity.display.id = 3;
                    check(canLaunchLocally(activity, 0) && canLaunchLocally(activity, 3), "external host blocked");
                    BuiltInWindowRegistry.display = 3;
                    check(showOwnTask(activity, 42, 3, automatic) == OwnTaskResult.SHOWN && task.moves == 2,
                            "own external window required global task access");
                    launch(activity, intent, AndroidLaunchSpec.Delivery.SHELL_INTENT, 3);
                    check(activity.destination == 3 && activity.starts == 3 && privilegedLaunches == 0,
                            "external launch lost target or escalated");
                    check(IndependentActivityLaunches.notes.get(2).equals("3:null"),
                            "external launch recorded another display");
                    activity.packages.secondary = false;
                    try { launch(activity, intent, AndroidLaunchSpec.Delivery.SHELL_INTENT, 3);
                        throw new AssertionError("unsupported display launch ignored"); } catch (IOException expected) { }
                    activity.packages.secondary = true; ActivityManager.allowed = false;
                    try { launch(activity, intent, AndroidLaunchSpec.Delivery.SHELL_INTENT, 3);
                        throw new AssertionError("Android denial ignored"); } catch (IOException expected) { }
                    ActivityManager.allowed = true; activity.denied = true;
                    try { launch(activity, intent, AndroidLaunchSpec.Delivery.SHELL_INTENT, 3);
                        throw new AssertionError("late denial ignored"); } catch (DisplayActivityDeniedException expected) { }
                    check(privilegedLaunches == 0 && activity.starts == 3, "denied launch retried");
                    activity.denied = false; ShellAccess.ready = true;
                    check(!canLaunchLocally(activity, 3), "privileged external placement changed");
                    activity.display.id = 0; DesktopRuntimeBridge.active = true;
                    check(!canLaunchLocally(activity, 0), "desktop topology bypass");
                    launch(activity, intent, AndroidLaunchSpec.Delivery.SHELL_INTENT, 0);
                    check(privilegedLaunches == 1, "desktop boundary bypass");
                    int queries = DesktopDisplayCatalog.queries;
                    requireDestination(activity, 0, null);
                    check(DesktopDisplayCatalog.queries == queries, "known phone depends on Desktop catalog");
                    intent.flags = 3; intent.component = new Component("magicdesk", "settings");
                    launchLocally(activity, intent, 0, automatic);
                    check(activity.starts == 4 && privilegedLaunches == 1,
                            "fresh own phone window blocked by an unrelated Desktop");
                    check(IndependentActivityLaunches.notes.get(IndependentActivityLaunches.notes.size() - 1)
                            .equals("0:magicdesk"), "local launch did not name its application");
                    intent.flags = 1;
                    check(!canLaunchLocally(activity, intent, 0, automatic), "reusable task bypassed ownership");
                    intent.flags = 3; intent.component = new Component("other", "settings");
                    check(!canLaunchLocally(activity, intent, 0, automatic), "foreign app bypassed ownership");
                    intent.component = new Component("magicdesk", "other");
                    check(!canLaunchLocally(activity, intent, 0, automatic), "non-tool component admitted");
                    intent.component = new Component("magicdesk", "settings");
                    check(!canLaunchLocally(activity, intent, 3, automatic), "external task bypassed ownership");
                    automatic.preferredTaskId = 42;
                    check(!canLaunchLocally(activity, intent, 0, automatic), "explicit task identity ignored");
                    automatic.preferredTaskId = -1;
                    activity.destroyed = true;
                    try { launchLocally(activity, intent, 0, automatic); throw new AssertionError("closed caller launched"); }
                    catch (IOException expected) { }
                    check(privilegedLaunches == 1, "late local failure escalated to shell");
                    activity.destroyed = false; intent.flags = 0; intent.component = null;
                    DesktopRuntimeBridge.active = false;
                    for (var mode : new DesktopLaunchMode[] {DesktopLaunchMode.WINDOWED, DesktopLaunchMode.FULLSCREEN}) {
                        var explicit = new DesktopLaunchPresentation(); explicit.mode = mode;
                        check(!canLaunchLocally(activity, 0, explicit), "explicit mode lost in local launch");
                        check(showOwnTask(activity, 42, 0, explicit) == OwnTaskResult.NEEDS_PLACEMENT,
                                "retained terminal/graphics ignored requested mode");
                        launch(activity, intent, AndroidLaunchSpec.Delivery.SHELL_INTENT, 0, explicit);
                    }
                    check(privilegedLaunches == 3, "explicit ordinary placement was not dispatched");
                }
                """);
    }

    @Test public void ordinaryPresentationDoesNotRequireDesktop() {
        for (final var mode : new DesktopLaunchMode[] {DesktopLaunchMode.AUTO, DesktopLaunchMode.FULLSCREEN}) {
            for (final var instance : DesktopTaskInstancePolicy.values()) {
                OrdinaryActivityLaunch.requirePresentation(
                        DesktopLaunchPresentation.forMode(mode).withInstancePolicy(instance));
            }
        }
    }

    @Test public void desktopOnlyParametersAreNotSilentlyIgnored() {
        assertThrows(IllegalArgumentException.class, () -> OrdinaryActivityLaunch.requirePresentation(
                DesktopLaunchPresentation.forMode(DesktopLaunchMode.FULLSCREEN).withPreferredTask(12)));
    }

    @Test public void acceptanceDoesNotInventAnObservedTask() throws Exception {
        final var result = OrdinaryActivityLaunch.accepted(0, DesktopLaunchPresentation.automatic(),
                new JSONObject().put("requestId", "result-request").put("delivery", "pending-intent"));
        assertTrue(result.success);
        assertTrue(result.data.getBoolean("accepted"));
        assertFalse(result.data.getBoolean("taskObserved"));
        assertFalse(result.data.has("taskId"));
        assertFalse(result.data.has("reused"));
        assertEquals(0, result.data.getInt("displayId"));
        assertEquals("result-request", result.data.getString("requestId"));
        assertEquals("pending-intent", result.data.getString("delivery"));
        assertTrue(result.data.getString("nextAction").contains("ui.wait"));
        assertEquals("windowed", OrdinaryActivityLaunch.accepted(7,
                DesktopLaunchPresentation.forMode(DesktopLaunchMode.WINDOWED), new JSONObject()).data.getString("mode"));
    }

    @Test public void dispatchPreservesIdentityAndRevokesOnlyItsOwnToken() throws Exception {
        RuntimeSourceFixture.verify("""
                    static class ApplicationTaskPlacement {
                        static int preparations;
                        static void prepareIndependentLaunch(Context c, Intent i, int d,
                                DesktopLaunchPresentation p) { preparations++; }
                    }
                    static class Context {}
                    record Component(String pkg) { String getPackageName() { return pkg; } }
                    static class Intent {
                        Component component; String pkg = "example.app";
                        Component getComponent() { return component; } String getPackage() { return pkg; }
                    }
                    static class IndependentActivityLaunches {
                        static List<String> notes = new ArrayList<>();
                        static void note(int display, String pkg) { notes.add(display + ":" + pkg); }
                        static String last() { return notes.isEmpty() ? "" : notes.get(notes.size() - 1); }
                    }
                    static class PendingIntent { int cancellations; void cancel() { cancellations++; } }
                    static class Rect { }
                    enum DesktopLaunchMode { AUTO, WINDOWED, FULLSCREEN }
                    static class DesktopLaunchPresentation {
                        DesktopLaunchMode mode = DesktopLaunchMode.AUTO;
                        static DesktopLaunchPresentation automatic() { return new DesktopLaunchPresentation(); }
                    }
                    static final Rect requestedBounds = new Rect();
                    static Rect windowBounds(int display, DesktopLaunchPresentation p) {
                        return p.mode == DesktopLaunchMode.WINDOWED ? requestedBounds : null;
                    }
                    static class AndroidLaunchSpec { enum Delivery { SHELL_INTENT, APP_PENDING_INTENT } }
                    static class AndroidPendingActivityLaunch {
                        static PendingIntent token; static Intent source;
                        static PendingIntent create(Context c, Intent intent) {
                            source=intent; return token=new PendingIntent();
                        }
                    }
                    static class ShellAccess {
                        static Intent source; static PendingIntent token; static int display;
                        static boolean fullscreen; static boolean fail; static Rect bounds; static String noted;
                        static void sendActivityOnDisplay(PendingIntent p, int d, Rect b) throws IOException {
                            token=p; display=d; bounds=b; noted=IndependentActivityLaunches.last();
                            if(fail) throw new IOException("rejected");
                        }
                        static void launchActivityOnDisplay(Intent i, int d, boolean f, Rect b) {
                            source=i; display=d; fullscreen=f; bounds=b; noted=IndependentActivityLaunches.last();
                        }
                    }
                """ + RuntimeSourceFixture.methods("OrdinaryActivityLaunch", "launch", "send", "targetPackage") + """
                    public static void verify() throws Exception {
                        Context c=new Context(); Intent i=new Intent();
                        launch(c,i,AndroidLaunchSpec.Delivery.SHELL_INTENT,0);
                        if(ShellAccess.source!=i || !ShellAccess.fullscreen || ShellAccess.display!=0
                                || AndroidPendingActivityLaunch.token!=null) throw new AssertionError("direct path");
                        check(ShellAccess.noted.equals("0:example.app"), "direct launch was not recorded before dispatch");
                        launch(c,i,AndroidLaunchSpec.Delivery.APP_PENDING_INTENT,7);
                        if(AndroidPendingActivityLaunch.source!=i || ShellAccess.display!=7
                                || ShellAccess.token!=AndroidPendingActivityLaunch.token
                                || ShellAccess.token.cancellations!=1) throw new AssertionError("app identity");
                        i.component = new Component("example.explicit");
                        launch(c,i,AndroidLaunchSpec.Delivery.APP_PENDING_INTENT,7);
                        check(ShellAccess.noted.equals("7:example.explicit"),
                                "pending launch did not name its component's application");
                        i.component = null;
                        ShellAccess.fail=true;
                        try { launch(c,i,AndroidLaunchSpec.Delivery.APP_PENDING_INTENT,0);
                            throw new AssertionError("failure was hidden");
                        } catch(IOException expected) {}
                        if(ShellAccess.token.cancellations!=1) throw new AssertionError("failed token leaked");
                        ShellAccess.fail=false;
                        var windowed = new DesktopLaunchPresentation(); windowed.mode = DesktopLaunchMode.WINDOWED;
                        for (var delivery : AndroidLaunchSpec.Delivery.values()) {
                            launch(c,i,delivery,7,windowed);
                            check(ShellAccess.bounds == requestedBounds && ShellAccess.display == 7,
                                    "windowed Intent lost its presentation");
                        }
                        PendingIntent published = new PendingIntent();
                        send(published,7,windowed);
                        check(ShellAccess.token == published && published.cancellations == 0
                                && ShellAccess.bounds == requestedBounds, "published token ownership changed");
                        check(ShellAccess.noted.equals("7:null"), "an opaque token claimed a specific application");
                        ShellAccess.fail=true;
                        try { send(published,7,windowed); throw new AssertionError("denial ignored"); }
                        catch (IOException expected) { }
                        check(published.cancellations == 0, "failure revoked publisher token");
                    }
                """);
    }

    @Test public void independentFreeformRequiresSharedFirmwarePolicyAndShellButNotDesktop() throws Exception {
        RuntimeSourceFixture.verify("""
                enum DesktopLaunchMode { AUTO, WINDOWED, FULLSCREEN }
                static class DesktopLaunchPresentation { DesktopLaunchMode mode; int preferredTaskId = -1; }
                static class ShellAccess { static boolean ready; static boolean isReady() { return ready; } }
                static class PlatformDrivers {
                    static boolean supported;
                    static PlatformDrivers current() { return new PlatformDrivers(); }
                    PlatformDrivers windowing() { return this; }
                    boolean supportsIndependentFreeform() { return supported; }
                }
                """ + RuntimeSourceFixture.methods("OrdinaryActivityLaunch", "canLaunchWindowed", "requirePresentation") + """
                public static void verify() {
                    for (boolean shell : new boolean[] {false, true}) for (boolean supported : new boolean[] {false, true}) {
                        ShellAccess.ready = shell; PlatformDrivers.supported = supported;
                        check(canLaunchWindowed() == (shell && supported), "incorrect admission");
                        for (var mode : DesktopLaunchMode.values()) {
                            var p = new DesktopLaunchPresentation(); p.mode = mode;
                            boolean accepted = true;
                            try { requirePresentation(p); } catch (IllegalStateException denied) { accepted = false; }
                            check(accepted == (mode != DesktopLaunchMode.WINDOWED || shell && supported), "wrong mode admission");
                        }
                    }
                }
                """);
    }
}
