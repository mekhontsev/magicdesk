package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class DesktopInfrastructureTasksTest {
    @Test public void shortComponentNamesAreRelativeToTheInstalledPackageOnly() {
        String cls = DesktopChromeActivity.class.getName();
        String namespace = DesktopChromeActivity.class.getPackage().getName();
        String variant = namespace + ".debug";
        assertTrue(ComponentNames.matches(variant + "/" + cls, variant, cls));
        assertTrue(ComponentNames.matches(namespace + "/.DesktopChromeActivity", namespace, cls));
        assertFalse(ComponentNames.matches(variant + "/.DesktopChromeActivity", variant, cls));
        assertFalse(ComponentNames.matches(namespace + "/" + cls, variant, cls));
        assertFalse(ComponentNames.matches(variant + "/", variant, cls));
    }

    @Test
    public void classifiesDesktopChromeAndBackstop() {
        assertTrue(DesktopInfrastructureTasks.isComponentName(
                componentName("DesktopChromeActivity")));
        assertTrue(DesktopInfrastructureTasks.isComponentName(
                componentName("TaskAreaBackstopActivity")));
    }

    @Test
    public void doesNotClassifyDesktopHostOrApplication() {
        assertFalse(DesktopInfrastructureTasks.isComponentName(
                componentName("DiagnosticsActivity")));
        assertFalse(DesktopInfrastructureTasks.isComponentName(
                componentName("DesktopActivity")));
        assertFalse(DesktopInfrastructureTasks.isComponentName(
                "org.example/org.example.MainActivity"));
        assertFalse(DesktopInfrastructureTasks.isComponentName(null));
    }

    private static String componentName(final String className) {
        return BuildConfig.APPLICATION_ID + "/."
                + className;
    }

    @Test
    public void onlyHomeInAnAuxiliaryAreaIsInfrastructure() {
        for (String name : new String[]{"LauncherHomeActivity", "LauncherSecondaryHomeActivity"}) {
            String launcher = componentName(name);
            assertTrue(DesktopInfrastructureTasks.isAuxiliaryHome(true, 20001, launcher, launcher));
            assertFalse(DesktopInfrastructureTasks.isAuxiliaryHome(true, 1, launcher, launcher));
            assertFalse(DesktopHostComponents.isHostComponentName(launcher));
        }
        final String home = componentName("PhoneHomeActivity");
        assertTrue(DesktopInfrastructureTasks.isAuxiliaryHome(true, 20001, home, home));
        assertFalse(DesktopInfrastructureTasks.isAuxiliaryHome(true, 1, home, home));
        assertFalse(DesktopInfrastructureTasks.isAuxiliaryHome(true, -1, home, home));
        assertFalse(DesktopInfrastructureTasks.isAuxiliaryHome(false, 20001, home, home));
        assertFalse(DesktopInfrastructureTasks.isAuxiliaryHome(true, 20001,
                "example/.Home", "example/.Home"));
        assertFalse(DesktopInfrastructureTasks.isAuxiliaryHome(false, 20001,
                componentName("FileManagerActivity"), componentName("FileManagerActivity")));
    }
}
