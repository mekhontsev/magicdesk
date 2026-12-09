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
        RuntimeSourceFixture.assertOrder(release, "mTaskbarRevealController.release()", "mShellPresentation.close()");
        RuntimeSourceFixture.assertOrder(release, "mShellPresentation.close()", "mHomeSurfaceHost.close()");
        RuntimeSourceFixture.assertOrder(release, "mShellPresentation.close()", "mDesktopLayout.release()");
    }

    @Test
    public void manifestNeedsNoDisplayOverOtherAppsPermission()
            throws IOException {
        final String manifest = read("src/main/AndroidManifest.xml");

        assertFalse(manifest.contains("SYSTEM_ALERT_WINDOW"));
        assertFalse(manifest.contains("ACTION_MANAGE_OVERLAY_PERMISSION"));
    }

    @Test
    public void chromeHostIsShellProtectedPersistentInfrastructure() throws Exception {
        var activity = TestManifest.component("activity", ".DesktopChromeActivity");
        TestManifest.assertAttribute(activity, "exported", "true");
        TestManifest.assertAttribute(activity, "permission", "android.permission.MANAGE_ACTIVITY_TASKS");
        TestManifest.assertAttribute(activity, "excludeFromRecents", "true");
        TestManifest.assertAttribute(activity, "taskAffinity", "${applicationId}.desktop_chrome");
        final String manifest = read("src/main/AndroidManifest.xml");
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
        assertTrue(host.contains("DesktopChromeActivity.createIntent(displayId),\n                    mArea.token());"));
        assertFalse(host.contains("ACTIVITY_TYPE_HOME"));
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

    /**
     * A panel that is shown again while on screen, such as a list that finished loading or a
     * Control Center page change, keeps its window. Re-adding it flashed the panel, and owners
     * that start work on attachment re-showed it again in an endless loop.
     */
    @Test public void showingTheVisiblePanelAgainUpdatesItsWindowInPlace() throws Exception {
        RuntimeSourceFixture.verify("""
                @interface SuppressLint { String value(); }
                record ShellBounds(int left, int top, int right, int bottom) {
                    int width() { return right - left; }
                    int height() { return bottom - top; }
                }
                interface ShellPanelPlacement { }
                static final ShellPanelPlacement PLACEMENT = new ShellPanelPlacement() { };
                static class Binding { }
                static class Layout { Binding bind() { return new Binding(); } }
                static class Rect {
                    int left, top, right, bottom;
                    void set(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                    boolean contains(int x, int y) { return x >= left && x < right && y >= top && y < bottom; }
                }
                static class MotionEvent {
                    static final int ACTION_OUTSIDE = 4;
                    int getActionMasked() { return ACTION_OUTSIDE; }
                    float getRawX() { return 0; }
                    float getRawY() { return 0; }
                }
                static class OutsideTouch {
                    static boolean hasLocation(MotionEvent event) {
                        return event.getRawX() != 0 || event.getRawY() != 0;
                    }
                }
                static class View {
                    static final int VISIBLE = 0;
                    interface OnTouchListener { boolean onTouch(View view, MotionEvent event); }
                    int visibility = 8;
                    void setVisibility(int value) { visibility = value; }
                    void setOnTouchListener(OnTouchListener listener) { }
                }
                static class WindowManager { static class LayoutParams {
                    static final int FLAG_NOT_TOUCH_MODAL = 1, FLAG_WATCH_OUTSIDE_TOUCH = 2,
                            FLAG_LAYOUT_IN_SCREEN = 4, FLAG_LAYOUT_NO_LIMITS = 8, FLAG_NOT_FOCUSABLE = 16,
                            FLAG_ALT_FOCUSABLE_IM = 32, SOFT_INPUT_STATE_ALWAYS_HIDDEN = 3;
                    int x, y, width, height, flags, softInputMode;
                    CharSequence title;
                    void setTitle(CharSequence value) { title = value; }
                } }
                static class CompatibilityDiagnostics {
                    static void record(String code, String message, String detail, Throwable error) {
                        throw new AssertionError(message, error);
                    }
                }
                final Layout mLayout = new Layout();
                final Object mWindowManager = new Object();
                final Rect mBounds = new Rect(), mChildBounds = new Rect();
                boolean mReleased, mVisibleRequested, mVisibleAdded, mVisibleFocusable;
                View mVisiblePanel;
                WindowManager.LayoutParams mVisibleParams;
                Binding mPanelLayout;
                ShellPanelPlacement mPanelPlacement;
                String mVisibleTitle = "";
                int mDisplayId;
                ShellBounds next;
                int added, removed, updates, shown, closedChildren, closedTransients, closedDialogs;
                ShellBounds place(Binding binding, ShellPanelPlacement placement, boolean focusable) {
                    check(binding == mPanelLayout && placement == PLACEMENT, "the panel was placed in another scope");
                    return next;
                }
                WindowManager.LayoutParams createParams(int width, int height, int flags, int left, int top,
                        String title) {
                    WindowManager.LayoutParams params = new WindowManager.LayoutParams();
                    params.width = width; params.height = height; params.flags = flags;
                    params.x = left; params.y = top; params.setTitle(title);
                    return params;
                }
                void hideAll(boolean preservePanelVisibility) {
                    if (mVisibleAdded) removed++;
                    mVisibleAdded = false; mVisibleRequested = false; mVisiblePanel = null;
                    mVisibleParams = null; mPanelLayout = null;
                }
                void hideAll() { hideAll(false); }
                void hideChild(boolean restoreOwnerFocus) { closedChildren++; }
                void hideTransient() { closedTransients++; }
                void dismissDialog() { closedDialogs++; }
                boolean ensureHostAndAttach() { added++; mVisibleAdded = true; return true; }
                void clearVisibleRequest(boolean notifyHidden) { throw new AssertionError("attach failed"); }
                void notifyPanelVisibilityChanged(View panel, boolean visible) { }
                boolean isRequested(View panel) { return panel != null && panel == mVisiblePanel && mVisibleRequested; }
                boolean interactionOwnerContains(int x, int y) { return false; }
                void updateWindow(View view, WindowManager.LayoutParams params) {
                    check(view == mVisiblePanel && params == mVisibleParams, "another window was updated");
                    updates++;
                }
                void recordPanelState(boolean visible, String title, Rect bounds) {
                    check(visible && title.equals(mVisibleTitle) && bounds == mBounds, "wrong panel state");
                    shown++;
                }
                public static void verify() {
                    Fixture f = new Fixture();
                    View panel = new View(), other = new View();
                    f.next = new ShellBounds(10, 120, 110, 220);
                    check(f.show(panel, PLACEMENT, false, "Wi-Fi") && f.added == 1, "the first show added no window");
                    Binding scope = f.mPanelLayout;
                    // The content grew: the same window moves and resizes.
                    f.next = new ShellBounds(10, 20, 110, 220);
                    check(f.show(panel, PLACEMENT, false, "Wi-Fi"), "a relayout failed");
                    check(f.added == 1 && f.removed == 0 && f.updates == 1 && f.shown == 1,
                            "a relayout re-added the panel window");
                    check(f.mPanelLayout == scope && f.mVisibleParams.y == 20 && f.mVisibleParams.height == 200
                            && f.mBounds.top == 20, "the window kept its old geometry");
                    check(f.closedChildren == 1 && f.closedTransients == 1 && f.closedDialogs == 2,
                            "a new presentation kept the previous one's child, transient or dialog");
                    // Nothing changed: nothing to apply.
                    f.show(panel, PLACEMENT, false, "Wi-Fi");
                    check(f.updates == 1 && f.shown == 1, "an unchanged panel updated its window");
                    // A new title alone still reaches the window.
                    f.show(panel, PLACEMENT, false, "Bluetooth");
                    check(f.updates == 2 && "Bluetooth".equals(f.mVisibleParams.title)
                            && "Bluetooth".equals(f.mVisibleTitle), "a new title did not reach the window");
                    // Other input flags, or another panel, replace the window.
                    f.show(panel, PLACEMENT, true, "Bluetooth");
                    check(f.removed == 1 && f.added == 2 && f.mVisibleFocusable, "a focus change kept the window");
                    f.show(panel, PLACEMENT, true, false, "Bluetooth");
                    check(f.removed == 2 && f.added == 3, "an input-method change kept the window");
                    f.show(other, PLACEMENT, true, false, "Menu");
                    check(f.removed == 3 && f.added == 4 && f.mVisiblePanel == other, "another panel reused the window");
                }
                """ + RuntimeSourceFixture.methods("DesktopPanelWindowController",
                        "show", "showsInPlace", "updateVisiblePanel", "updateGeometry", "safeTitle"));
    }

    private static String read(final String path) throws IOException {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }
}
