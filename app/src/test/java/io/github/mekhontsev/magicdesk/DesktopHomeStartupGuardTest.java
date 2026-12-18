package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public final class DesktopHomeStartupGuardTest {
    @Test public void independentHostHasNoHomeFilterAndIsAlwaysEnabled() throws Exception {
        final NodeList activities = TestManifest.application().getElementsByTagName("activity");
        final String android = "http://schemas.android.com/apk/res/android";
        int found = 0;
        for (int i = 0; i < activities.getLength(); i++) {
            final Element activity = (Element) activities.item(i);
            if (!".IndependentDesktopActivity".equals(activity.getAttributeNS(android, "name"))) continue;
            found++;
            assertFalse("false".equals(activity.getAttributeNS(android, "enabled")));
            assertEquals(0, activity.getElementsByTagName("intent-filter").getLength());
            assertFalse("The independent host must survive Recents trimming behind Home",
                    Boolean.parseBoolean(activity.getAttributeNS(android, "excludeFromRecents")));
            assertEquals("android.permission.MANAGE_ACTIVITY_TASKS", activity.getAttributeNS(android, "permission"));
        }
        assertEquals(1, found);
    }

    @Test public void independentHostLaunchAndReopenHaveDistinctTaskSemantics() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Context {}
                static class IndependentDesktopActivity {}
                static class Intent {
                    static final int FLAG_ACTIVITY_NEW_TASK=1, FLAG_ACTIVITY_CLEAR_TOP=2,
                            FLAG_ACTIVITY_SINGLE_TOP=4, FLAG_ACTIVITY_MULTIPLE_TASK=8;
                    final Class<?> component;
                    int flags;
                    Intent(Context context, Class<?> component) { this.component=component; }
                    Intent addFlags(int value) { flags |= value; return this; }
                }
                """ + RuntimeSourceFixture.methods("IndependentDesktopActivity",
                        "createLaunchIntent", "createDesktopHostIntent") + """
                public static void verify() {
                    Intent host = createDesktopHostIntent(new Context());
                    check(host.component == IndependentDesktopActivity.class && host.flags == 15,
                            "each display needs an explicit independent host");
                    Intent reopen = createLaunchIntent(new Context());
                    check(reopen.flags == 7, "Start must reuse its existing host");
                }
                """);
    }

    @Test public void setupResumesOnlyThroughTheSessionOwner() throws Exception {
        final String method = RuntimeSourceFixture.methods("DeviceSetupActivity", "launchMagicDeskAfterPermission");
        assertTrue(method.contains("DesktopDisplayDriverSupport.showPrepared(pendingTarget)"));
        assertTrue(method.contains("new Intent(this, ControlActivity.class)"));
        assertFalse(method.contains("DesktopActivity.class"));
    }

    @Test
    public void sessionHostUsesAnExplicitComponentAndTypedHomeRoot() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Context {}
                static class DesktopActivity {}
                static class Intent {
                    static final int FLAG_ACTIVITY_NEW_TASK = 1,
                            FLAG_ACTIVITY_CLEAR_TOP = 2, FLAG_ACTIVITY_SINGLE_TOP = 4,
                            FLAG_ACTIVITY_MULTIPLE_TASK = 8;
                    final Class<?> component;
                    int flags;
                    Intent(Context context, Class<?> component) { this.component = component; }
                    Intent addFlags(int value) { flags |= value; return this; }
                }
                """ + RuntimeSourceFixture.methods("DesktopActivity",
                        "createLaunchIntent", "createDesktopHostIntent") + """
                public static void verify() {
                    Intent intent = createDesktopHostIntent(new Context());
                    check(intent.component == DesktopActivity.class, "host must be explicit");
                    check((intent.flags & (Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_MULTIPLE_TASK)) == 9, "display-local task");
                }
                """);
        final String source = Files.readString(Path.of(
                "src/main/java/io/github/mekhontsev/magicdesk/ShellDesktopHostLauncher.java"));
        assertTrue(source.contains("DesktopHostComponents.activityTypeForClass("));
        assertTrue(source.contains("activityType != expectedType"));
        assertTrue(source.contains("mService, displayId, taskId"));
    }

    @Test
    public void secondaryHomeAllowsPerDisplayInstances() throws Exception {
        final NodeList activities = TestManifest.application().getElementsByTagName("activity");
        final String android = "http://schemas.android.com/apk/res/android";
        int found = 0;
        for (int i = 0; i < activities.getLength(); i++) {
            final Element activity = (Element) activities.item(i);
            final NodeList categories = activity.getElementsByTagName("category");
            for (int j = 0; j < categories.getLength(); j++) {
                final String category = ((Element) categories.item(j))
                        .getAttributeNS(android, "name");
                if ("android.intent.category.SECONDARY_HOME".equals(category)) {
                    // Android reroutes singleTask/singleInstance HOME to display 0.
                    assertEquals("secondary HOME must support a display-local instance",
                            "singleTop", activity.getAttributeNS(android, "launchMode"));
                    found++;
                }
            }
        }
        assertEquals("leased and user-registered launchers", 2, found);
    }

    @Test
    public void applicationEnablesItsRegisteredBackCallbacks() throws Exception {
        final Element application = TestManifest.application();
        assertTrue("HOME must handle Back instead of finishing",
                "true".equals(application.getAttributeNS(
                        "http://schemas.android.com/apk/res/android",
                        "enableOnBackInvokedCallback")));
    }

    @Test
    public void homeSurfacesAreDisabledBeforeAnySession() throws Exception {
        final NodeList activities = TestManifest.application().getElementsByTagName("activity");
        int found = 0;
        final String android = "http://schemas.android.com/apk/res/android";
        for (int i = 0; i < activities.getLength(); i++) {
            final Element activity = (Element) activities.item(i);
            final String name = activity.getAttributeNS(android, "name");
            if (".PhoneHomeActivity".equals(name)) {
                assertTrue("primary HOME must reuse the standard HOME root",
                        "singleTop".equals(activity.getAttributeNS(android, "launchMode")));
            }
            final NodeList categories = activity.getElementsByTagName("category");
            boolean home = false;
            for (int j = 0; j < categories.getLength(); j++) {
                final String category = ((Element) categories.item(j))
                        .getAttributeNS(android, "name");
                home |= "android.intent.category.HOME".equals(category)
                        || "android.intent.category.SECONDARY_HOME".equals(category);
            }
            if (home) {
                assertTrue(name, "false".equals(activity.getAttributeNS(android, "enabled")));
                found++;
            }
        }
        assertEquals("distinct primary and secondary surfaces for each registration", 4, found);
    }

    @Test
    public void primaryHomeIdentityDoesNotDependOnWorkspaceResidency() throws Exception {
        final NodeList activities = TestManifest.application().getElementsByTagName("activity");
        final String android = "http://schemas.android.com/apk/res/android";
        int primary = 0;
        for (int i = 0; i < activities.getLength(); i++) {
            final Element activity = (Element) activities.item(i);
            final NodeList categories = activity.getElementsByTagName("category");
            for (int j = 0; j < categories.getLength(); j++) {
                if ("android.intent.category.HOME".equals(((Element) categories.item(j))
                        .getAttributeNS(android, "name"))) {
                    assertTrue(java.util.Set.of(".PhoneHomeActivity", ".LauncherHomeActivity")
                            .contains(activity.getAttributeNS(android, "name")));
                    primary++;
                }
            }
        }
        assertEquals("stable identity for each mutually exclusive registration", 2, primary);
        final String source = Files.readString(Path.of(
                "src/main/java/io/github/mekhontsev/magicdesk/PhoneHomeActivity.java"));
        assertTrue(source.contains("extends DesktopShellActivity"));
    }

    @Test public void regularHomeHasDistinctTaskIdentitiesForPhoneAndSecondaryDisplays() throws Exception {
        final NodeList activities = TestManifest.application().getElementsByTagName("activity");
        final String android = "http://schemas.android.com/apk/res/android";
        final var affinities = new java.util.HashSet<String>();
        for (int i = 0; i < activities.getLength(); i++) {
            final Element activity = (Element) activities.item(i);
            final String name = activity.getAttributeNS(android, "name");
            final boolean secondary = name.equals(".LauncherSecondaryHomeActivity");
            if (!secondary && !name.equals(".LauncherHomeActivity")) continue;
            final String affinity = activity.getAttributeNS(android, "taskAffinity");
            assertFalse(affinity.isEmpty());
            assertTrue("primary and secondary Home must not reuse a task", affinities.add(affinity));
            final var categories = new java.util.HashSet<String>();
            final NodeList nodes = activity.getElementsByTagName("category");
            for (int j = 0; j < nodes.getLength(); j++)
                categories.add(((Element) nodes.item(j)).getAttributeNS(android, "name"));
            assertEquals(java.util.Set.of("android.intent.category.DEFAULT", secondary
                    ? "android.intent.category.SECONDARY_HOME" : "android.intent.category.HOME"), categories);
        }
        assertEquals(2, affinities.size());
    }

    @Test
    public void independentSecondaryHomeStateSharesTheAtomicComponentBatch() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Build { static class VERSION { static int SDK_INT = 35; } }
                static class PhoneHomeActivity {}
                static class DesktopActivity {}
                record ComponentName(Context context, Class<?> activity) {}
                record Context(PackageManager getPackageManager) {}
                static final PackageManager manager = new PackageManager();
                static class MagicDeskApplication {
                    static Context applicationContext() { return new Context(manager); }
                }
                static class PackageManager {
                    static final int COMPONENT_ENABLED_STATE_ENABLED = 1, COMPONENT_ENABLED_STATE_DISABLED = 2,
                            DONT_KILL_APP = 1;
                    record ComponentEnabledSetting(ComponentName name, int state, int flags) {}
                    int batches;
                    int getComponentEnabledSetting(ComponentName name) { return 1; }
                    void setComponentEnabledSetting(ComponentName name, int state, int flags) {
                        throw new AssertionError("non-atomic HOME write");
                    }
                    void setComponentEnabledSettings(List<ComponentEnabledSetting> pair) {
                        batches++;
                        var context = MagicDeskApplication.applicationContext();
                        check(pair.equals(List.of(
                                new ComponentEnabledSetting(new ComponentName(context, PhoneHomeActivity.class), 1, 1),
                                new ComponentEnabledSetting(new ComponentName(context, DesktopActivity.class), 2, 1))),
                                "wrong HOME components, flags or secondary state");
                    }
                }
                public static void verify() throws Exception {
                    apply(true, false);
                    check(manager.batches == 1, "mismatched secondary did not update");
                }
                static class HomeComponents {
                """ + RuntimeSourceFixture.methods("HomeComponents", "set", "commit") + "}"
                + RuntimeSourceFixture.methods("DesktopHomeSurfaceRouter", "state", "apply"));
    }

    @Test
    public void coldStartProtectsTheChosenLauncherButRelinquishesBorrowedAndOrphanedHome() throws Exception {
        RuntimeSourceFixture.verify("""
                static final int HOME_FLAGS = 0;
                static final String TAG = "home";
                static boolean registered, holder, resolved;
                static int disables, marks, starts;
                static class RoleManager {
                    static final String ROLE_HOME="home";
                    boolean isRoleAvailable(String role) { return true; }
                    boolean isRoleHeld(String role) { return holder; }
                }
                static class Intent {
                    static final String ACTION_MAIN="main", CATEGORY_HOME="home";
                    Intent(String a) {}
                    Intent addCategory(String c) { return this; }
                    Intent addFlags(int f) { return this; }
                }
                static class ActivityInfo { String packageName="md"; }
                static class ResolveInfo { ActivityInfo activityInfo=new ActivityInfo(); }
                static class Context {
                    RoleManager getSystemService(Class<?> c) { return new RoleManager(); }
                    Context getPackageManager() { return this; }
                    ResolveInfo resolveActivity(Intent i, int f) { return resolved ? new ResolveInfo() : null; }
                    String getPackageName() { return "md"; }
                    void startActivity(Intent i) { starts++; }
                }
                static class DesktopHomeRoleLease {
                    static class State { boolean homeRole; State(boolean role) { homeRole=role; } }
                    static State state;
                    static State snapshot() { return state; }
                    static void markStartupRelinquished() throws IOException { marks++; }
                }
                static class LauncherHomeActivity { static boolean registered(Context c) { return registered; } }
                static class DesktopHomeSurfaceRouter { static void disableHomeSurfaces() throws IOException { disables++; } }
                static class Log {
                    static void e(String t, String m, Throwable e) {}
                    static void w(String t, String m, Throwable e) {}
                    static void w(String t, String m) {}
                }
                public static void verify() {
                    for (boolean offered : List.of(false,true))
                        for (Boolean lease : new Boolean[]{null,false,true})
                            for (boolean role : List.of(false,true))
                                for (boolean component : List.of(false,true)) {
                                    disables = marks = starts = 0;
                                    registered=offered; holder=role; resolved=component;
                                    DesktopHomeRoleLease.state = lease == null ? null : new DesktopHomeRoleLease.State(lease);
                                    boolean borrowed = Boolean.TRUE.equals(lease);
                                    boolean protect = offered && !borrowed;
                                    boolean restore = !protect && (role || component || borrowed);
                                    check(relinquishStaleHome(new Context()) == restore, "recovery disposition");
                                    check(disables == (protect ? 0 : 1), "wrong component cleanup");
                                    check(starts == (restore ? 1 : 0) && marks == starts, "wrong role handoff");
                                }
                }
                """ + RuntimeSourceFixture.methods("DesktopHomeStartupGuard", "relinquishStaleHome"));
    }

    @Test
    public void recoveryDoesNotLatchAdmissionForTheProcessLifetime() throws Exception {
        final String source = Files.readString(Path.of(
                "src/main/java/io/github/mekhontsev/magicdesk/DesktopHomeStartupGuard.java"));
        assertFalse(source.contains("sRelinquishedOnProcessStart"));
        for (final String activity : new String[] {"DesktopShellActivity"}) {
            final String activitySource = Files.readString(Path.of(
                    "src/main/java/io/github/mekhontsev/magicdesk/" + activity + ".java"));
            assertFalse(activitySource.contains("shouldDiscardStaleHomeLaunch"));
            assertTrue(activitySource.contains("HomeLease()"));
        }
    }

}
