package io.github.mekhontsev.magicdesk;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class LauncherProfilesTest {
    @Test public void exactLaunchesNeverSubstituteSiblingEntriesOrRepeatPackageQueries() throws Exception {
        RuntimeSourceFixture.verify("""
                static class android { static class os { static class Build { static class VERSION { static int SDK_INT = 31; } } } }
                static class DisplayMetrics { static final int DENSITY_XHIGH = 320; }
                static class Renderer { int render(int value) { return value; } }
                final Renderer mIconRenderer = new Renderer();
                record AppLaunchTarget(String packageName, String activityClassName) {
                    static AppLaunchTarget packageDefault(String pkg) { return new AppLaunchTarget(pkg, ""); }
                    String stableKey() { return packageName + activityClassName; }
                }
                record AppIdentity(String packageName) { void requireProfile(int profile) {} }
                record AppItem(AppIdentity identity, AppLaunchTarget launchTarget, String label) {
                    AppItem(int profile, String label, String pkg, boolean canFloat, int pref, int icon, AppLaunchTarget t) {
                        this(new AppIdentity(pkg), t, label);
                    }
                }
                record ComponentName(String pkg, String activity) {}
                static class ApplicationInfo {
                    int labelReads;
                    String loadLabel(PackageManager pm) { labelReads++; return "Package label"; }
                }
                static class ActivityInfo {
                    final ApplicationInfo applicationInfo = new ApplicationInfo();
                    String loadLabel(PackageManager pm) { return "Activity label"; }
                }
                static class LauncherActivityInfo {
                    final ActivityInfo activity = new ActivityInfo();
                    int icons;
                    int getIcon(int density) { icons++; return 3; }
                    ActivityInfo getActivityInfo() {
                        check(android.os.Build.VERSION.SDK_INT >= 31, "queried unavailable ActivityInfo");
                        return activity;
                    }
                    ApplicationInfo getApplicationInfo() { return activity.applicationInfo; }
                    String getLabel() { return "Launcher label"; }
                }
                static class PackageManager {
                    static class NameNotFoundException extends Exception {}
                    int packageReads, componentReads;
                    final ActivityInfo activity = new ActivityInfo();
                    ActivityInfo getActivityInfo(ComponentName c, int flags) throws NameNotFoundException {
                        componentReads++; return activity;
                    }
                    ApplicationInfo getApplicationInfo(String pkg, int flags) throws NameNotFoundException {
                        packageReads++; return activity.applicationInfo;
                    }
                }
                static class Log { static void w(String tag, String msg, Exception e) {} }
                final String TAG = ""; final int mProfile = 0;
                final PackageManager mPackageManager = new PackageManager();
                final LauncherActivityInfo launcher = new LauncherActivityInfo();
                boolean listed;
                int launcherReads;
                LauncherActivityInfo findLauncherActivity(String pkg) { launcherReads++; return listed ? launcher : null; }
                int fullscreenPreference(ActivityInfo a, ApplicationInfo i) { return 0; }
                int loadIcon(ActivityInfo a, ApplicationInfo i) { return 0; }
                public static void verify() {
                    var f = new Fixture();
                    var app = new AppIdentity("pkg");
                    var tool = new AppLaunchTarget("pkg", "Tool");
                    var main = AppLaunchTarget.packageDefault("pkg");
                    var sibling = new AppItem(app, tool, "Tool label");
                    var known = List.of(sibling);
                    check(f.findOrLoad(known, app, false) == sibling, "lost package presentation");
                    check(f.findOrLoad(known, app, tool, false) == sibling, "lost exact cache hit");
                    check(f.launcherReads == 0 && f.mPackageManager.componentReads == 0, "cache hit queried metadata");
                    var outside = f.findOrLoad(known, app, main, false);
                    check(main.equals(outside.launchTarget) && outside.label.equals("Package label"), "borrowed sibling target");
                    check(f.launcherReads == 1 && f.mPackageManager.packageReads == 1, "repeated missing launcher lookup");
                    f.listed = true;
                    check(f.findOrLoad(List.of(), app, false).label.equals("Launcher label"), "lost launcher metadata");
                    check(f.launcherReads == 2 && f.mPackageManager.packageReads == 1, "listed package queried twice");
                    var exact = f.findOrLoad(List.of(), app, tool, false);
                    check(exact.launchTarget.equals(tool) && exact.label.equals("Activity label"), "lost component");
                    check(f.mPackageManager.componentReads == 1 && f.mPackageManager.activity.applicationInfo.labelReads == 1,
                            "read package fallback despite activity label");
                    check(f.launcher.icons == 0, "queried launcher icon despite ActivityInfo");
                    android.os.Build.VERSION.SDK_INT = 30;
                    check(f.findOrLoad(List.of(), app, false).label.equals("Launcher label"), "Android 11 label");
                    check(f.launcher.icons == 1 && f.mPackageManager.componentReads == 1 && f.mPackageManager.packageReads == 1,
                            "Android 11 looked up metadata outside the launcher profile");
                }
                """ + RuntimeSourceFixture.methods("LauncherAppRepository", "findOrLoad", "findApplication", "loadPackage",
                        "activityInfo", "explicitItem"));
    }

    @Test public void identicalPackagesKeepSeparateStartKeysAndDoNotEnterLocalTaskActions() {
        final var owner = new AppProfile(0, 0);
        final var work = new AppProfile(10, 24);
        final var component = AppLaunchTarget.explicit("test.calculator", "test.calculator.Main", "android.intent.action.MAIN");
        final var personalApp = new AppItem(owner, "Calculator", component.packageName, false, "", null, component);
        final var workApp = new AppItem(work, "Calculator", component.packageName, false, "", null, component);
        final var entries = ApplicationCatalog.ProfileEntries.split(List.of(workApp, personalApp), owner);
        assertEquals(List.of(personalApp), entries.local());
        assertEquals(1, entries.other().size());
        assertSame(workApp, entries.other().get(0).app);
        assertNotEquals(StartMenuEntry.app(personalApp).stableKey(), entries.other().get(0).stableKey());
        assertNull(LauncherAppRepository.findApplication(entries.local(), workApp.identity));
    }
}
