package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.PopupMenu;
import android.widget.Switch;
import android.widget.TextView;

final class SettingsView {
    interface Actions {
        void configureAppearance();
        void configureLanguage();
        void setTaskbarAutoHide(boolean enabled);

        void setKeepDesktopAwake(boolean enabled);
        void setKeepScreenOn(boolean enabled);
        void setPhoneFullscreenByDefault(boolean enabled);
        void setRequestHomeRole(boolean enabled);
        void registerHomeLauncher(boolean enabled);
        void chooseHomeApp();
        void chooseHomeDestination();

        void setDisableAdaptiveBrightness(boolean enabled);

        void setOpenTouchpadAutomatically(boolean enabled);
        void setStartDesktopOnExternalDisplay(boolean enabled);
        void addPhoneDesktopShortcut();
        void addPhoneDesktopTile();
        void setKeyboardOnAppDisplay(boolean enabled);
        void setPointerCrossesDisplays(boolean enabled);
        void setRetainShortcutFilter(boolean enabled);
        void configureDisplayArrangement();

        void setCompatibilityOption(DesktopCompatibilityPolicy.Option option, boolean enabled);
        void setProjectionDesktopOption(boolean enabled);
        void setWindowGeometry(boolean enabled);

        void resetCompatibilityDefaults();

        void setSystemDesktopMode(boolean enabled);
        void setChildProcessRestrictionsDisabled(boolean disabled);

        void setOpenFilesWithSingleClick(boolean enabled);

        void setMcpEnabled(boolean enabled);
        void setRunCommandEnabled(boolean enabled);

        void configureMcpAccess(boolean network);

        void copyMcpConnection();

        void regenerateMcpToken();

        void setMcpNetworkEnabled(boolean enabled);

        void configureMcpNetwork();

        void copyMcpNetworkConnection();

        void regenerateMcpNetworkToken();


        void configureIntegrationPackage(IntegrationPackage integration);

        void configureShellBackend();

        void configureMaximumAccess();
        void setTermuxEnabled(boolean enabled);
        void setDesktopEnabled(boolean enabled);

        void configureConsoleFontSize();
        void setConsoleVolumeBlackScreen(boolean enabled);
        void configureGraphicsRenderer();
        void setShrootVenus(boolean enabled);

        void openDeviceSetup();

        void openControlPanel();

        void openWirelessSettings();

        void showKeyboardShortcuts();

        void openApplicationSettings();

        void openDiagnostics();

        void showAbout();
    }

    private static final int CONTENT_MAX_WIDTH_DP = 540;

    private final Activity mActivity;
    private final DesktopUiFactory mUi;
    private final Actions mActions;
    private Switch mTaskbarAutoHide;
    private Switch mKeepDesktopAwake;
    private Switch mKeepScreenOn;
    private Switch mPhoneFullscreenByDefault;
    private Switch mRequestHomeRole;
    private Switch mHomeLauncher;
    private View mHomePicker;
    private View mHomeDestinationRow;
    private TextView mHomeDestination;
    private Switch mDisableAdaptiveBrightness;
    private Switch mOpenTouchpadAutomatically;
    private Switch mStartDesktopOnExternalDisplay;
    private View mPhoneDesktopShortcut;
    private View mPhoneDesktopTile;
    private Switch mKeyboardOnAppDisplay;
    private Switch mPointerCrossesDisplays;
    private Switch mRetainShortcutFilter;
    private Switch mWaylandTouch;
    private final java.util.EnumMap<DesktopCompatibilityPolicy.Option, Switch> mCompatibility =
            new java.util.EnumMap<>(DesktopCompatibilityPolicy.Option.class);
    private Switch mOpenFilesWithSingleClick;
    private Switch mSystemDesktopMode;
    private Switch mChildProcessRestrictions;
    private TextView mChildProcessStatus;
    private Switch mProjectionDesktopOption;
    private Switch mWindowGeometry;
    private TextView mWindowGeometryStatus;
    private final PlatformProjectionDriver.DesktopOption mProjectionOption =
            PlatformDrivers.current().projection().desktopOption();
    private TextView mSystemDesktopModeStatus;
    private TextView mDesktopSettingsStatus;
    private boolean mDesktopSettingsAvailable;
    private View mResetCompatibilityDefaults;
    private Switch mMcpEnabled;
    private Switch mRunCommandEnabled;
    private TextView mMcpStatus;
    private Switch mMcpNetworkEnabled;
    private TextView mMcpNetworkStatus;
    private boolean mRendering;
    private final java.util.EnumMap<IntegrationPackage, TextView> mIntegrationPackages =
            new java.util.EnumMap<>(IntegrationPackage.class);
    private TextView mConsoleFontSize;
    private Switch mConsoleVolumeBlackScreen;
    private TextView mGraphicsRenderer;
    private android.widget.Switch mShrootVenus;
    private TextView mShellBackend;
    private TextView mMaximumAccess;
    private TextView mLimitsStatus;
    private Switch mTermuxEnabled;
    private Switch mDesktopEnabled;
    private View mShellBackendAction;
    private final java.util.Map<Integer, View> mSections = new java.util.LinkedHashMap<>();
    private ScrollView mScroll;

    SettingsView(final Activity activity, final Actions actions) {
        mActivity = activity;
        mUi = new DesktopUiFactory(activity);
        mActions = actions;
    }

    View create() {
        final LinearLayout page = UiToolLayout.page(mActivity, UiColor.PANEL, true);

        final LinearLayout content = new LinearLayout(mActivity);
        content.setOrientation(LinearLayout.VERTICAL);
        page.addView(centered(createHeader()), new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        addAction(content, R.drawable.ic_quick_controls, R.string.appearance_title, mActions::configureAppearance);
        addAction(content, R.drawable.ic_keyboard, R.string.settings_language, mActions::configureLanguage);
        addSection(content, R.string.settings_section_desktop);
        mDesktopSettingsStatus = addNotice(content, R.string.capability_access_required);
        mRequestHomeRole = addSwitch(content, R.string.settings_request_home_role);
        mRequestHomeRole.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setRequestHomeRole(checked);
        });
        mTaskbarAutoHide = addSwitch(
                content, R.string.settings_taskbar_auto_hide);
        mTaskbarAutoHide.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) {
                mActions.setTaskbarAutoHide(checked);
            }
        });
        mOpenFilesWithSingleClick = addSwitch(
                content, R.string.settings_open_files_single_click);
        mOpenFilesWithSingleClick.setOnCheckedChangeListener(
                (button, checked) -> {
                    if (!mRendering) {
                        mActions.setOpenFilesWithSingleClick(checked);
                    }
                });
        mPhoneFullscreenByDefault = addSwitch(content, R.string.settings_phone_fullscreen_default);
        mPhoneFullscreenByDefault.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setPhoneFullscreenByDefault(checked);
        });
        addAction(
                content,
                R.drawable.ic_quick_controls,
                R.string.app_presentation_profiles_title,
                mActions::openApplicationSettings);

        addSection(content, R.string.settings_section_console);
        mConsoleFontSize = new TextView(mActivity);
        UiAppearance.text(mConsoleFontSize, UiColor.MUTED);
        mConsoleFontSize.setTextSize(12);
        addAction(content, R.drawable.ic_font_size, R.string.settings_console_font_size,
                mActions::configureConsoleFontSize, mConsoleFontSize);
        mConsoleVolumeBlackScreen = addSwitch(content, R.string.settings_console_volume_black_screen);
        mConsoleVolumeBlackScreen.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setConsoleVolumeBlackScreen(checked);
        });

        addSection(content, R.string.graphics_title);
        mGraphicsRenderer = new TextView(mActivity);
        UiAppearance.text(mGraphicsRenderer, UiColor.MUTED);
        mGraphicsRenderer.setTextSize(12);
        addAction(content, R.drawable.ic_quick_controls, R.string.graphics_renderer,
                mActions::configureGraphicsRenderer, mGraphicsRenderer);
        mShrootVenus = addSwitch(content, R.string.shroot_venus);
        mShrootVenus.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setShrootVenus(checked);
        });

        addSection(content, R.string.settings_section_input);
        mWaylandTouch = addSwitch(content, R.string.settings_wayland_direct_touch);
        mWaylandTouch.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) WaylandTouchSettings.save(mActivity, checked);
        });
        mKeyboardOnAppDisplay = addSwitch(content, R.string.settings_keyboard_on_app_display);
        mKeyboardOnAppDisplay.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setKeyboardOnAppDisplay(checked);
        });
        addAction(content, R.drawable.ic_display, R.string.display_arrangement_title,
                mActions::configureDisplayArrangement);
        mPointerCrossesDisplays = addSwitch(content, R.string.settings_pointer_crosses_displays);
        mPointerCrossesDisplays.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setPointerCrossesDisplays(checked);
        });
        mRetainShortcutFilter = addSwitch(content, R.string.settings_retain_shortcut_filter);
        mRetainShortcutFilter.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setRetainShortcutFilter(checked);
        });

        addSection(content, R.string.settings_section_session);
        mStartDesktopOnExternalDisplay = addSwitch(content, R.string.settings_start_desktop_on_external_display);
        mStartDesktopOnExternalDisplay.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setStartDesktopOnExternalDisplay(checked);
        });
        mPhoneDesktopShortcut = addAction(content, R.drawable.ic_display,
                R.string.settings_add_phone_desktop_shortcut, mActions::addPhoneDesktopShortcut);
        mPhoneDesktopTile = addAction(content, R.drawable.ic_display,
                R.string.settings_add_phone_desktop_tile, mActions::addPhoneDesktopTile);
        mOpenTouchpadAutomatically = addSwitch(
                content, R.string.settings_open_touchpad_automatically);
        mOpenTouchpadAutomatically.setOnCheckedChangeListener(
                (button, checked) -> {
                    if (!mRendering) {
                        mActions.setOpenTouchpadAutomatically(checked);
                    }
                });
        mKeepScreenOn = addSwitch(content, R.string.settings_keep_screen_on);
        mKeepScreenOn.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setKeepScreenOn(checked);
        });
        mKeepDesktopAwake = addSwitch(
                content, R.string.settings_keep_desktop_awake);
        mKeepDesktopAwake.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) {
                mActions.setKeepDesktopAwake(checked);
            }
        });
        mDisableAdaptiveBrightness = addSwitch(
                content,
                R.string.settings_disable_adaptive_brightness);
        mDisableAdaptiveBrightness.setOnCheckedChangeListener(
                (button, checked) -> {
                    if (!mRendering) {
                        mActions.setDisableAdaptiveBrightness(
                                checked);
                    }
                });

        addSection(content, R.string.settings_section_compatibility);
        mResetCompatibilityDefaults = addAction(content, R.drawable.ic_undo,
                R.string.settings_compat_reset, mActions::resetCompatibilityDefaults);
        mResetCompatibilityDefaults.setEnabled(false);
        for (final DesktopCompatibilityPolicy.Option option
                : DesktopCompatibilityPolicy.Option.values()) {
            final Switch control = addSwitch(content, compatibilityLabel(option));
            mCompatibility.put(option, control);
            control.setOnCheckedChangeListener((button, checked) -> {
                if (!mRendering) {
                    mActions.setCompatibilityOption(option, checked);
                }
            });
        }

        if (PlatformDrivers.current().windowing().hasScaledWindows()) {
            mWindowGeometryStatus = new TextView(mActivity);
            UiAppearance.text(mWindowGeometryStatus, UiColor.MUTED);
            mWindowGeometryStatus.setTextSize(12);
            mWindowGeometryStatus.setText(R.string.access_restart_required);
            mWindowGeometry = addSwitch(content, R.string.settings_window_geometry, mWindowGeometryStatus);
            mWindowGeometry.setOnCheckedChangeListener((button, checked) -> {
                if (!mRendering) mActions.setWindowGeometry(checked);
            });
        }
        if (mProjectionOption != null) {
            mProjectionDesktopOption = addSwitch(content, mProjectionOption.titleResource());
            mProjectionDesktopOption.setOnCheckedChangeListener((button, checked) -> {
                if (!mRendering) mActions.setProjectionDesktopOption(checked);
            });
            final TextView description = new TextView(mActivity);
            description.setText(mProjectionOption.summaryResource());
            UiAppearance.text(description, UiColor.MUTED);
            description.setTextSize(12);
            description.setPadding(dp(8), 0, dp(8), dp(7));
            content.addView(description);
        }

        addSection(content, R.string.settings_section_android);
        mHomeLauncher = addSwitch(content, R.string.settings_home_launcher);
        mHomeLauncher.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.registerHomeLauncher(checked);
        });
        mHomePicker = addAction(content, R.drawable.ic_settings, R.string.settings_choose_home, mActions::chooseHomeApp);
        mHomeDestination = new TextView(mActivity);
        UiAppearance.text(mHomeDestination, UiColor.MUTED);
        mHomeDestination.setTextSize(12);
        mHomeDestinationRow = addAction(content, R.drawable.ic_settings, R.string.settings_home_destination,
                mActions::chooseHomeDestination, mHomeDestination);
        mChildProcessRestrictions = addSwitch(content, R.string.settings_child_process_restrictions);
        mChildProcessRestrictions.setEnabled(false);
        mChildProcessRestrictions.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setChildProcessRestrictionsDisabled(checked);
        });
        mChildProcessStatus = addSystemSettingStatus(content);
        mSystemDesktopMode = addSwitch(content, R.string.settings_system_desktop_mode);
        mSystemDesktopMode.setEnabled(false);
        mSystemDesktopMode.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) {
                mActions.setSystemDesktopMode(checked);
            }
        });
        mSystemDesktopModeStatus = addSystemSettingStatus(content);

        addSection(content, R.string.settings_section_automation);
        mRunCommandEnabled = addSwitch(content, R.string.run_command_title);
        mRunCommandEnabled.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setRunCommandEnabled(checked);
        });
        mMcpEnabled = addSwitch(content, R.string.settings_mcp_enabled);
        mMcpEnabled.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) {
                mActions.setMcpEnabled(checked);
            }
        });
        addAction(content, R.drawable.ic_lock,
                R.string.settings_mcp_local_access, () -> mActions.configureMcpAccess(false));
        mMcpStatus = new TextView(mActivity);
        UiAppearance.text(mMcpStatus, UiColor.MUTED);
        mMcpStatus.setTextSize(12);
        mMcpStatus.setPadding(dp(8), dp(7), dp(8), dp(7));
        content.addView(mMcpStatus, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        addAction(
                content,
                R.drawable.ic_file_copy,
                R.string.settings_mcp_connection,
                mActions::copyMcpConnection);
        addAction(
                content,
                R.drawable.ic_file_refresh,
                R.string.settings_mcp_regenerate_token,
                mActions::regenerateMcpToken);

        mMcpNetworkEnabled = addSwitch(content, R.string.settings_mcp_network_enabled);
        mMcpNetworkEnabled.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setMcpNetworkEnabled(checked);
        });
        addAction(content, R.drawable.ic_lock,
                R.string.settings_mcp_network_access, () -> mActions.configureMcpAccess(true));
        mMcpNetworkStatus = new TextView(mActivity);
        UiAppearance.text(mMcpNetworkStatus, UiColor.MUTED);
        mMcpNetworkStatus.setTextSize(12);
        mMcpNetworkStatus.setPadding(dp(8), dp(7), dp(8), dp(7));
        content.addView(mMcpNetworkStatus, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        addAction(content, R.drawable.ic_settings,
                R.string.settings_mcp_network_configure, mActions::configureMcpNetwork);
        addAction(content, R.drawable.ic_file_copy,
                R.string.settings_mcp_network_copy, mActions::copyMcpNetworkConnection);
        addAction(content, R.drawable.ic_file_refresh,
                R.string.settings_mcp_network_token, mActions::regenerateMcpNetworkToken);

        addSection(content, R.string.settings_section_limits);
        mMaximumAccess = new TextView(mActivity);
        UiAppearance.text(mMaximumAccess, UiColor.MUTED);
        mMaximumAccess.setTextSize(12);
        addAction(content, R.drawable.ic_lock, R.string.settings_maximum_access,
                mActions::configureMaximumAccess, mMaximumAccess);
        mTermuxEnabled = addSwitch(content, R.string.settings_termux_enabled);
        mTermuxEnabled.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setTermuxEnabled(checked);
        });
        mDesktopEnabled = addSwitch(content, R.string.settings_desktop_enabled);
        mDesktopEnabled.setOnCheckedChangeListener((button, checked) -> {
            if (!mRendering) mActions.setDesktopEnabled(checked);
        });
        mLimitsStatus = addNotice(content, R.string.access_restart_required);

        addSection(content, R.string.settings_section_integrations);
        mShellBackend = new TextView(mActivity);
        UiAppearance.text(mShellBackend, UiColor.MUTED);
        mShellBackend.setTextSize(12);
        mShellBackendAction = addAction(content, R.drawable.ic_settings, R.string.settings_shell_backend,
                mActions::configureShellBackend, mShellBackend);
        for (final IntegrationPackage integration : IntegrationPackage.values()) {
            final TextView value = new TextView(mActivity);
            UiAppearance.text(value, UiColor.MUTED);
            value.setTextSize(12);
            value.setPadding(0, dp(4), 0, 0);
            addAction(content, R.drawable.ic_file_rename, integrationLabel(integration),
                    () -> mActions.configureIntegrationPackage(integration), value);
            mIntegrationPackages.put(integration, value);
        }

        addSection(content, R.string.settings_section_support);
        addAction(content,
                R.drawable.ic_settings,
                R.string.action_device_setup,
                mActions::openDeviceSetup);
        addAction(content,
                R.drawable.ic_phone_screen_on,
                R.string.action_open_control_panel,
                mActions::openControlPanel);
        addAction(content,
                R.drawable.ic_network_wifi,
                R.string.action_wireless_settings,
                mActions::openWirelessSettings);
        addAction(content,
                R.drawable.ic_keyboard,
                R.string.shortcuts_title,
                mActions::showKeyboardShortcuts);
        addAction(content,
                R.drawable.ic_file_properties,
                R.string.action_diagnostics,
                mActions::openDiagnostics);
        addAction(content,
                R.drawable.ic_help,
                R.string.action_about,
                mActions::showAbout);

        mScroll = UiToolLayout.scroll(content, CONTENT_MAX_WIDTH_DP);
        final LinearLayout.LayoutParams scrollParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        page.addView(mScroll, scrollParams);
        return page;
    }

    private View centered(final View content) {
        return new UiContentColumn(content, CONTENT_MAX_WIDTH_DP);
    }

    void render(
            final MagicDeskSettings.Values settings,
            final MagicDeskMcpPreferences.Values mcp,
            final MagicDeskMcpRuntime.Snapshot runtime) {
        if (mTaskbarAutoHide == null
                || mKeepDesktopAwake == null
                || mDisableAdaptiveBrightness == null
                || mOpenTouchpadAutomatically == null
                || mOpenFilesWithSingleClick == null
                || mcp == null || runtime == null
                || mMcpEnabled == null
                || mMcpStatus == null) {
            return;
        }
        mRendering = true;
        final ShellBackend configuredBackend = ShellBackend.configured(mActivity);
        final RuntimeLimits.Values limits = RuntimeLimits.configured(mActivity);
        mMaximumAccess.setText(limits.access().label);
        mTermuxEnabled.setChecked(limits.termux());
        mDesktopEnabled.setChecked(limits.desktop());
        mLimitsStatus.setVisibility(RuntimeLimits.restartRequired(mActivity) ? View.VISIBLE : View.GONE);
        mShellBackendAction.setEnabled(limits.privilegedAllowed());
        mShellBackendAction.setAlpha(limits.privilegedAllowed() ? 1f : 0.5f);
        mShellBackend.setText(configuredBackend == ShellBackend.active() ? configuredBackend.label
                : mActivity.getString(R.string.settings_integration_restart_pending, configuredBackend.label));
        mConsoleFontSize.setText(mActivity.getString(R.string.console_font_size_value,
                ConsolePreferences.fontSizeSp(mActivity)));
        mConsoleVolumeBlackScreen.setChecked(ConsolePreferences.volumeBlackScreen(mActivity));
        mWaylandTouch.setChecked(WaylandTouchSettings.enabled(mActivity));
        mGraphicsRenderer.setText(GraphicalPreferences.rendererLabel(GraphicalPreferences.renderer(mActivity)));
        mShrootVenus.setChecked(GraphicalPreferences.venus(mActivity));
        for (final IntegrationPackage integration : IntegrationPackage.values()) {
            final String saved = integration.configured(mActivity);
            mIntegrationPackages.get(integration).setText(integration.restartRequired(mActivity)
                    ? mActivity.getString(R.string.settings_integration_restart_pending, saved) : saved);
        }
        mDesktopSettingsAvailable = settings != null
                && RuntimeCapabilities.allowsDesktop(android.os.Build.VERSION.SDK_INT);
        mDesktopSettingsStatus.setVisibility(mDesktopSettingsAvailable ? View.GONE : View.VISIBLE);
        mDesktopSettingsStatus.setText(!RuntimeCapabilities.supportsDesktop(android.os.Build.VERSION.SDK_INT)
                ? R.string.capability_android_15_required : !RuntimeLimits.active().desktopAllowed()
                ? R.string.limit_desktop_disabled : R.string.capability_access_required);
        for (final Switch control : new Switch[] {mTaskbarAutoHide, mStartDesktopOnExternalDisplay,
                mOpenTouchpadAutomatically, mKeepDesktopAwake, mKeepScreenOn,
                mPhoneFullscreenByDefault, mRequestHomeRole, mDisableAdaptiveBrightness}) {
            control.setEnabled(mDesktopSettingsAvailable);
        }
        mPhoneDesktopShortcut.setEnabled(mDesktopSettingsAvailable);
        mPhoneDesktopTile.setEnabled(mDesktopSettingsAvailable);
        mOpenFilesWithSingleClick.setEnabled(settings != null);
        final boolean launcherRegistered = LauncherHomeActivity.registered(mActivity);
        mHomeLauncher.setChecked(launcherRegistered);
        mHomePicker.setVisibility(launcherRegistered ? View.VISIBLE : View.GONE);
        mHomeDestinationRow.setVisibility(launcherRegistered && RuntimeCapabilities.allowsDesktop(android.os.Build.VERSION.SDK_INT)
                ? View.VISIBLE : View.GONE);
        mHomeDestination.setText(LauncherHomeActivity.prefersDesktop(mActivity)
                ? R.string.control_desktop_title : R.string.settings_home_start_menu);
        mRequestHomeRole.setEnabled(mDesktopSettingsAvailable && !launcherRegistered);
        mKeyboardOnAppDisplay.setEnabled(settings != null);
        if (mWindowGeometry != null) {
            boolean configured = WindowGeometrySettings.enabled(mActivity);
            mWindowGeometry.setChecked(configured);
            mWindowGeometryStatus.setVisibility(configured == FrameworkWindowGeometry.enabled() ? View.GONE : View.VISIBLE);
        }
        if (mProjectionDesktopOption != null) {
            mProjectionDesktopOption.setChecked(mProjectionOption.isEnabled());
            mProjectionDesktopOption.setEnabled(mDesktopSettingsAvailable);
        }
        if (settings != null) {
            mTaskbarAutoHide.setChecked(settings.taskbarAutoHide);
            mOpenFilesWithSingleClick.setChecked(settings.openFilesWithSingleClick);
            mKeyboardOnAppDisplay.setChecked(settings.keyboardOnAppDisplay);
            mPointerCrossesDisplays.setChecked(settings.pointerCrossesDisplays);
            mRetainShortcutFilter.setChecked(settings.retainShortcutFilter);
            mOpenTouchpadAutomatically.setChecked(settings.openTouchpadAutomatically);
            mStartDesktopOnExternalDisplay.setChecked(settings.startDesktopOnExternalDisplay);
            final DesktopCompatibilityPolicy compatibility = settings.compatibilityPolicy(
                    PlatformDrivers.current().features());
            for (final DesktopCompatibilityPolicy.Option option : mCompatibility.keySet()) {
                mCompatibility.get(option).setChecked(compatibility.enabled(option));
            }
            mKeepDesktopAwake.setChecked(settings.keepDesktopAwake);
            mKeepScreenOn.setChecked(settings.keepScreenOn);
            mPhoneFullscreenByDefault.setChecked(settings.phoneFullscreenByDefault);
            mRequestHomeRole.setChecked(!launcherRegistered && settings.requestHomeRole);
            mDisableAdaptiveBrightness.setChecked(settings.disableAdaptiveBrightness);
        }
        mMcpEnabled.setChecked(mcp.enabled);
        mRunCommandEnabled.setChecked(RunCommandPreferences.enabled(mActivity));
        mMcpNetworkEnabled.setChecked(mcp.enabled && mcp.networkEnabled);
        mMcpNetworkEnabled.setEnabled(mcp.enabled);
        mMcpNetworkStatus.setText(!mcp.networkEnabled
                ? mActivity.getString(R.string.settings_mcp_network_disabled)
                : runtime.networkRunning ? runtime.networkEndpoint
                : mActivity.getString(R.string.settings_mcp_network_unavailable,
                        runtime.networkError));
        final int status = runtime.running
                ? R.string.settings_mcp_status_running
                : mcp.enabled
                        ? R.string.settings_mcp_status_waiting
                        : R.string.settings_mcp_status_disabled;
        mMcpStatus.setText(mActivity.getString(status, MagicDeskMcpPreferences.endpoint()));
        mRendering = false;
    }

    void renderSystemDesktopMode(
            final Boolean enabled, final boolean canChange, final boolean busy,
            final int statusResId) {
        if (mSystemDesktopMode == null) {
            return;
        }
        mRendering = true;
        if (enabled != null) {
            mSystemDesktopMode.setChecked(enabled);
        }
        final boolean editable = enabled != null && canChange && !busy;
        mSystemDesktopMode.setEnabled(editable);
        mSystemDesktopMode.setAlpha(editable ? 1f : 0.5f);
        mResetCompatibilityDefaults.setEnabled(mDesktopSettingsAvailable && editable);
        mResetCompatibilityDefaults.setAlpha(mDesktopSettingsAvailable && editable ? 1f : 0.5f);
        for (final Switch control : mCompatibility.values()) {
            control.setEnabled(mDesktopSettingsAvailable && !busy);
        }
        mSystemDesktopModeStatus.setText(statusResId);
        mRendering = false;
    }

    void revealChildProcessSetting() {
        mChildProcessRestrictions.post(() -> {
            var bounds = new android.graphics.Rect();
            mChildProcessRestrictions.getDrawingRect(bounds);
            mChildProcessRestrictions.requestRectangleOnScreen(bounds, true);
        });
    }

    void renderChildProcessSetting(final Boolean disabled, final boolean editable, final int statusResId) {
        mRendering = true;
        mChildProcessRestrictions.setChecked(Boolean.TRUE.equals(disabled));
        mChildProcessRestrictions.setEnabled(disabled != null && editable);
        mChildProcessRestrictions.setAlpha(disabled != null && editable ? 1f : 0.5f);
        if (statusResId == R.string.child_process_manual) {
            String unknown = disabled == null ? mActivity.getString(R.string.settings_child_process_unavailable) + "\n" : "";
            mChildProcessStatus.setText(unknown + IntegrationStatusDialogs.manualProcessLimitSetting(mActivity));
        } else mChildProcessStatus.setText(statusResId);
        mRendering = false;
    }

    private TextView addSystemSettingStatus(final LinearLayout content) {
        final TextView status = new TextView(mActivity);
        UiAppearance.text(status, UiColor.MUTED);
        status.setTextSize(12);
        status.setPadding(dp(8), dp(7), dp(8), dp(7));
        content.addView(status, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return status;
    }

    private View createHeader() {
        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(dp(46));

        final ImageView icon = new ImageView(mActivity);
        icon.setImageResource(R.drawable.ic_settings);
        UiAppearance.image(icon, UiColor.ACCENT);
        icon.setContentDescription(null);
        header.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));

        final TextView title = new TextView(mActivity);
        title.setText(R.string.settings_title);
        UiAppearance.text(title, UiColor.TEXT);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams titleParams =
                new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        titleParams.setMargins(dp(10), 0, 0, 0);
        header.addView(title, titleParams);
        final ImageButton sections = mUi.menuIconButton(R.drawable.ic_sections, R.string.settings_sections);
        sections.setOnClickListener(view -> {
            final PopupMenu menu = new PopupMenu(mActivity, sections);
            for (final int section : mSections.keySet()) {
                menu.getMenu().add(0, section, 0, section);
            }
            menu.setOnMenuItemClickListener(item -> {
                final View heading = mSections.get(item.getItemId());
                if (heading == null) { return false; }
                mScroll.smoothScrollTo(0, Math.max(0, heading.getTop() - dp(8)));
                return true;
            });
            menu.show();
        });
        header.addView(sections, new LinearLayout.LayoutParams(dp(48), dp(48)));
        return header;
    }

    private static int compatibilityLabel(final DesktopCompatibilityPolicy.Option option) {
        return switch (option) {
            case FOCUS_REPAIR -> R.string.settings_compat_focus_repair;
            case CAPTION_REFRESH -> R.string.settings_compat_caption_refresh;
            case ACTIVITY_HANDOFF_REPAIR -> R.string.settings_compat_activity_handoff;
            case PHONE_TASK_ISOLATION -> R.string.settings_compat_phone_isolation;
            case PHONE_TASK_RECOVERY -> R.string.settings_compat_phone_recovery;
            case STALE_RECENTS_CLEANUP -> R.string.settings_compat_stale_recents;
            case RECENTS_TO_HOME -> R.string.settings_compat_recents_home;
            case WINDOW_FRAMES -> R.string.settings_compat_window_frames;
        };
    }

    private void addSection(
            final LinearLayout parent,
            final int titleResId) {
        final TextView title = mUi.sectionTitle(titleResId);
        title.setAccessibilityHeading(true);
        title.setTextSize(13);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        UiAppearance.text(title, UiColor.MUTED);
        final LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(dp(8), dp(24), dp(8), dp(6));
        parent.addView(title, params);
        mSections.put(titleResId, title);
    }

    private TextView addNotice(LinearLayout parent, int textResId) {
        TextView note = new TextView(mActivity);
        note.setText(textResId);
        note.setTextSize(13);
        note.setTypeface(Typeface.DEFAULT);
        UiAppearance.text(note, UiColor.ATTENTION);
        note.setPadding(dp(8), dp(4), dp(8), dp(6));
        parent.addView(note);
        return note;
    }

    private Switch addSwitch(
            final LinearLayout parent,
            final int labelResId) {
        return addSwitch(parent, labelResId, null);
    }

    private Switch addSwitch(final LinearLayout parent, final int labelResId, final TextView detail) {
        final Switch toggle = new Switch(mActivity) {
            @Override public void setEnabled(boolean enabled) {
                super.setEnabled(enabled);
                if (getParent() instanceof View row) row.setEnabled(enabled);
            }
        };
        UiAppearance.button(toggle, UiColor.ACCENT);
        toggle.setShowText(false);
        toggle.setContentDescription(mActivity.getString(labelResId));
        final LinearLayout row = UiToolLayout.settingRow(mActivity, 0, labelResId, detail, toggle);
        row.setOnClickListener(view -> {
            if (toggle.isEnabled()) {
                toggle.toggle();
            }
        });
        parent.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        addDivider(parent);
        return toggle;
    }

    static int integrationLabel(final IntegrationPackage integration) {
        return integration == IntegrationPackage.SHIZUKU
                ? R.string.settings_shizuku_package : R.string.settings_termux_package;
    }

    private View addAction(
            final LinearLayout parent,
            final int iconResId,
            final int labelResId,
            final Runnable action) {
        return addAction(parent, iconResId, labelResId, action, null);
    }

    private View addAction(
            final LinearLayout parent,
            final int iconResId,
            final int labelResId,
            final Runnable action,
            final TextView detail) {
        final ImageView arrow = new ImageView(mActivity);
        UiAppearance.icon(arrow, R.drawable.ic_chevron_right, UiColor.MUTED);
        arrow.setDuplicateParentStateEnabled(true);
        arrow.setContentDescription(null);
        final LinearLayout row = UiToolLayout.settingRow(mActivity, iconResId, labelResId, detail, arrow);
        arrow.getLayoutParams().width = dp(18); arrow.getLayoutParams().height = dp(18);
        row.setClickable(true); row.setFocusable(true);
        row.setOnClickListener(view -> action.run());

        parent.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        addDivider(parent);
        return row;
    }

    private void addDivider(final LinearLayout parent) {
        final View divider = new View(mActivity);
        UiAppearance.background(divider, UiColor.SURFACE);
        parent.addView(divider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }
}
