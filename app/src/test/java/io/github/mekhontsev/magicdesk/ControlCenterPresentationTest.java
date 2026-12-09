package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

public final class ControlCenterPresentationTest {
    @Test
    public void compactPanelUsesContentHeightAboveTaskbar() throws Exception {
        verifyPlacement("""
                f.toggle();
                check(f.mPage == Page.MAIN && f.renders == 1, "the Control Center button did not open the main page");
                check(f.mActivity.panels.left == 1532 && f.mActivity.panels.top == 588,
                        "panel not anchored above taskbar");
                check(f.mActivity.panels.width == 380 && f.mActivity.panels.height == 420,
                        "panel expanded into a full-height sidebar");
                f.mActivity.panels.requested = true;
                f.toggle();
                check(f.mActivity.hidden == 1 && f.renders == 1, "toggle rebuilt an open page");
                f.open(Page.WIFI);
                check(f.mActivity.hidden == 1 && f.renders == 2 && f.mPage == Page.WIFI && f.wifiLoads == 1,
                        "a restored page was not shown");
                f.toggle();
                check(f.mActivity.hidden == 2 && f.renders == 2 && f.mPage == Page.WIFI,
                        "the Control Center button did not close Control Center from a detail page");
                """);
    }

    @Test
    public void devicesAreWatchedOnlyWhileTheBluetoothPageIsAttached() throws Exception {
        // Registering the device callbacks reports the current devices at once, which reloads the
        // list and relayouts the panel; the watch therefore follows attachment, not each show.
        final String create = RuntimeSourceFixture.methods("ControlCenterController", "createPanel");
        assertFalse(create.contains("mAnchor"));
        assertTrue(create.contains("watchDevices(mPage == Page.BLUETOOTH)"));
        assertTrue(create.contains("watchDevices(false)"));
        verifyPlacement("""
                View bluetooth = new View(1700, 1016, 40, 64);
                f.toggleFromTray(Page.BLUETOOTH, bluetooth);
                check(!f.watching && f.bluetoothLoads == 1, "a panel watched devices before its window attached");
                f.mActivity.panels.requested = true;
                f.mPanel.attached = true;
                f.mPanel.contentHeight = 900;
                f.place();
                check(f.mActivity.panels.left == 1550 && f.mActivity.panels.top == 108,
                        "a grown tray panel left its icon");
                f.show(Page.MAIN);
                check(!f.watching, "the main page kept watching devices");
                f.show(Page.BLUETOOTH);
                check(f.watching && f.bluetoothLoads == 2, "a shown panel did not watch devices on the Bluetooth page");
                """);
    }

    @Test
    public void controlCenterOpensCenteredOnItsButtonAndDetailPagesStayThere() throws Exception {
        verifyPlacement("""
                f.mActivity.controlCenter = new View(1500, 1016, 40, 64);
                f.toggle();
                check(f.mPage == Page.MAIN && f.mActivity.panels.left == 1330 && f.mActivity.panels.top == 588,
                        "Control Center was not centered on its button above the taskbar");
                f.mActivity.panels.requested = true;
                f.show(Page.WIFI);
                check(f.mPage == Page.WIFI && !f.mTrayPanel && f.mActivity.panels.left == 1330,
                        "a detail page left the Control Center button");
                f.mActivity.controlCenter = new View(1880, 1016, 40, 64);
                f.show(Page.MAIN);
                check(f.mActivity.panels.left == 1532, "Control Center crossed the end of the panel area");
                """);
    }

    @Test
    public void trayIconsOpenTheirOwnPageCenteredOnTheIcon() throws Exception {
        verifyPlacement("""
                View wifi = new View(1700, 1016, 40, 64), bluetooth = new View(1660, 1016, 40, 64);
                f.toggleFromTray(Page.WIFI, wifi);
                check(f.mPage == Page.WIFI && f.mTrayPanel && f.renders == 1 && f.wifiLoads == 1,
                        "a tray icon did not open its own page");
                check(f.mActivity.panels.width == 340 && f.mActivity.panels.height == 420,
                        "a tray panel did not use the tray width");
                check(f.mActivity.panels.left == 1550 && f.mActivity.panels.top == 588,
                        "a tray panel was not centered on its icon above the taskbar");
                check(f.mActivity.panels.title == Page.WIFI.ordinal() + 10, "a tray panel kept the Control Center title");
                f.mActivity.panels.requested = true;
                check(f.isTrayPanelVisible(Page.WIFI) && !f.isTrayPanelVisible(Page.BLUETOOTH), "tray panel state was lost");
                f.toggleFromTray(Page.BLUETOOTH, bluetooth);
                check(f.mActivity.hidden == 0 && f.mPage == Page.BLUETOOTH && f.renders == 2 && f.bluetoothLoads == 1,
                        "another tray icon did not replace the open tray panel");
                check(f.mActivity.panels.left == 1510, "the replacing panel stayed at the previous icon");
                f.toggleFromTray(Page.BLUETOOTH, bluetooth);
                check(f.mActivity.hidden == 1 && f.renders == 2, "the same tray icon did not close its page");
                f.toggleFromTray(Page.VOLUME, bluetooth);
                f.toggle();
                check(f.mPage == Page.MAIN && !f.mTrayPanel && f.mAnchor == null && f.renders == 4 && f.mActivity.hidden == 1,
                        "Control Center did not replace a tray panel");
                check(f.mActivity.panels.width == 380 && f.mActivity.panels.left == 1532,
                        "Control Center opened at the tray icon");
                f.toggle();
                check(f.mActivity.hidden == 2, "the Control Center button did not close the main page");
                f.toggleFromTray(Page.MAIN, wifi);
                check(f.mPage == Page.MAIN && !f.mTrayPanel && f.mAnchor == null, "the main page became a tray panel");
                """);
    }

    @Test
    public void relaunchReopensOnlyThePageShownWhenItWasRequested() throws Exception {
        verifyPlacement("""
                f.open(Page.WIFI);
                f.mActivity.panels.requested = true;
                f.retainPageForRelaunch();
                // The relaunch unmaps the taskbar, which closes the panel before state is saved.
                f.mActivity.panels.requested = false;
                check(f.pageToRestore() == Page.WIFI, "a density relaunch lost the shown page");
                f.open(Page.MAIN);
                f.mActivity.panels.requested = false;
                check(f.pageToRestore() == null, "a page shown again left a stale relaunch page");
                f.retainPageForRelaunch();
                check(f.pageToRestore() == null, "a closed Control Center was reopened by a relaunch");
                """);
    }

    @Test
    public void densityControlsRetainTheControlCenterOnlyForAChange() throws Exception {
        final String density = RuntimeSourceFixture.methods("DesktopShellActivity",
                "applyDensity", "applyRecommendedDensity", "resetDensity");
        assertTrue(density.contains("retainControlCenterAcrossDensityChange(dpi);\n        mDisplayDensityController.apply(dpi)"));
        assertTrue(density.contains("retainControlCenterAcrossDensityChange(getRecommendedDesktopDpi());\n        mDisplayDensityController.applyRecommended()"));
        assertTrue(density.contains("retainControlCenterAcrossDensityChange(DesktopPreferences.SYSTEM_DESKTOP_DPI);\n        mDisplayDensityController.reset()"));
        final String retain = RuntimeSourceFixture.methods("DesktopShellActivity", "retainControlCenterAcrossDensityChange");
        assertTrue(retain.contains("dpi != getResources().getConfiguration().densityDpi"));
        assertTrue(retain.contains("getPreferredDesktopDpi() != DesktopPreferences.SYSTEM_DESKTOP_DPI"));
        assertTrue(retain.contains("mControlCenter.retainPageForRelaunch()"));
        assertTrue(RuntimeSourceFixture.methods("ControlCenterController", "toggleControl")
                .contains("if (control == SystemControls.Control.DARK_MODE) retainPageForRelaunch();"));
    }

    @Test
    public void shortNarrowScreenConstrainsScrollableContent() throws Exception {
        verifyPlacement("""
                f.mActivity.width = 300; f.mActivity.height = 420;
                f.mActivity.left = 20; f.mActivity.top = 30;
                f.mPanel.contentHeight = 900;
                f.toggle();
                check(f.mActivity.panels.width == 284 && f.mActivity.panels.height == 340,
                        "oversized controls escaped available space");
                check(f.mActivity.panels.left == 28 && f.mActivity.panels.top == 38,
                        "viewport origin or margins were lost");
                """);
    }

    @Test
    public void measurementUsesDisplayDensity() throws Exception {
        verifyPlacement("""
                f.mUi.density = 3;
                f.mActivity.width = 1122; f.mActivity.height = 2200; f.mActivity.bar = 192;
                f.mPanel.contentHeight = 3000;
                f.toggle();
                check(f.mActivity.panels.width == 1074 && f.mActivity.panels.height == 1960,
                        "density was ignored while sizing controls");
                check(f.mActivity.panels.left == 24 && f.mActivity.panels.top == 24,
                        "scaled margins are incorrect");
                """);
    }

    @Test
    public void controlCenterEntryPointsAndOwnership() throws Exception {
        final String panel = source("ControlCenterController");
        assertTrue(panel.contains("R.string.control_center_title"));
        assertTrue(panel.contains("mActivity.openSettings()"));
        assertTrue(panel.contains("mUi.popupSurface()"));
        assertFalse(panel.contains("new Handler"));
        assertFalse(panel.contains("registerReceiver"));
        assertFalse(panel.contains("ShellAccess.set") || panel.contains("ShellAccess.read"));
        final String taskbar = source("TaskbarController");
        // Each tray indicator opens its own page beside it; Control Center has its own button.
        for (final String item : new String[] {"network WIFI", "volume VOLUME", "signal CELLULAR", "bluetooth BLUETOOTH"}) {
            final String[] parts = item.split(" ");
            assertTrue(taskbar.contains("\"taskbar." + parts[0] + "\", ControlCenterController.Page." + parts[1] + ")"));
        }
        assertTrue(taskbar.contains("button.setOnClickListener(view -> mActivity.toggleTrayPanel(page, view))"));
        assertTrue(taskbar.contains(
                "mBatteryStatus.setOnClickListener(view -> mActivity.toggleTrayPanel(ControlCenterController.Page.BATTERY, view))"));
        assertFalse(taskbar.contains("mActivity::toggleSystemPanel"));
        assertTrue(source("TaskbarTrayController").contains("mActivity.toggleSystemPanel()"));
        assertFalse(source("DesktopShellActivity").contains("showControlCenter"));
        assertFalse(taskbar.contains("ic_quick_controls"));
        assertFalse(source("TaskbarStatusIndicators").contains("registerReceiver"));
        final String audio = source("DesktopAudioPanelController");
        assertTrue(audio.contains("invokeDesktopAction(\"sound-settings\")"));
        assertTrue(audio.contains("R.string.audio_sound_settings"));
    }

    @Test
    public void desktopToolsCloseOnlyTheirDesktopAndLeaveGlobalExitToControlPanel() throws Exception {
        final String power = RuntimeSourceFixture.methods("DesktopControlsController", "powerActions");
        assertTrue(power.contains("mActivity::closeDesktop"));
        assertFalse(power.contains("R.string.action_exit"));
        assertTrue(RuntimeSourceFixture.methods("SettingsActivity", "openControlPanel")
                .contains("PhoneControlPanelLauncher.open(this)"));
        assertFalse(source("DesktopShellActivity").contains("exitMagicDesk"));
        assertFalse(source("DesktopShellActivity").contains("mSessionController.exit()"));
        final String controlPanel = source("PhoneControlPanelController");
        assertTrue(controlPanel.contains("R.string.confirm_exit_magicdesk"));
        assertTrue(controlPanel.contains("mActions.exitMagicDesk()"));
    }

    @Test
    public void phonePanelKeepsActionsInPlaceAndUsesExistingHandlers() throws Exception {
        final String render = RuntimeSourceFixture.methods("PhoneControlPanelController", "render");
        assertTrue(render.contains("mLocalApps.setVisibility(state.displays.length > 0 ? View.GONE : View.VISIBLE)"));
        assertFalse(render.contains("mCreateDisplay.setVisibility"));
        assertFalse(render.contains("mConnectWirelessDisplay.setVisibility"));
        assertFalse(render.contains("removeView"));
        assertTrue(render.contains("mDisplayTable.render(state.displays, state.desktopDisplays"));
        final String create = RuntimeSourceFixture.methods("PhoneControlPanelController", "createView");
        RuntimeSourceFixture.assertOrder(create, "addDesktopActions(content)", "addSystemActions(content)");
        final String controller = source("PhoneControlPanelController");
        assertTrue(controller.contains("mActions.openSettings()"));
        assertTrue(source("DisplayTableView").contains("mActions.closeDesktop(display)"));
        assertTrue(controller.contains("mActions.exitMagicDesk()"));
        assertFalse(controller.contains("mActions.openApplications()"));
        assertTrue(source("DisplayTableView").contains("mActions.openApplications(display)"));
        assertTrue(source("DisplayTableView").contains("mActions.controlDisplay(display)"));
        assertTrue(controller.contains("mActions.releaseInput()"));
    }

    @Test
    public void phoneWirelessActionSharesTheGlobalActionsGrid() throws Exception {
        final String header = RuntimeSourceFixture.methods("PhoneControlPanelController", "createHeader");
        assertFalse(header.contains("mConnectWirelessDisplay"));
        final String desktop = RuntimeSourceFixture.methods("PhoneControlPanelController", "addDesktopActions");
        assertTrue(desktop.contains("mActions.openWirelessSettings()"));
        assertTrue(desktop.contains("addGridAction(sessionActions, mReleaseInput)"));
        assertTrue(desktop.contains("addGridAction(sessionActions, mConnectWirelessDisplay)"));
        assertFalse(desktop.contains("parent.addView(mConnectWirelessDisplay"));
        assertFalse(desktop.contains("parent.addView(mCloseDesktop"));
        final String render = RuntimeSourceFixture.methods("PhoneControlPanelController", "render");
        assertTrue(render.contains("busy = state.sessionOperationInProgress || state.displayOperation"));
        assertTrue(render.contains("mConnectWirelessDisplay.setEnabled(state.wirelessConnectionUiAvailable && !busy)"));
        assertFalse(render.contains("!state.desktopSessionActive"));
        assertFalse(source("PhoneControlPanelController").contains("wirelessDisplayConnected"));
    }

    @Test
    public void x11SessionSelectionLeavesOpeningToExplicitActions() throws Exception {
        final String selection = RuntimeSourceFixture.methods("GraphicalSessionsActivity", "chooseSession");
        assertTrue(selection.contains("select(items.get(which))"));
        assertFalse(selection.contains("openWindow("));
        final String controls = RuntimeSourceFixture.methods("GraphicalSessionsActivity", "createSessionControls")
                .replaceAll("\\s+", "");
        assertTrue(controls.contains("R.string.x11_open_session,()->openWindow(0)"));
        assertTrue(controls.contains("R.string.graphics_windows,this::chooseWindow"));
        assertTrue(RuntimeSourceFixture.methods("GraphicalSessionsActivity", "chooseWindow")
                .contains("openWindow(windows.get(which).id())"));
    }

    @Test
    public void readyTerminalDoesNotExposeTransportImplementation() throws Exception {
        final String ready = RuntimeSourceFixture.methods("CommandConsoleActivity", "onReady");
        assertTrue(ready.contains("mTerminalStatus = \"\""));
        assertFalse(source("CommandConsoleActivity").contains("console_terminal_ready"));
    }

    private static String source(final String name) throws Exception {
        return Files.readString(Path.of(RuntimeSourceFixture.MAIN + name + ".java"));
    }

    private static void verifyPlacement(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class Rect {
                    int left, top, right, bottom;
                    Rect(int l, int t, int r, int b) { left=l; top=t; right=r; bottom=b; }
                    int width() { return right-left; }
                    int height() { return bottom-top; }
                }
                static class R { static class string {
                    static int control_center_title = 1, status_desktop_panel_unavailable = 2, control_wifi = 11,
                            control_bluetooth = 12, control_mobile_data = 13, control_volume = 14, control_battery = 15,
                            control_display_input = 16;
                } }
                enum Page { MAIN, WIFI, BLUETOOTH, CELLULAR, VOLUME, BATTERY, DISPLAY }
                static final int WIDTH_DP = 380, TRAY_WIDTH_DP = 340;
                static class Display { static int DEFAULT_DISPLAY = 0; }
                static class Controls {
                    Object snapshot() { return null; }
                    void setBrightnessDisplay(int display) { check(display == 0, "brightness left the built-in display"); }
                }
                static class View {
                    final int left, top, width, height;
                    View(int left, int top, int width, int height) {
                        this.left = left; this.top = top; this.width = width; this.height = height;
                    }
                    static class MeasureSpec {
                        static int EXACTLY = 1, AT_MOST = 2;
                        static int makeMeasureSpec(int size, int mode) { return size << 2 | mode; }
                    }
                }
                static class Panel {
                    int contentHeight = 420, height;
                    boolean attached;
                    boolean isAttachedToWindow() { return attached; }
                    void measure(int width, int limit) {
                        check((width & 3) == 1 && (limit & 3) == 2, "wrong measurement contract");
                        height = Math.min(contentHeight, limit >> 2);
                    }
                    int getMeasuredHeight() { return height; }
                }
                static class DesktopPanelWindowController {
                    final Activity activity;
                    DesktopPanelWindowController(Activity activity) { this.activity = activity; }
                    int left, top, width, height, title;
                    boolean requested;
                    boolean isRequested(Panel panel) { return requested; }
                    ShellPanelPlacement besideComponent(ShellComposition.Kind kind, int w, int h, boolean end, int inset, int gap) {
                        check(kind == ShellComposition.Kind.STATUS, "wrong native panel owner");
                        return new ShellPanelPlacement.BesideSurface("taskbar", ShellPanel.Edge.BOTTOM, w, h, end, inset, gap);
                    }
                    ShellPanelPlacement besideControl(ShellComposition.Kind kind, View control, int w, int h, int gap) {
                        check(kind == ShellComposition.Kind.STATUS, "wrong native panel owner");
                        if (control == null) return besideComponent(kind, w, h, true, gap, gap);
                        Rect area = activity.getDesktopPanelAreaBounds();
                        return new ShellPanelPlacement.BesideControl("taskbar", ShellPanel.Edge.BOTTOM,
                                new ShellBounds(area.left, area.bottom, area.right, area.bottom + activity.bar),
                                new ShellBounds(control.left, control.top, control.left + control.width,
                                        control.top + control.height), w, h, gap);
                    }
                    boolean show(Panel panel, ShellPanelPlacement placement, boolean focus, String title) {
                        Rect area = activity.getDesktopPanelAreaBounds();
                        ShellBounds bounds = new ShellBounds(area.left, area.top, area.right, area.bottom + activity.bar);
                        ShellLayout layout = new ShellLayout();
                        final var taskbar = new ShellSurface("taskbar", true, ShellSurface.Layer.TOP,
                                ShellSurface.Keyboard.NONE, new ShellSurface.Placement(ShellSurface.Reference.CONTENT,
                                ShellSurface.LEFT | ShellSurface.RIGHT | ShellSurface.BOTTOM, 0, activity.bar,
                                ShellSurface.Margins.NONE), ShellSurface.Margins.NONE, ShellSurface.Input.CONTENT,
                                List.of(ShellReservation.exclusive(ShellReservation.Edge.BOTTOM, activity.bar, true)));
                        layout.commit(bounds, bounds, List.of(taskbar));
                        layout.commit(bounds, bounds, List.of(taskbar, new ShellSurface("panel", true,
                                ShellSurface.Layer.OVERLAY, ShellSurface.Keyboard.NONE,
                                placement.resolve(layout.snapshot()), ShellSurface.Margins.NONE,
                                ShellSurface.Input.CONTENT, List.of())));
                        bounds = layout.snapshot().surfaces().get("panel").content();
                        left = bounds.left(); top = bounds.top(); width = bounds.width(); height = bounds.height();
                        this.title = activity.lastTitle;
                        check(!focus, "quick controls unexpectedly stole app focus");
                        return true;
                    }
                }
                static class Activity {
                    final DesktopPanelWindowController panels = new DesktopPanelWindowController(this);
                    int width = 1920, height = 1080, bar = 64, left, top, hidden;
                    View controlCenter;
                    DesktopPanelWindowController panels() { return panels; }
                    View controlCenterButton() { return controlCenter; }
                    void hideAllPanels() { hidden++; }
                    void captureInteractionStackForPanel() {}
                    Rect getDesktopPanelAreaBounds() {
                        return new Rect(left, top, left + width, top + height - bar);
                    }
                    int lastTitle;
                    String getString(int res) { lastTitle = res; return "label"; }
                    void setErrorStatus(String code, String message) { throw new AssertionError(message); }
                }
                static class Ui {
                    int density = 1;
                    int menuWidth(int width, int margin) { return Math.min(360 * density, Math.max(1, width - 2 * margin)); }
                }
                final Activity mActivity = new Activity();
                final Panel mPanel = new Panel();
                final Ui mUi = new Ui();
                final Controls mControls = new Controls();
                Page mPage, mRelaunchPage;
                boolean mTrayPanel;
                View mAnchor;
                Object mSnapshot;
                String mError;
                int renders, wifiLoads, bluetoothLoads;
                boolean watching;
                int dp(int value) { return value * mUi.density; }
                void render() { renders++; }
                void loadWifi(boolean scan) { wifiLoads++; }
                void loadBluetooth() { bluetoothLoads++; }
                void watchDevices(boolean watch) { watching = watch; }
                public static void verify() {
                    Fixture f = new Fixture();
                """ + scenario + "}\n" + RuntimeSourceFixture.methods("ControlCenterController", "isVisible", "pageToRestore",
                        "retainPageForRelaunch", "toggle", "open", "toggleFromTray", "isTrayPanelVisible", "present",
                        "show", "place", "pageTitle"),
                "ShellBounds", "ShellSurface", "ShellReservation", "ShellLayout", "ShellPanelPlacement",
                "ShellPanel", "ShellComposition", "ShellAppearance", "ShellControls", "UiColor", "ShellMotion", "ShellResources", "ShellDockEffect", "ShellWindowFrame");
    }
}
