package io.github.mekhontsev.magicdesk;

import android.app.ActivityOptions;
import android.content.Intent;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.hardware.input.InputManager;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.text.TextUtils;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.widget.GridLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.EnumMap;

import io.github.mekhontsev.magicdesk.UiAppearance.Corner;

/**
 * Desktop Control Center: switches, sliders and one page per tray indicator. All state and
 * operations come from {@link SystemControls}; this class only presents them. A control the
 * runtime cannot change directly opens Android's own settings for it instead of failing silently.
 *
 * <p>A tray icon opens its own page as a standalone panel centered on that icon; the Control
 * Center button and shortcut open the main page beside that button, whose detail pages lead back
 * to it.
 */
final class ControlCenterController implements SystemControls.Listener {
    enum Page { MAIN, WIFI, BLUETOOTH, CELLULAR, VOLUME, BATTERY, DISPLAY }

    private static final int WIDTH_DP = 380;
    private static final int TRAY_WIDTH_DP = 340;
    /** Lists show this many devices before the rest collapse. */
    private static final int VISIBLE_DEVICES = 5;
    private Page mRelaunchPage;
    /** The page was opened from a tray icon: no way back to the main page. */
    private boolean mTrayPanel;
    private View mAnchor;
    /** Collapsible sections the user opened or closed, by key, for this Desktop. */
    private final java.util.HashMap<String, Boolean> mExpanded = new java.util.HashMap<>();

    private final DesktopShellActivity mActivity;
    private final DesktopUiFactory mUi;
    private final SystemControls mControls;
    private final EnumMap<SystemControls.Control, Tile> mTiles = new EnumMap<>(SystemControls.Control.class);
    private LinearLayout mPanel;
    private LinearLayout mContent;
    private Page mPage = Page.MAIN;
    private SystemControls.Snapshot mSnapshot;
    private boolean mSubscribed;
    private boolean mShortcutsReady;
    private SeekBar mVolume;
    private SeekBar mBrightness;
    private ImageButton mMute;
    private TextView mBatterySummary;
    private TextView mStatusLine;
    private LinearLayout mList;
    private String mError;
    private boolean mDeviceWatch;

    /** Bluetooth audio and input devices announce connection changes without a permission. */
    private final AudioDeviceCallback mAudioDevices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] devices) { onDevicesChanged(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] devices) { onDevicesChanged(); }
    };
    private final InputManager.InputDeviceListener mInputDevices =
            new InputManager.InputDeviceListener() {
                @Override public void onInputDeviceAdded(int id) { onDevicesChanged(); }
                @Override public void onInputDeviceRemoved(int id) { onDevicesChanged(); }
                @Override public void onInputDeviceChanged(int id) { }
            };

    private final class Tile {
        final LinearLayout root;
        final ImageView icon;
        final TextView title;
        final TextView subtitle;
        Tile(LinearLayout root, ImageView icon, TextView title, TextView subtitle) {
            this.root = root; this.icon = icon; this.title = title; this.subtitle = subtitle;
        }
    }

    ControlCenterController(DesktopShellActivity activity, DesktopUiFactory ui) {
        mActivity = activity;
        mUi = ui;
        mControls = SystemControls.get(activity);
    }

    LinearLayout createPanel() {
        final LinearLayout panel = new LinearLayout(mActivity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14), dp(12), dp(14), dp(12));
        panel.setBackground(mUi.popupSurface());
        panel.setVisibility(View.GONE);
        panel.setClickable(true);
        panel.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                mActivity.setQuickControlsVisible(true);
                subscribe(true);
                // Devices are watched only while the Bluetooth page is on screen.
                watchDevices(mPage == Page.BLUETOOTH);
            }
            @Override public void onViewDetachedFromWindow(View view) {
                mActivity.setQuickControlsVisible(false);
                subscribe(false);
                watchDevices(false);
            }
        });
        mPanel = panel;
        return panel;
    }

    void setShortcutsReady(boolean ready) {
        mShortcutsReady = ready;
        if (mStatusLine != null) renderStatusLine();
    }

    boolean isVisible() {
        final DesktopPanelWindowController panels = mActivity.panels();
        return panels != null && mPanel != null && panels.isRequested(mPanel);
    }

    /** The page to reopen after the Desktop is recreated, or null. */
    Page pageToRestore() {
        return isVisible() ? mPage : mRelaunchPage;
    }

    /**
     * A theme or density change relaunches the Desktop and briefly unmaps the taskbar, which
     * closes this panel before its state is saved; the relaunch reopens the page shown now.
     */
    void retainPageForRelaunch() {
        mRelaunchPage = isVisible() ? mPage : null;
    }

    /**
     * The Control Center button and the keyboard shortcut open the main page, and close Control
     * Center from the main page or a detail page reached from it. A tray panel gives way to it.
     */
    void toggle() {
        if (isVisible() && !mTrayPanel) {
            mActivity.hideAllPanels();
            return;
        }
        open(Page.MAIN);
    }

    /** Opens a page, such as the one shown before the Desktop was recreated. */
    void open(Page page) {
        present(page, false, null);
    }

    /**
     * A tray icon shows its page beside {@code anchor}; the same icon closes it again, and
     * another icon replaces it.
     */
    void toggleFromTray(Page page, View anchor) {
        if (isVisible() && mTrayPanel && mPage == page && mAnchor == anchor) {
            mActivity.hideAllPanels();
            return;
        }
        present(page, true, anchor);
    }

    boolean isTrayPanelVisible(Page page) {
        return isVisible() && mTrayPanel && mPage == page;
    }

    private void present(Page page, boolean trayPanel, View anchor) {
        final DesktopPanelWindowController panels = mActivity.panels();
        if (panels == null || mPanel == null) return;
        if (!panels.isRequested(mPanel)) mActivity.captureInteractionStackForPanel();
        mControls.setBrightnessDisplay(Display.DEFAULT_DISPLAY);
        mError = null;
        mTrayPanel = trayPanel && page != Page.MAIN;
        mAnchor = mTrayPanel ? anchor : null;
        show(page);
    }

    /**
     * Rotation and brightness belong to the built-in screen. The phone Desktop and simulated
     * displays present there even though their workspace is a separate display.
     */
    private boolean presentedOnBuiltInScreen() {
        final DesktopDisplayOutput output = mActivity.getDesktopOutput();
        if (output == null) return mActivity.getCurrentDisplayId() == Display.DEFAULT_DISPLAY;
        return output.kind == DesktopDisplayOutput.Kind.BUILT_IN || output.kind == DesktopDisplayOutput.Kind.SIMULATED;
    }

    private void subscribe(boolean subscribed) {
        if (subscribed == mSubscribed) return;
        mSubscribed = subscribed;
        if (subscribed) mControls.addListener(this);
        else mControls.removeListener(this);
    }

    private void show(Page page) {
        mRelaunchPage = null;
        mPage = page;
        mSnapshot = mControls.snapshot();
        render();
        if (!place()) {
            mActivity.setErrorStatus("PANEL-001", mActivity.getString(R.string.status_desktop_panel_unavailable));
        }
        if (page == Page.WIFI) loadWifi(true);
        // A new window starts watching when it attaches; a shown one changes page in place.
        watchDevices(page == Page.BLUETOOTH && mPanel.isAttachedToWindow());
        if (page == Page.BLUETOOTH) loadBluetooth();
    }

    private void watchDevices(boolean watch) {
        if (watch == mDeviceWatch) return;
        mDeviceWatch = watch;
        final var audio = mActivity.getSystemService(AudioManager.class);
        final var input = mActivity.getSystemService(InputManager.class);
        if (watch) {
            if (audio != null) audio.registerAudioDeviceCallback(mAudioDevices, null);
            if (input != null) input.registerInputDeviceListener(mInputDevices, null);
        } else {
            if (audio != null) audio.unregisterAudioDeviceCallback(mAudioDevices);
            if (input != null) input.unregisterInputDeviceListener(mInputDevices);
        }
    }

    private void onDevicesChanged() {
        if (mPage == Page.BLUETOOTH && isVisible()) loadBluetooth();
    }

    /** Re-shows the current page so the window follows the content height. */
    private void relayout() {
        if (isVisible()) show(mPage);
    }

    @Override public void onSystemControlsChanged(SystemControls.Snapshot snapshot) {
        final SystemControls.Snapshot previous = mSnapshot;
        mSnapshot = snapshot;
        if (!isVisible()) return;
        if (mPage == Page.MAIN) {
            updateMain();
        } else if (previous != null && mPage == Page.WIFI && previous.wifiEnabled() != snapshot.wifiEnabled()) {
            show(Page.WIFI);
        } else if (previous != null && mPage == Page.BLUETOOTH && previous.bluetoothOn() != snapshot.bluetoothOn()) {
            show(Page.BLUETOOTH);
        } else if (mPage == Page.CELLULAR || mPage == Page.BATTERY) {
            render();
        }
    }

    // ---- Rendering ----

    private void render() {
        mPanel.removeAllViews();
        mTiles.clear();
        mVolume = null;
        mBrightness = null;
        mMute = null;
        mBatterySummary = null;
        mStatusLine = null;
        mList = null;
        mContent = new LinearLayout(mActivity);
        mContent.setOrientation(LinearLayout.VERTICAL);
        switch (mPage) {
            case MAIN -> renderMain();
            case WIFI -> renderWifi();
            case BLUETOOTH -> renderBluetooth();
            case CELLULAR -> renderCellular();
            case VOLUME -> renderVolume();
            case BATTERY -> renderBattery();
            case DISPLAY -> renderDisplay();
        }
        if (mError != null) {
            final TextView error = text(mError, 13, UiColor.DANGER);
            error.setPadding(0, dp(8), 0, 0);
            mContent.addView(error);
        }
        final ScrollView scroll = new ScrollView(mActivity);
        scroll.setFillViewport(false);
        scroll.addView(mContent, new ScrollView.LayoutParams(-1, -2));
        mPanel.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));
    }

    private void renderMain() {
        final LinearLayout header = row();
        final TextView title = text(mActivity.getString(R.string.control_center_title), 16, UiColor.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setAccessibilityHeading(true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        final ImageButton settings = mUi.menuIconButton(R.drawable.ic_settings, R.string.action_settings);
        settings.setOnClickListener(view -> mActivity.openSettings());
        header.addView(settings, new LinearLayout.LayoutParams(dp(40), dp(40)));
        mActivity.registerAutomationUiElement(settings, "control_center.settings", "button",
                mActivity.getString(R.string.action_settings));
        mPanel.addView(header);
        mStatusLine = text("", 12, UiColor.MUTED);
        mPanel.addView(mStatusLine);
        renderStatusLine();

        final GridLayout grid = new GridLayout(mActivity);
        grid.setColumnCount(2);
        grid.setUseDefaultMargins(false);
        addTile(grid, SystemControls.Control.WIFI, R.drawable.ic_network_wifi, R.string.control_wifi, Page.WIFI);
        addTile(grid, SystemControls.Control.BLUETOOTH, R.drawable.ic_bluetooth, R.string.control_bluetooth, Page.BLUETOOTH);
        if (mControls.access(SystemControls.Control.MOBILE_DATA) != SystemControls.Access.UNAVAILABLE) {
            addTile(grid, SystemControls.Control.MOBILE_DATA, R.drawable.ic_network_cellular, R.string.control_mobile_data,
                    Page.CELLULAR);
        }
        addTile(grid, SystemControls.Control.DO_NOT_DISTURB, R.drawable.ic_do_not_disturb, R.string.control_dnd, null);
        addTile(grid, SystemControls.Control.AIRPLANE, R.drawable.ic_airplane, R.string.control_airplane, null);
        if (mControls.access(SystemControls.Control.FLASHLIGHT) != SystemControls.Access.UNAVAILABLE) {
            addTile(grid, SystemControls.Control.FLASHLIGHT, R.drawable.ic_flashlight, R.string.control_flashlight, null);
        }
        if (presentedOnBuiltInScreen()) {
            addTile(grid, SystemControls.Control.AUTO_ROTATE, R.drawable.ic_auto_rotate, R.string.control_auto_rotate, null);
        }
        addTile(grid, SystemControls.Control.DARK_MODE, R.drawable.ic_dark_mode, R.string.control_dark_mode, null);
        addTile(grid, SystemControls.Control.BATTERY_SAVER, R.drawable.ic_battery_saver, R.string.control_battery_saver, null);
        mContent.addView(grid, new LinearLayout.LayoutParams(-1, -2));

        // Volume
        final LinearLayout volume = row();
        volume.setPadding(0, dp(8), 0, 0);
        mMute = mUi.menuIconButton(R.drawable.ic_volume, R.string.audio_mute);
        mMute.setOnClickListener(view -> mControls.toggleMute());
        volume.addView(mMute, new LinearLayout.LayoutParams(dp(40), dp(40)));
        mVolume = slider(R.string.audio_volume);
        mVolume.setOnSeekBarChangeListener(new SliderListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) mControls.setVolume(progress);
            }
        });
        volume.addView(mVolume, new LinearLayout.LayoutParams(0, dp(40), 1));
        volume.addView(chevron(Page.VOLUME, "control_center.volume_page"), new LinearLayout.LayoutParams(dp(36), dp(40)));
        mContent.addView(volume);
        mActivity.registerAutomationUiElement(mMute, "control_center.mute", "button", mActivity.getString(R.string.audio_mute));
        mActivity.registerAutomationUiElement(mVolume, "control_center.volume", "slider", mActivity.getString(R.string.audio_volume));

        // Brightness
        final LinearLayout brightness = row();
        final ImageView sun = icon(R.drawable.ic_brightness);
        brightness.addView(sun, new LinearLayout.LayoutParams(dp(40), dp(40)));
        if (mControls.access(SystemControls.Control.BRIGHTNESS) == SystemControls.Access.DIRECT) {
            mBrightness = slider(R.string.control_brightness);
            mBrightness.setMax(1000);
            mBrightness.setOnSeekBarChangeListener(new SliderListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    if (fromUser) mControls.setBrightness(progress / 1000f, ControlCenterController.this::report);
                }
            });
            brightness.addView(mBrightness, new LinearLayout.LayoutParams(0, dp(40), 1));
            mActivity.registerAutomationUiElement(mBrightness, "control_center.brightness", "slider",
                    mActivity.getString(R.string.control_brightness));
        } else {
            final TextView allow = link(mActivity.getString(R.string.control_brightness_allow),
                    () -> openSystemSettings(SystemControls.Control.BRIGHTNESS));
            brightness.addView(allow, new LinearLayout.LayoutParams(0, dp(40), 1));
            mActivity.registerAutomationUiElement(allow, "control_center.brightness_allow", "button",
                    mActivity.getString(R.string.control_brightness_allow));
        }
        mContent.addView(brightness);
        if (!presentedOnBuiltInScreen()) {
            final TextView note = text(mActivity.getString(R.string.control_brightness_builtin), 11, UiColor.MUTED);
            note.setPadding(dp(40), 0, 0, 0);
            mContent.addView(note);
        }

        // Footer: battery, display and input, lock
        final LinearLayout footer = row();
        footer.setPadding(0, dp(8), 0, 0);
        mBatterySummary = link("", () -> show(Page.BATTERY));
        mBatterySummary.setCompoundDrawablePadding(dp(6));
        footer.addView(mBatterySummary, new LinearLayout.LayoutParams(0, dp(40), 1));
        mActivity.registerAutomationUiElement(mBatterySummary, "control_center.battery", "button",
                mActivity.getString(R.string.control_battery));
        final ImageButton display = mUi.menuIconButton(R.drawable.ic_display, R.string.control_display_input);
        display.setOnClickListener(view -> show(Page.DISPLAY));
        footer.addView(display, new LinearLayout.LayoutParams(dp(40), dp(40)));
        mActivity.registerAutomationUiElement(display, "control_center.display", "button",
                mActivity.getString(R.string.control_display_input));
        final ImageButton lock = mUi.menuIconButton(R.drawable.ic_lock, R.string.action_lock_device);
        lock.setEnabled(ShellAccess.isReady());
        lock.setOnClickListener(view -> {
            mActivity.hideAllPanels();
            DesktopOperations.lockDevice();
        });
        footer.addView(lock, new LinearLayout.LayoutParams(dp(40), dp(40)));
        mActivity.registerAutomationUiElement(lock, "control_center.lock", "button",
                mActivity.getString(R.string.action_lock_device));
        if (mActivity.hostsPhoneDesktop()) {
            // Another display's Desktop has no Android screen behind it to return to.
            final ImageButton android = mUi.menuIconButton(R.drawable.ic_exit, R.string.action_return_to_android);
            android.setOnClickListener(view -> mActivity.returnToAndroid());
            footer.addView(android, new LinearLayout.LayoutParams(dp(40), dp(40)));
            mActivity.registerAutomationUiElement(android, "control_center.return_to_android", "button",
                    mActivity.getString(R.string.action_return_to_android));
        }
        mContent.addView(footer);
        updateMain();
    }

    private void renderStatusLine() {
        if (mStatusLine == null) return;
        final boolean privileged = mControls.privileged();
        mStatusLine.setText(privileged
                ? mActivity.getString(mShortcutsReady ? R.string.control_center_full : R.string.control_center_full_no_shortcuts)
                : mActivity.getString(R.string.control_center_limited));
        UiAppearance.text(mStatusLine, privileged ? UiColor.MUTED : UiColor.ATTENTION);
    }

    private void addTile(GridLayout grid, SystemControls.Control control, int iconRes, int titleRes, Page page) {
        final LinearLayout tile = new LinearLayout(mActivity);
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setPadding(dp(10), dp(6), dp(4), dp(6));
        tile.setBackground(mUi.interactiveRounded(UiColor.SURFACE_HIGH, mUi.corner(Corner.MEDIUM), UiColor.TRANSPARENT));
        tile.setClickable(true);
        tile.setFocusable(true);
        final ImageView icon = icon(iconRes);
        tile.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        final LinearLayout labels = new LinearLayout(mActivity);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(8), 0, 0, 0);
        final TextView title = text(mActivity.getString(titleRes), 13, UiColor.TEXT);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        final TextView subtitle = text("", 11, UiColor.MUTED);
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(title);
        labels.addView(subtitle);
        tile.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        tile.setOnClickListener(view -> toggleControl(control));
        if (page != null) {
            final ImageButton more = chevron(page, "control_center." + automationName(control) + "_page");
            tile.addView(more, new LinearLayout.LayoutParams(dp(30), dp(36)));
        }
        final GridLayout.LayoutParams params = new GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f));
        params.width = 0;
        params.height = dp(56);
        params.setMargins(dp(3), dp(3), dp(3), dp(3));
        grid.addView(tile, params);
        mTiles.put(control, new Tile(tile, icon, title, subtitle));
        mActivity.registerAutomationUiElement(tile, "control_center." + automationName(control), "switch",
                mActivity.getString(titleRes));
    }

    private void updateMain() {
        final SystemControls.Snapshot state = mSnapshot;
        if (state == null) return;
        for (var entry : mTiles.entrySet()) {
            final SystemControls.Control control = entry.getKey();
            final Tile tile = entry.getValue();
            final boolean on = state.isOn(control);
            tile.root.setBackground(mUi.interactiveRounded(on ? UiColor.ACCENT_CONTAINER : UiColor.SURFACE_HIGH,
                    mUi.corner(Corner.MEDIUM), UiColor.TRANSPARENT));
            final UiColor content = on ? UiColor.ON_ACCENT_CONTAINER : UiColor.TEXT;
            UiAppearance.image(tile.icon, content);
            UiAppearance.text(tile.title, content);
            UiAppearance.text(tile.subtitle, on ? UiColor.ON_ACCENT_CONTAINER : UiColor.MUTED);
            tile.subtitle.setText(subtitle(control, state));
            tile.root.setSelected(on);
            tile.root.setContentDescription(mActivity.getString(tileTitle(control)) + ", " + subtitle(control, state));
            mActivity.registerAutomationUiElement(tile.root, "control_center." + automationName(control), "switch",
                    mActivity.getString(tileTitle(control)) + ": " + (on ? "on" : "off"));
        }
        if (mVolume != null && !mVolume.isPressed()) {
            mVolume.setMax(state.volumeMaximum());
            mVolume.setProgress(state.volume());
        }
        if (mMute != null) {
            UiAppearance.icon(mMute, state.muted() ? R.drawable.ic_volume_off : R.drawable.ic_volume, UiColor.TEXT);
            final String action = mActivity.getString(state.muted() ? R.string.audio_unmute : R.string.audio_mute);
            mMute.setContentDescription(action);
            mMute.setTooltipText(action);
        }
        if (mBrightness != null) {
            mBrightness.setEnabled(state.brightnessKnown());
            if (!mBrightness.isPressed()) mBrightness.setProgress(Math.round(state.brightness() * 1000));
        }
        if (mBatterySummary != null) {
            mBatterySummary.setText(batteryText(state));
            final var drawable = UiAppearance.symbol(mActivity, R.drawable.ic_battery, UiColor.TEXT);
            drawable.setBounds(0, 0, dp(20), dp(20));
            mBatterySummary.setCompoundDrawablesRelative(drawable, null, null, null);
        }
        renderStatusLine();
    }

    private String subtitle(SystemControls.Control control, SystemControls.Snapshot state) {
        final boolean on = state.isOn(control);
        final String onOff = mActivity.getString(on ? R.string.control_state_on : R.string.control_state_off);
        return switch (control) {
            case WIFI -> !on ? onOff : state.wifiSsid() != null ? state.wifiSsid()
                    : mActivity.getString(state.network() == SystemControls.Network.WIFI
                            ? R.string.control_connected : R.string.control_not_connected);
            case MOBILE_DATA -> state.mobileData() == null ? mActivity.getString(R.string.state_unavailable)
                    : on && state.operator() != null ? state.operator() : onOff;
            case BATTERY_SAVER -> state.plugged() && !on ? mActivity.getString(R.string.control_charging) : onOff;
            default -> onOff;
        };
    }

    private int tileTitle(SystemControls.Control control) {
        return switch (control) {
            case WIFI -> R.string.control_wifi;
            case BLUETOOTH -> R.string.control_bluetooth;
            case MOBILE_DATA -> R.string.control_mobile_data;
            case AIRPLANE -> R.string.control_airplane;
            case DO_NOT_DISTURB -> R.string.control_dnd;
            case FLASHLIGHT -> R.string.control_flashlight;
            case AUTO_ROTATE -> R.string.control_auto_rotate;
            case DARK_MODE -> R.string.control_dark_mode;
            case BATTERY_SAVER -> R.string.control_battery_saver;
            case BRIGHTNESS -> R.string.control_brightness;
        };
    }

    private static String automationName(SystemControls.Control control) {
        return control.name().toLowerCase(java.util.Locale.ROOT);
    }

    /** Turns a switch over, or opens its Android settings when MagicDesk cannot change it. */
    void toggleControl(SystemControls.Control control) {
        if (mControls.access(control) != SystemControls.Access.DIRECT) {
            openSystemSettings(control);
            return;
        }
        // A closed panel keeps no subscription, so its last snapshot can be stale.
        final SystemControls.Snapshot state = isVisible() && mSnapshot != null ? mSnapshot : mControls.snapshot();
        if (control == SystemControls.Control.DARK_MODE) retainPageForRelaunch();
        else mRelaunchPage = null;
        mControls.set(control, !state.isOn(control), error -> {
            if (error != null) mRelaunchPage = null;
            report(error);
        });
    }

    private void report(String error) {
        final boolean changed = !java.util.Objects.equals(mError, error);
        mError = error;
        if (changed && isVisible()) relayout();
        // A tray menu changes switches while no panel shows them.
        else if (error != null && !isVisible()) android.widget.Toast.makeText(mActivity, error, android.widget.Toast.LENGTH_LONG).show();
    }

    void openSystemSettings(SystemControls.Control control) {
        mActivity.hideAllPanels();
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(mActivity.getCurrentDisplayId());
        try {
            mActivity.startActivity(SystemControls.settingsIntent(control), options.toBundle());
        } catch (RuntimeException error) {
            mActivity.setErrorStatus("CONTROLS-001", mActivity.getString(R.string.control_center_settings_failed),
                    "control=" + control, error);
        }
    }

    // ---- Pages ----

    private void pageHeader(int titleRes, SystemControls.Control control) {
        final LinearLayout header = row();
        if (mTrayPanel) {
            header.setMinimumHeight(dp(40));
            header.setPadding(dp(4), 0, 0, 0);
        } else {
            final ImageButton back = mUi.menuIconButton(R.drawable.ic_chevron_left, R.string.action_back);
            back.setOnClickListener(view -> { mError = null; show(Page.MAIN); });
            header.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));
            mActivity.registerAutomationUiElement(back, "control_center.back", "button", mActivity.getString(R.string.action_back));
        }
        final TextView title = text(mActivity.getString(titleRes), 16, UiColor.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setAccessibilityHeading(true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (control != null && mControls.access(control) != SystemControls.Access.UNAVAILABLE) {
            final android.widget.Switch toggle = new android.widget.Switch(mActivity);
            UiAppearance.component(toggle, ShellControls.Role.SWITCH);
            toggle.setChecked(mSnapshot != null && mSnapshot.isOn(control));
            toggle.setContentDescription(mActivity.getString(titleRes));
            toggle.setOnClickListener(view -> toggleControl(control));
            header.addView(toggle, new LinearLayout.LayoutParams(-2, -2));
            mActivity.registerAutomationUiElement(toggle, "control_center.page_switch", "switch", mActivity.getString(titleRes));
        }
        mPanel.addView(header);
    }

    private void footerLink(int textRes, SystemControls.Control control) {
        final TextView link = link(mActivity.getString(textRes), () -> openSystemSettings(control));
        link.setPadding(0, dp(8), 0, 0);
        mContent.addView(link, new LinearLayout.LayoutParams(-1, dp(44)));
        mActivity.registerAutomationUiElement(link, "control_center.system_settings", "button", mActivity.getString(textRes));
    }

    private void renderWifi() {
        pageHeader(R.string.control_wifi, SystemControls.Control.WIFI);
        mList = new LinearLayout(mActivity);
        mList.setOrientation(LinearLayout.VERTICAL);
        mContent.addView(mList);
        if (mSnapshot != null && !mSnapshot.wifiEnabled()) {
            mList.addView(text(mActivity.getString(R.string.control_wifi_off), 13, UiColor.MUTED));
        } else if (!mControls.privileged()) {
            mList.addView(text(mActivity.getString(R.string.control_list_needs_access), 13, UiColor.MUTED));
        } else {
            mList.addView(text(mActivity.getString(R.string.control_searching), 13, UiColor.MUTED));
        }
        footerLink(R.string.control_wifi_settings, SystemControls.Control.WIFI);
    }

    private void loadWifi(boolean scan) {
        if (mSnapshot == null || !mSnapshot.wifiEnabled() || !mControls.privileged()) return;
        mControls.wifiNetworks(scan, networks -> {
            if (mPage != Page.WIFI || mList == null) return;
            mList.removeAllViews();
            if (networks.isEmpty()) mList.addView(text(mActivity.getString(R.string.control_no_networks), 13, UiColor.MUTED));
            // Known networks stay in view; the rest collapse while a known one is listed.
            final java.util.List<SystemControlsContract.WifiNetwork> other = new java.util.ArrayList<>();
            for (var network : networks) {
                if (network.connected() || network.saved()) addWifiRow(mList, network);
                else other.add(network);
            }
            if (!other.isEmpty()) {
                final LinearLayout section = section("wifi.other", R.string.control_other_networks, other.size(),
                        other.size() == networks.size());
                for (var network : other) addWifiRow(section, network);
            }
            relayoutKeepingContent();
        }, this::report);
    }

    /**
     * Adds a collapsible group to the current list and returns the container for its rows.
     * The user's choice outlasts list refreshes; {@code expanded} is the initial state.
     */
    private LinearLayout section(String key, int titleRes, int count, boolean expanded) {
        final LinearLayout rows = new LinearLayout(mActivity);
        rows.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout header = row();
        header.setPadding(dp(4), 0, dp(8), 0);
        header.setMinimumHeight(dp(36));
        header.setBackground(mUi.interactiveRounded(UiColor.TRANSPARENT, mUi.corner(Corner.SMALL), UiColor.TRANSPARENT));
        header.setClickable(true);
        header.setFocusable(true);
        final ImageView arrow = new ImageView(mActivity);
        arrow.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        header.addView(arrow, new LinearLayout.LayoutParams(dp(22), dp(22)));
        final String title = mActivity.getString(titleRes);
        final TextView label = text(title, 13, UiColor.MUTED);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setPadding(dp(8), 0, 0, 0);
        header.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(text(Integer.toString(count), 12, UiColor.MUTED));
        final Runnable render = () -> {
            final boolean open = mExpanded.getOrDefault(key, expanded);
            rows.setVisibility(open ? View.VISIBLE : View.GONE);
            UiAppearance.icon(arrow, open ? R.drawable.ic_arrow_down : R.drawable.ic_chevron_right, UiColor.MUTED);
            header.setContentDescription(title + ", " + count);
            header.setStateDescription(mActivity.getString(open ? R.string.control_expanded : R.string.control_collapsed));
            mActivity.registerAutomationUiElement(header, "control_center.section." + key, "button",
                    title + ": " + (open ? "expanded" : "collapsed"));
        };
        header.setOnClickListener(view -> {
            mExpanded.put(key, !mExpanded.getOrDefault(key, expanded));
            render.run();
            relayoutKeepingContent();
        });
        render.run();
        mList.addView(header, new LinearLayout.LayoutParams(-1, -2));
        mList.addView(rows, new LinearLayout.LayoutParams(-1, -2));
        return rows;
    }

    private void addWifiRow(LinearLayout list, SystemControlsContract.WifiNetwork network) {
        final String detail = network.connected() ? mActivity.getString(R.string.control_connected)
                : network.saved() ? mActivity.getString(R.string.control_saved)
                : mActivity.getString(network.secure() ? R.string.control_secured : R.string.control_open);
        final LinearLayout row = listRow(wifiIcon(network.level()), network.ssid(), detail,
                network.connected());
        row.setOnClickListener(view -> {
            if (network.connected()) return;
            if (network.saved()) {
                mError = null;
                mControls.connectWifi(network.networkId(), error -> {
                    report(error);
                    if (error == null) loadWifi(false);
                });
            } else {
                openSystemSettings(SystemControls.Control.WIFI);
            }
        });
        list.addView(row);
        mActivity.registerAutomationUiElement(row, "control_center.wifi." + network.ssid(), "button", network.ssid());
    }

    private void renderBluetooth() {
        pageHeader(R.string.control_bluetooth, SystemControls.Control.BLUETOOTH);
        mList = new LinearLayout(mActivity);
        mList.setOrientation(LinearLayout.VERTICAL);
        mContent.addView(mList);
        if (mSnapshot != null && !mSnapshot.bluetoothOn()) {
            mList.addView(text(mActivity.getString(R.string.control_bluetooth_off), 13, UiColor.MUTED));
        } else if (!mControls.privileged()) {
            mList.addView(text(mActivity.getString(R.string.control_list_needs_access), 13, UiColor.MUTED));
        } else {
            mList.addView(text(mActivity.getString(R.string.control_searching), 13, UiColor.MUTED));
        }
        footerLink(R.string.control_bluetooth_settings, SystemControls.Control.BLUETOOTH);
    }

    private void loadBluetooth() {
        if (mSnapshot == null || !mSnapshot.bluetoothOn() || !mControls.privileged()) return;
        mControls.bluetoothDevices(devices -> {
            if (mPage != Page.BLUETOOTH || mList == null) return;
            mList.removeAllViews();
            if (devices.isEmpty()) mList.addView(text(mActivity.getString(R.string.control_no_devices), 13, UiColor.MUTED));
            // Connected devices lead; a long list keeps the rest in a collapsed group.
            final java.util.List<SystemControlsContract.BluetoothDeviceEntry> ordered = new java.util.ArrayList<>(devices);
            ordered.sort(java.util.Comparator.comparing(device -> !device.connected()));
            final int shown = ordered.size() > VISIBLE_DEVICES ? VISIBLE_DEVICES - 1 : ordered.size();
            for (int i = 0; i < shown; i++) addBluetoothRow(mList, ordered.get(i));
            if (shown < ordered.size()) {
                final LinearLayout section = section("bluetooth.more", R.string.control_more_devices,
                        ordered.size() - shown, false);
                for (int i = shown; i < ordered.size(); i++) addBluetoothRow(section, ordered.get(i));
            }
            relayoutKeepingContent();
        }, this::report);
    }

    private void addBluetoothRow(LinearLayout list, SystemControlsContract.BluetoothDeviceEntry device) {
        final LinearLayout row = listRow(R.drawable.ic_bluetooth, device.name(),
                mActivity.getString(device.connected() ? R.string.control_connected : R.string.control_paired),
                device.connected());
        row.setOnClickListener(view -> {
            mError = null;
            final TextView detail = row.findViewWithTag("detail");
            if (detail != null) detail.setText(device.connected() ? R.string.control_disconnecting : R.string.control_connecting);
            mControls.setBluetoothDeviceConnected(device.address(), !device.connected(), error -> {
                report(error);
                if (mPage == Page.BLUETOOTH) loadBluetooth();
            });
        });
        list.addView(row);
        mActivity.registerAutomationUiElement(row, "control_center.bluetooth." + device.address(), "button", device.name());
    }

    private void renderCellular() {
        pageHeader(R.string.control_mobile_data, SystemControls.Control.MOBILE_DATA);
        final SystemControls.Snapshot state = mSnapshot;
        if (state != null) {
            infoRow(R.string.control_operator, state.operator() == null
                    ? mActivity.getString(R.string.state_unavailable) : state.operator());
            infoRow(R.string.control_signal, mActivity.getString(
                    TaskbarStatusIndicators.signalDescription(state.signalMeasured(), state.signalLevel()), state.signalLevel()));
            infoRow(R.string.control_mobile_data, state.mobileData() == null
                    ? mActivity.getString(R.string.state_unavailable)
                    : mActivity.getString(state.mobileData() ? R.string.control_state_on : R.string.control_state_off));
        }
        footerLink(R.string.control_network_settings, SystemControls.Control.MOBILE_DATA);
    }

    private void renderVolume() {
        pageHeader(R.string.control_volume, null);
        mActivity.populateAudioControls(mContent, dp(8));
    }

    private void renderBattery() {
        pageHeader(R.string.control_battery, SystemControls.Control.BATTERY_SAVER);
        final SystemControls.Snapshot state = mSnapshot;
        if (state != null) {
            infoRow(R.string.control_battery_level, state.batteryPercent() < 0
                    ? mActivity.getString(R.string.state_unavailable) : state.batteryPercent() + "%");
            infoRow(R.string.control_battery_state, mActivity.getString(state.charging()
                    ? R.string.battery_state_charging : state.plugged() ? R.string.control_plugged
                    : R.string.battery_state_discharging));
            if (!Float.isNaN(state.batteryTemperature())) {
                infoRow(R.string.control_battery_temperature,
                        String.format(java.util.Locale.getDefault(), "%.1f °C", state.batteryTemperature()));
            }
            infoRow(R.string.control_battery_saver, mActivity.getString(state.batterySaver() ? R.string.control_state_on : R.string.control_state_off));
            if (state.plugged() && !state.batterySaver()) {
                mContent.addView(text(mActivity.getString(R.string.control_saver_charging), 12, UiColor.MUTED));
            }
        }
        final TextView usage = link(mActivity.getString(R.string.control_battery_usage), this::openBatteryUsage);
        mContent.addView(usage, new LinearLayout.LayoutParams(-1, dp(44)));
        mActivity.registerAutomationUiElement(usage, "control_center.battery_usage", "button",
                mActivity.getString(R.string.control_battery_usage));
    }

    void openBatteryUsage() {
        mActivity.hideAllPanels();
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(mActivity.getCurrentDisplayId());
        try {
            mActivity.startActivity(new Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options.toBundle());
        } catch (RuntimeException error) {
            mActivity.setErrorStatus("CONTROLS-001", mActivity.getString(R.string.control_center_settings_failed),
                    "control=battery_usage", error);
        }
    }

    private void renderDisplay() {
        pageHeader(R.string.control_display_input, null);
        mActivity.populateDisplayControls(mContent, dp(8));
    }

    // ---- Small views ----

    /** Lists load after the window is shown; only height changes need a new placement. */
    private void relayoutKeepingContent() {
        if (isVisible()) place();
    }

    /**
     * Sizes the panel to its content within the panel area. Control Center opens centered on its
     * button and a tray panel on its icon; while that control is not on screen, the panel opens
     * at the end of the status component.
     */
    private boolean place() {
        final DesktopPanelWindowController panels = mActivity.panels();
        final Rect area = mActivity.getDesktopPanelAreaBounds();
        final int width = Math.min(dp(mTrayPanel ? TRAY_WIDTH_DP : WIDTH_DP), Math.max(dp(280), area.width() - dp(16)));
        final int maxHeight = Math.max(1, area.height() - dp(16));
        mPanel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
        final int height = Math.min(maxHeight, mPanel.getMeasuredHeight());
        final View control = mTrayPanel ? mAnchor : mActivity.controlCenterButton();
        final ShellPanelPlacement placement = panels.besideControl(ShellComposition.Kind.STATUS, control,
                width, height, dp(8));
        return panels.show(mPanel, placement, false, mActivity.getString(mTrayPanel ? pageTitle(mPage)
                : R.string.control_center_title));
    }

    private static int pageTitle(Page page) {
        return switch (page) {
            case MAIN -> R.string.control_center_title;
            case WIFI -> R.string.control_wifi;
            case BLUETOOTH -> R.string.control_bluetooth;
            case CELLULAR -> R.string.control_mobile_data;
            case VOLUME -> R.string.control_volume;
            case BATTERY -> R.string.control_battery;
            case DISPLAY -> R.string.control_display_input;
        };
    }

    private LinearLayout listRow(int iconRes, String title, String detail, boolean active) {
        final LinearLayout row = row();
        row.setPadding(dp(8), dp(4), dp(8), dp(4));
        row.setMinimumHeight(dp(48));
        row.setBackground(mUi.interactiveRounded(active ? UiColor.ACCENT_CONTAINER : UiColor.TRANSPARENT,
                mUi.corner(Corner.SMALL), UiColor.TRANSPARENT));
        row.setClickable(true);
        row.setFocusable(true);
        final ImageView icon = icon(iconRes);
        if (active) UiAppearance.image(icon, UiColor.ON_ACCENT_CONTAINER);
        row.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        final LinearLayout labels = new LinearLayout(mActivity);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(10), 0, 0, 0);
        final TextView name = text(title, 14, active ? UiColor.ON_ACCENT_CONTAINER : UiColor.TEXT);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        final TextView state = text(detail, 11, active ? UiColor.ON_ACCENT_CONTAINER : UiColor.MUTED);
        state.setTag("detail");
        labels.addView(name);
        labels.addView(state);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        row.setContentDescription(title + ", " + detail);
        return row;
    }

    private void infoRow(int labelRes, String value) {
        final LinearLayout row = row();
        row.setMinimumHeight(dp(36));
        row.addView(text(mActivity.getString(labelRes), 13, UiColor.MUTED), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(text(value, 13, UiColor.TEXT));
        mContent.addView(row);
    }

    private ImageButton chevron(Page page, String automationId) {
        final ImageButton button = mUi.menuIconButton(R.drawable.ic_chevron_right, R.string.control_more);
        button.setOnClickListener(view -> { mError = null; show(page); });
        mActivity.registerAutomationUiElement(button, automationId, "button", mActivity.getString(R.string.control_more));
        return button;
    }

    private SeekBar slider(int descriptionRes) {
        final SeekBar bar = new SeekBar(mActivity);
        UiAppearance.progress(bar, UiColor.ACCENT);
        bar.setSplitTrack(false);
        bar.setContentDescription(mActivity.getString(descriptionRes));
        return bar;
    }

    private abstract static class SliderListener implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar bar) { }
        @Override public void onStopTrackingTouch(SeekBar bar) { }
    }

    private LinearLayout row() {
        final LinearLayout row = new LinearLayout(mActivity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    /** Wi-Fi arcs for Android's 0-4 levels. */
    static int wifiIcon(int level) {
        return switch (Math.max(0, Math.min(4, level))) {
            case 0 -> R.drawable.ic_wifi_zero;
            case 1 -> R.drawable.ic_wifi_low;
            case 2, 3 -> R.drawable.ic_wifi_high;
            default -> R.drawable.ic_network_wifi;
        };
    }

    private ImageView icon(int resource) {
        final ImageView view = new ImageView(mActivity);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        UiAppearance.icon(view, resource, UiColor.TEXT);
        return view;
    }

    private TextView text(String value, int sizeSp, UiColor color) {
        final TextView view = new TextView(mActivity);
        view.setText(value);
        view.setTextSize(sizeSp);
        UiAppearance.text(view, color);
        return view;
    }

    private TextView link(String value, Runnable action) {
        final TextView view = text(value, 13, UiColor.ACCENT);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(dp(6), 0, dp(6), 0);
        view.setBackground(mUi.flatButtonBackground(mUi.corner(Corner.SMALL)));
        view.setClickable(true);
        view.setFocusable(true);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private String batteryText(SystemControls.Snapshot state) {
        if (state.batteryPercent() < 0) return mActivity.getString(R.string.battery_status_unknown);
        return mActivity.getString(state.charging() ? R.string.control_battery_charging_summary
                : R.string.control_battery_summary, state.batteryPercent());
    }

    private int dp(int value) {
        return mUi.dp(value);
    }
}
