package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class SettingsActivityManifestTest {
    @Test public void settingsUsesProtectedResizableDesktopTask() throws Exception {
        var activity = TestManifest.component("activity", ".SettingsActivity");
        TestManifest.assertAttribute(activity, "exported", "true");
        TestManifest.assertAttribute(activity, "permission", "android.permission.MANAGE_ACTIVITY_TASKS");
        TestManifest.assertAttribute(activity, "launchMode", "singleTop");
        TestManifest.assertAttribute(activity, "resizeableActivity", "true");
        TestManifest.assertAttribute(activity, "taskAffinity", "${applicationId}.settings");
    }
}
