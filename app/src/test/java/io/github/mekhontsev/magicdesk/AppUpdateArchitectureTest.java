package io.github.mekhontsev.magicdesk;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;
import static org.junit.Assert.*;

public final class AppUpdateArchitectureTest {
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
        assertTrue(source("AppUpdateResumeActivity").contains("MagicDeskRuntime.startAutomation(this)"));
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
        final String framework = source("FrameworkUserApi");
        assertTrue(framework.contains("\"startActivityAsUser\""));
        assertTrue(framework.contains(".invoke(service, null, \"com.android.shell\""));
        assertTrue(framework.contains("-1, 0, null, null, userId)"));
        assertTrue(framework.contains("\"isStartResultSuccessful\""));
    }

    @Test public void runtimeEntryIsProtected() throws Exception {
        var activity = TestManifest.component("activity", ".AppUpdateResumeActivity");
        TestManifest.assertAttribute(activity, "permission", "android.permission.INSTALL_PACKAGES");
        TestManifest.assertAttribute(activity, "theme", "@android:style/Theme.NoDisplay");
        assertFalse(Boolean.parseBoolean(TestManifest.attribute(activity, "noHistory")));
        assertTrue(source("AppUpdateResumeActivity").contains("finish()"));
        TestManifest.assertAttribute(TestManifest.component("service", ".MagicDeskRuntimeService"), "exported", "false");
    }
}
