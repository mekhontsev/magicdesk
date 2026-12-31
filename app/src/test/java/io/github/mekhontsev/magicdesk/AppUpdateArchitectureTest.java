package io.github.mekhontsev.magicdesk;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;
import static org.junit.Assert.*;

public final class AppUpdateArchitectureTest {
    @Test public void updateMustNotTearDownARoutedVirtualDisplay() throws Exception {
        RuntimeSourceFixture.verify("""
                static class MagicDeskRuntime {
                    static int target = -1;
                    static boolean busy;
                    static int inputDisplayId() { return target; }
                    static boolean inputTransitioning() { return busy; }
                }
                static class DesktopDisplayCatalog {
                    static int reads;
                    boolean owned;
                    static DesktopDisplayCatalog require(int id, String uniqueId) {
                        reads++;
                        var result = new DesktopDisplayCatalog();
                        result.owned = id == 8;
                        return result;
                    }
                }
                public static void verify() throws Exception {
                    requireStableInput();
                    MagicDeskRuntime.target = 0;
                    requireStableInput();
                    MagicDeskRuntime.busy = true;
                    try { requireStableInput(); throw new AssertionError("ignored input handoff"); }
                    catch (IllegalStateException expected) {}
                    check(DesktopDisplayCatalog.reads == 0, "queried catalog unnecessarily");
                    MagicDeskRuntime.busy = false;
                    MagicDeskRuntime.target = 7;
                    requireStableInput();
                    MagicDeskRuntime.target = 8;
                    try { requireStableInput(); throw new AssertionError("destroyed routed display"); }
                    catch (IllegalArgumentException expected) {}
                }
                """ + RuntimeSourceFixture.methods("MagicDeskAppUpdates", "requireStableInput"));
    }

    private String source(String name) throws Exception {
        return Files.readString(Path.of("src/main/java/io/github/mekhontsev/magicdesk/" + name + ".java"));
    }

    @Test public void onlyTheUpdaterSurvivesTheApplication() throws Exception {
        final String launch = source("ShellServiceLauncher");
        assertTrue(launch.contains("COMMAND(ShellCommandService.class, \"command\", false)"));
        assertTrue(launch.contains("UPDATE(ShellAppUpdateService.class, \"app_update\", true)"));
        assertTrue(source("ShizukuServiceLauncher").contains(".daemon(service.independent)"));
        assertTrue(source("ShellServiceProcess").contains("if (!kind.independent)"));
        assertTrue(source("ShellServiceProcess").contains("owner.linkToDeath(destroy::run, 0)"));
        assertFalse(source("ShellCommandService").contains("ShellAppUpdate.installer("));
        final String worker = source("ShellAppUpdateService");
        assertTrue(worker.contains("FrameworkPackageInstallerApi.resultCallback("));
        assertTrue(worker.contains("AppUpdateResumeActivity.class.getName()"));
        assertTrue(worker.contains("FrameworkUserApi.startShellActivity("));
        assertFalse(worker.contains(".startActivity("));
        assertTrue(worker.contains("System.exit(0)"));
        assertTrue(source("AppUpdateResumeActivity").contains("AppUpdateResume.start("));
        assertTrue(source("AppUpdateResume").contains("MagicDeskRuntime.startAutomation(context)"));
    }

    @Test public void shellInstallerExplicitlyReplacesTheExistingPackage() throws Exception {
        assertTrue(source("ShellAppUpdate").contains("FrameworkPackageInstallerApi.replacementParams("));
        final String framework = source("FrameworkPackageInstallerApi");
        assertTrue(framework.contains("INSTALL_REPLACE_EXISTING"));
        assertTrue(framework.contains("flags.getInt(params) | replace"));
        assertFalse(framework.contains("INSTALL_ALLOW_DOWNGRADE"));
    }

    @Test public void onlyTheDurableSubmittedStateCanReachTheWorker() throws Exception {
        String start = RuntimeSourceFixture.methods("MagicDeskAppUpdates", "start");
        assertTrue(start.contains("static synchronized JSONObject start("));
        assertTrue(RuntimeSourceFixture.methods("MagicDeskAppUpdates", "status")
                .contains("static synchronized JSONObject status("));
        RuntimeSourceFixture.assertOrder(start, "save(preferences, receipt)", "ShellAccess.prepareMagicDeskUpdate(",
                "AppUpdateReceipt.submitted(");
        String staged = start.substring(start.indexOf("AppUpdateReceipt.submitted("));
        RuntimeSourceFixture.assertOrder(staged, "ParcelFileDescriptor.open(", "ui.updatePowerState(",
                "save(preferences, receipt)", "AppUpdateWorkerConnection.begin(");
    }

    @Test public void installerRestartUsesShellIdentityAndTheRequestedProfile() throws Exception {
        String restart = RuntimeSourceFixture.methods("ShellAppUpdateService", "restartAutomation");
        RuntimeSourceFixture.assertOrder(restart, "!mPower.blackScreen()", "callProvider(mUserId,",
                "accepted.getBoolean(\"accepted\")", "return;", "FrameworkUserApi.startShellActivity(");
        assertTrue(restart.contains("resume.putInt(\"sessionId\", mSessionId)"));
        assertTrue(restart.contains("resume.putString(\"updateId\", mUpdateId)"));
        final String framework = source("FrameworkUserApi");
        assertTrue(framework.contains("\"startActivityAsUser\""));
        assertTrue(framework.contains(".invoke(service, null, \"com.android.shell\""));
        assertTrue(source("ShellAppUpdateService").contains(".putExtra(\"updateResume\", resume), mUserId)"));
        assertTrue(framework.contains("startShellActivity(intent, userId, null);"));
        assertTrue(framework.contains("-1, 0, null, options, userId)"));
        assertTrue(framework.contains("\"isStartResultSuccessful\""));
    }

    @Test public void runtimeEntryIsProtected() throws Exception {
        RuntimeSourceFixture.assertOrder(source("ShellServiceProvider"), "ShellAccess.isSupportedServiceUid(",
                "enforceCallingPermission(android.Manifest.permission.INSTALL_PACKAGES",
                "Binder.clearCallingIdentity()", "MagicDeskAppUpdates.requireInstalled(", "AppUpdateResume.start(",
                "Binder.restoreCallingIdentity(");
        var activity = TestManifest.component("activity", ".AppUpdateResumeActivity");
        TestManifest.assertAttribute(activity, "permission", "android.permission.INSTALL_PACKAGES");
        TestManifest.assertAttribute(activity, "theme", "@android:style/Theme.NoDisplay");
        assertFalse(Boolean.parseBoolean(TestManifest.attribute(activity, "noHistory")));
        assertTrue(source("AppUpdateResumeActivity").contains("finish()"));
        TestManifest.assertAttribute(TestManifest.component("service", ".MagicDeskRuntimeService"), "exported", "false");
    }
}
