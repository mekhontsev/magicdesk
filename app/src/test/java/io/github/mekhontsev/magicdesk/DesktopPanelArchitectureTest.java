package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class DesktopPanelArchitectureTest {
    @Test public void startReleasesItsPanelBeforeDispatchAndNeverClosesANewerPanel() throws IOException {
        String open = RuntimeSourceFixture.methods("StartMenuController", "open");
        int dismiss = open.indexOf("mActivity.hideAllPanels()");
        assertTrue(dismiss >= 0 && dismiss < open.indexOf("StartEntryLauncher.open("));
        assertFalse(open.contains("::hideAllPanels"));
        String contextLaunch = RuntimeSourceFixture.methods("DesktopContextMenuController", "launchApp", "showAppActionsMenu");
        assertFalse(contextLaunch.contains("::hideAllPanels"));
    }

    @Test public void shellPresentationStopsItsProducerBeforeRevokingGeometryOwners() throws IOException {
        String release = RuntimeSourceFixture.methods("DesktopShellActivity", "releaseDesktopUiWindows");
        assertTrue(release.indexOf("mTaskbarRevealController.release()") < release.indexOf("mShellPresentation.close()"));
        assertTrue(release.indexOf("mShellPresentation.close()") < release.indexOf("mHomeSurfaceHost.close()"));
        assertTrue(release.indexOf("mShellPresentation.close()") < release.indexOf("mDesktopLayout.release()"));
    }

    @Test
    public void manifestNeedsNoDisplayOverOtherAppsPermission()
            throws IOException {
        final String manifest = read("src/main/AndroidManifest.xml");

        assertFalse(manifest.contains("SYSTEM_ALERT_WINDOW"));
        assertFalse(manifest.contains("ACTION_MANAGE_OVERLAY_PERMISSION"));
    }

    @Test
    public void chromeHostIsShellProtectedPersistentInfrastructure()
            throws IOException {
        final String manifest = read("src/main/AndroidManifest.xml");
        final int activity = manifest.indexOf(
                "android:name=\".DesktopChromeActivity\"");
        assertTrue("DesktopChromeActivity is declared", activity >= 0);
        final int end = manifest.indexOf("/>", activity);
        assertTrue("DesktopChromeActivity declaration is complete",
                end > activity);
        final String declaration = manifest.substring(activity, end);

        assertTrue(declaration.contains("android:exported=\"true\""));
        assertTrue(declaration.contains(
                "android:permission=\"android.permission.MANAGE_ACTIVITY_TASKS\""));
        assertTrue(declaration.contains("android:excludeFromRecents=\"true\""));
        assertTrue(declaration.contains(
                "android:taskAffinity=\"${applicationId}.desktop_chrome\""));
        assertFalse(manifest.contains(".DesktopPanelActivity"));
        assertFalse(manifest.contains(".DesktopTaskbarActivity"));
    }

    @Test
    public void desktopPanelsUseApplicationWindows() throws IOException {
        final String controller = read(
                "src/main/java/io/github/mekhontsev/magicdesk/"
                        + "DesktopPanelWindowController.java");

        assertTrue(controller.contains("TYPE_APPLICATION_PANEL"));
        assertFalse(controller.contains("TYPE_APPLICATION_OVERLAY"));
    }

    @Test
    public void chromeHostIsOutsideApplicationRootTaskSiblings()
            throws IOException {
        final String controller = read(
                "src/main/java/io/github/mekhontsev/magicdesk/"
                        + "DesktopPanelWindowController.java");
        final String host = read(
                "src/main/java/io/github/mekhontsev/magicdesk/"
                        + "ShellDesktopChromeHost.java");
        final String styles = read("src/main/res/values/styles.xml");

        assertTrue(controller.contains("prepareDesktopChromeHost"));
        assertFalse(controller.contains("startActivity("));
        assertTrue(host.contains("launchFullscreenTaskBehind"));
        assertTrue(host.contains("TaskDisplayAreaHandle.createWithSurface("));
        assertTrue(host.contains(
                "TaskDisplayAreaHandle.Parent.ROOT"));
        assertFalse(host.contains("TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER"));
        assertFalse(host.contains("setLayer("));
        assertFalse(host.contains("mSurfaceOrder"));
        assertFalse(host.contains("setSurfaceLayer"));
        final String planes = read(
                "src/main/java/io/github/mekhontsev/magicdesk/"
                        + "ShellFullscreenTaskPlanes.java");
        assertTrue(planes.contains("mSurfaceOrder.applyLayers(assignments)"));
        assertTrue(planes.contains("mSurfaceOrder.setVisible"));
        assertFalse(planes.contains("android.view.SurfaceControl"));
        assertTrue(host.contains("setFocusable"));
        assertFalse(host.contains("reorder(transaction, mArea.token()"));
        assertFalse(host.contains("setFocusable(transaction, mArea.token()"));
        assertFalse(host.contains("void raise("));
        assertTrue(host.contains("requireTrustedOverlay && !mTrustedOverlay"));
        assertTrue(host.contains("surfaceInput().trustOwnedOverlay("));
        assertTrue(host.contains("mTrustedOverlay = false"));
        assertTrue(styles.contains("<style name=\"DesktopChromeTheme\""));
        assertTrue(styles.contains(
                "<item name=\"android:windowIsTranslucent\">true</item>"));
    }

    @Test
    public void chromePrioritySurvivesFrameworkLayerReassignment()
            throws IOException {
        final String host = read(
                "src/main/java/io/github/mekhontsev/magicdesk/"
                        + "ShellDesktopChromeHost.java");

        // WindowConfiguration.isAlwaysOnTop() ignores this flag in fullscreen.
        // The root-level area must own effective priority, not just its task.
        assertTrue(host.contains("WINDOWING_MODE_MULTI_WINDOW = 6"));
        assertTrue(host.contains(
                "transaction, mArea.token(), WINDOWING_MODE_MULTI_WINDOW"));
        assertTrue(host.contains(
                "setAlwaysOnTop(transaction, mArea.token(), true)"));
        assertTrue(host.contains(
                "setIgnoreOrientationRequest(transaction, mArea.token(), true)"));
        assertTrue(host.contains(
                "transaction, taskToken, WINDOWING_MODE_MULTI_WINDOW"));
        assertTrue(host.contains(
                "setAlwaysOnTop(transaction, taskToken, true)"));
        assertTrue(host.contains("setFocusable(transaction, taskToken, false)"));
        assertTrue(host.contains("HiddenTaskApi.getTaskToken(task), focusable"));
        final String activity = read(
                "src/main/java/io/github/mekhontsev/magicdesk/DesktopChromeActivity.java");
        assertTrue(activity.contains("FLAG_NOT_FOCUSABLE"));
        assertTrue(activity.contains("FLAG_NOT_TOUCHABLE"));
        assertTrue(host.contains("setBounds(transaction, taskToken, new Rect())"));
        assertFalse(host.contains("WINDOWING_MODE_FREEFORM"));
    }

    @Test
    public void rootOwnershipKeepsStandardChromeLaunchAndPanelFocus() throws IOException {
        final String host = read(
                "src/main/java/io/github/mekhontsev/magicdesk/ShellDesktopChromeHost.java");
        final String focus = RuntimeSourceFixture.methods("ShellDesktopChromeHost", "setFocusable");
        assertTrue(host.contains("BuildConfig.APPLICATION_ID,\n                    mArea.token());"));
        // The chrome task stays STANDARD. Only the separate phone HOME
        // placeholder occupies the area's HOME slot, hidden and non-focusable.
        final String configure = RuntimeSourceFixture.methods("ShellDesktopChromeHost", "configure");
        final String placeholder = RuntimeSourceFixture.methods("ShellDesktopChromeHost", "occupyHomeRoot");
        assertFalse(configure.contains("ACTIVITY_TYPE_HOME"));
        assertTrue(placeholder.contains("FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME"));
        assertTrue(placeholder.contains("windowing.setFocusable(transaction, rootToken, false)"));
        assertTrue(placeholder.contains("windowing.setHidden(transaction, rootToken, true)"));
        assertTrue(focus.contains("HiddenTaskApi.getTaskToken(task), focusable"));
        // Releasing focus re-asserts only the chrome task's own top position
        // inside its area, so Android recomputes the focused application.
        // Acquiring focus never reorders.
        assertEquals(1, focus.split("reorder\\(", -1).length - 1);
        assertTrue(focus.matches("(?s).*if \\(!focusable\\) \\{[^}]*"
                + "windowing\\.reorder\\(\\s*transaction, HiddenTaskApi\\.getTaskToken\\(task\\), true\\);\\s*}.*"));
        assertFalse(focus.contains("requireRootTaskToken"));
    }

    @Test
    public void emptyChromeBaseDoesNotObscureOtherApplicationsInput() throws IOException {
        final String activity = read(
                "src/main/java/io/github/mekhontsev/magicdesk/DesktopChromeActivity.java");
        assertTrue(activity.contains("baseParams = getWindow().getAttributes()"));
        assertTrue(activity.contains("baseParams.alpha = 0f"));
        assertTrue(activity.contains("getWindow().setAttributes(baseParams)"));
        assertTrue(activity.contains("WindowManager.LayoutParams.TYPE_APPLICATION_PANEL"));
    }

    @Test
    public void panelLifecycleOwnsHostFocusIncludingDialogs() throws IOException {
        final String controller = read(
                "src/main/java/io/github/mekhontsev/magicdesk/"
                        + "DesktopPanelWindowController.java");
        assertTrue(controller.contains("new DesktopPanelFocusGate("));
        assertTrue(controller.contains("mVisibleRequested && mVisibleFocusable"));
        assertTrue(controller.contains("mChildRequested && mChildFocusable"));
        assertTrue(controller.contains("|| mDialogFactory != null"));
        assertTrue(controller.contains("if (!updateHostFocus())"));
        assertTrue(controller.contains("mFocusGate.reset()"));
    }

    @Test
    public void windowOperationsDoNotAppendChromeOnlyCommits() throws IOException {
        final String coordinator = read(
                "src/main/java/io/github/mekhontsev/magicdesk/"
                        + "ShellDesktopWorkspaceCoordinator.java");
        final String observer = read(
                "src/main/java/io/github/mekhontsev/magicdesk/ShellTaskObserver.java");
        final String surfaces = read(
                "src/main/java/io/github/mekhontsev/magicdesk/"
                        + "ShellDesktopSurfaceOrder.java");

        assertFalse(coordinator.contains("mSurfaceOrder"));
        assertFalse(observer.contains("mSurfaceOrder.complete("));
        assertFalse(surfaces.contains("void restore()"));
        assertFalse(surfaces.contains("mChrome"));
        assertFalse(surfaces.contains("Integer.MAX_VALUE"));
    }

    private static String read(final String path) throws IOException {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }
}
