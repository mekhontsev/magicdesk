package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.app.LocaleConfig;
import android.app.LocaleManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.LocaleList;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.EditText;
import android.widget.Toast;

import java.io.IOException;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public final class SettingsActivity extends Activity
        implements SettingsView.Actions {
    private static final int LOCAL_NETWORK_PERMISSION_REQUEST = 1;
    private static final String CHILD_PROCESS_SETTING = "showChildProcessSetting";
    private SettingsView mView;
    private AppearanceSettings mAppearance;
    private android.view.View mSettingsContent;
    private final android.window.OnBackInvokedCallback mAppearanceBack = this::closeAppearance;
    private boolean mSystemSettingBusy;
    private final ShellAccess.StateListener mShellStateListener = state ->
            runOnUiThread(this::render);

    static Intent createIntent(final Context context) {
        return new Intent(context, SettingsActivity.class);
    }

    static Intent childProcessIntent(Context context) {
        return createIntent(context).putExtra(CHILD_PROCESS_SETTING, true);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        revealRequestedSetting();
    }

    private void revealRequestedSetting() {
        if (!getIntent().getBooleanExtra(CHILD_PROCESS_SETTING, false)) return;
        getIntent().removeExtra(CHILD_PROCESS_SETTING);
        if (mAppearance.isOpen()) closeAppearance();
        mView.revealChildProcessSetting();
    }

    static AppLaunchTarget launchTarget(final Context context) {
        return BuiltInDesktopAppCatalog.settingsTarget();
    }

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DesktopTaskDescription.apply(
                this,
                R.string.settings_title,
                R.mipmap.ic_launcher);
        BuiltInWindowRegistry.register(this);
        mView = new SettingsView(this, this);
        mAppearance = new AppearanceSettings(this, this::setSystemTheme);
        mSettingsContent = mView.create();
        setContentView(mSettingsContent);
        ShellAccess.addStateListener(mShellStateListener);
        render();
        if (savedInstanceState != null && savedInstanceState.getBoolean("appearancePage")) configureAppearance();
        revealRequestedSetting();
    }

    @Override
    protected void onResume() {
        super.onResume();
        mAppearance.refreshWorkspaceIfChanged();
        // Also reconcile a grant changed in Android's app settings.
        if (MagicDeskMcpPreferences.load(this).networkEnabled) {
            MagicDeskRuntime.refreshSettings(this::render);
        }
        render();
    }

    @Override
    protected void onDestroy() {
        getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(mAppearanceBack);
        if (mAppearance != null) mAppearance.close();
        ShellAccess.removeStateListener(mShellStateListener);
        BuiltInWindowRegistry.unregister(this);
        super.onDestroy();
    }

    @Override public void configureAppearance() {
        if (mAppearance.isOpen()) return;
        setContentView(mAppearance.createPage(this::closeAppearance));
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, mAppearanceBack);
    }

    private void closeAppearance() {
        mAppearance.dismissPage();
        getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(mAppearanceBack);
        setContentView(mSettingsContent);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("appearancePage", mAppearance.isOpen());
    }

    @Override public void configureLanguage() {
        final LocaleManager manager = getSystemService(LocaleManager.class);
        final LocaleList configured = new LocaleConfig(this).getSupportedLocales();
        final List<Locale> supported = new ArrayList<>();
        for (int index = 0; index < configured.size(); index++) supported.add(configured.get(index));
        // LocaleConfig does not guarantee ordering; keep native names in a stable order.
        supported.sort(Comparator.comparing(locale -> locale.getDisplayName(locale),
                Collator.getInstance(Locale.ROOT)));
        final LocaleList selected = manager.getApplicationLocales();
        final String[] labels = new String[supported.size() + 1];
        labels[0] = getString(R.string.settings_language_system);
        int checked = 0;
        for (int index = 0; index < supported.size(); index++) {
            final Locale locale = supported.get(index);
            labels[index + 1] = locale.getDisplayName(locale);
            if (!selected.isEmpty() && LocaleList.matchesLanguageAndScript(locale, selected.get(0))) {
                checked = index + 1;
            }
        }
        UiDialogs.builder(this)
                .setTitle(R.string.settings_language)
                .setSingleChoiceItems(labels, checked, (dialog, index) -> {
                    dialog.dismiss();
                    manager.setApplicationLocales(index == 0
                            ? LocaleList.getEmptyLocaleList() : new LocaleList(supported.get(index - 1)));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (mAppearance != null && mAppearance.onResult(request, result, data)) return;
        super.onActivityResult(request, result, data);
    }

    @Override
    public void setTaskbarAutoHide(final boolean enabled) {
        saveSetting(MagicDeskSettings.setTaskbarAutoHide(enabled));
    }

    @Override
    public void setKeepDesktopAwake(final boolean enabled) {
        saveSetting(MagicDeskSettings.setKeepDesktopAwake(enabled));
    }

    @Override public void setKeepScreenOn(final boolean enabled) {
        saveSetting(MagicDeskSettings.setKeepScreenOn(enabled));
    }

    @Override public void setPhoneFullscreenByDefault(final boolean enabled) {
        saveSetting(MagicDeskSettings.setPhoneFullscreenByDefault(enabled));
    }

    @Override public void setRequestHomeRole(final boolean enabled) {
        saveSetting(MagicDeskSettings.setRequestHomeRole(enabled));
    }

    @Override public void registerHomeLauncher(boolean enabled) {
        try {
            if (!DesktopHomeRoleLease.setLauncherRegistration(this, enabled)) {
                Toast.makeText(this, R.string.settings_launcher_close_desktop, Toast.LENGTH_LONG).show();
            }
        } catch (RuntimeException error) {
            Toast.makeText(this, ShellAccess.usefulMessage(error), Toast.LENGTH_LONG).show();
        }
        render();
    }

    @Override public void chooseHomeDestination() {
        final String[] options = { getString(R.string.settings_home_start_menu), getString(R.string.control_desktop_title) };
        UiDialogs.builder(this).setTitle(R.string.settings_home_destination)
                .setSingleChoiceItems(options, LauncherHomeActivity.prefersDesktop(this) ? 1 : 0, (dialog, which) -> {
                    LauncherHomeActivity.preferDesktop(this, which == 1);
                    dialog.dismiss();
                    render();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    @Override public void chooseHomeApp() {
        ExternalActivityNavigation.open(this, new Intent(android.provider.Settings.ACTION_HOME_SETTINGS));
    }

    @Override
    public void setDisableAdaptiveBrightness(
            final boolean enabled) {
        saveSetting(MagicDeskSettings
                .setDisableAdaptiveBrightness(enabled));
    }

    private void setSystemTheme(DesktopSystemThemeSession.Preference theme) {
        saveSetting(MagicDeskSettings.setSystemTheme(theme));
    }

    @Override
    public void setOpenTouchpadAutomatically(final boolean enabled) {
        saveSetting(
                MagicDeskSettings.setOpenTouchpadAutomatically(enabled));
    }

    @Override
    public void setStartDesktopOnExternalDisplay(final boolean enabled) {
        saveSetting(MagicDeskSettings.setStartDesktopOnExternalDisplay(enabled));
    }

    @Override
    public void addPhoneDesktopShortcut() {
        // The launcher shows its own confirmation; it reports nothing back to MagicDesk.
        if (!PhoneDesktopMode.requestPinnedShortcut(this)) {
            Toast.makeText(this, R.string.phone_desktop_shortcut_unsupported, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void addPhoneDesktopTile() {
        PhoneDesktopMode.requestTile(this, result -> {
            if (isFinishing() || isDestroyed()) return;
            final int message = switch (result) {
                case android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> R.string.phone_desktop_tile_added;
                case android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                        R.string.phone_desktop_tile_already_added;
                case android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> 0;
                default -> R.string.phone_desktop_tile_unsupported;
            };
            if (message != 0) Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        });
    }

    @Override
    public void setCompatibilityOption(
            final DesktopCompatibilityPolicy.Option option, final boolean enabled) {
        saveSetting(MagicDeskSettings.setCompatibilityOption(option, enabled));
    }

    @Override
    public void setWindowGeometry(final boolean enabled) {
        final boolean saved = WindowGeometrySettings.save(this, enabled);
        saveStartupSetting(saved);
        if (saved && enabled != FrameworkWindowGeometry.enabled()) {
            Toast.makeText(this, R.string.access_restart_required, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void setProjectionDesktopOption(final boolean enabled) {
        final PlatformProjectionDriver.DesktopOption option =
                PlatformDrivers.current().projection().desktopOption();
        saveSetting(option != null && option.setEnabled(enabled));
    }

    @Override
    public void resetCompatibilityDefaults() {
        if (mSystemSettingBusy || !SystemDesktopModeSetting.canChange()) {
            return;
        }
        UiDialogs.builder(this)
                .setTitle(R.string.settings_compat_reset)
                .setMessage(getString(R.string.settings_compat_reset_confirm,
                        PlatformDrivers.current().name()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) ->
                        applySystemSetting(() -> DesktopCompatibilitySettings.resetDefaults(
                                getApplicationContext())))
                .show();
    }

    @Override
    public void setSystemDesktopMode(final boolean enabled) {
        renderSystemDesktopMode();
        if (mSystemSettingBusy || !SystemDesktopModeSetting.canChange()) {
            return;
        }
        UiDialogs.builder(this)
                .setTitle(R.string.settings_system_desktop_mode)
                .setMessage(R.string.settings_system_desktop_mode_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok,
                        (dialog, which) -> applySystemDesktopMode(enabled))
                .show();
    }

    private void applySystemDesktopMode(final boolean enabled) {
        final Context context = getApplicationContext();
        applySystemSetting(() -> SystemDesktopModeSetting.setEnabled(context, enabled));
    }

    @Override public void setChildProcessRestrictionsDisabled(final boolean disabled) {
        renderChildProcessSetting();
        if (mSystemSettingBusy || !ShellAccess.isReady()) return;
        UiDialogs.builder(this)
                .setTitle(R.string.settings_child_process_restrictions)
                .setMessage(R.string.settings_child_process_description)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) ->
                        applySystemSetting(() -> SystemChildProcessSetting.setDisabled(getApplicationContext(), disabled),
                                "SYSTEM-CHILD-PROCESSES-001", 0))
                .show();
    }

    private interface SystemSettingChange {
        boolean apply() throws IOException;
    }

    private void applySystemSetting(final SystemSettingChange change) {
        applySystemSetting(change, "SYSTEM-DESKTOP-MODE-001",
                R.string.settings_system_desktop_mode_apply_notice);
    }

    private void applySystemSetting(final SystemSettingChange change,
            final String diagnosticId, final int noticeResId) {
        if (mSystemSettingBusy) {
            return;
        }
        mSystemSettingBusy = true;
        renderSystemDesktopMode();
        renderChildProcessSetting();
        new Thread(() -> {
            String failure = null;
            boolean changed = false;
            try {
                changed = change.apply();
            } catch (IOException | RuntimeException error) {
                failure = error.getMessage();
                if (failure == null || failure.isEmpty()) {
                    failure = error.getClass().getSimpleName();
                }
                CompatibilityDiagnostics.record(diagnosticId,
                        "Could not apply Android system setting", failure, error);
            }
            final String resultError = failure;
            final boolean resultChanged = changed;
            runOnUiThread(() -> {
                mSystemSettingBusy = false;
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                render();
                if (resultError != null) {
                    UiDialogs.builder(this)
                            .setTitle(R.string.settings_save_failed)
                            .setMessage(resultError)
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                } else if (resultChanged && noticeResId != 0) {
                    Toast.makeText(this, noticeResId,
                            Toast.LENGTH_LONG).show();
                }
            });
        }, "MagicDeskSystemSetting").start();
    }

    @Override
    public void setOpenFilesWithSingleClick(final boolean enabled) {
        saveSetting(MagicDeskSettings.setOpenFilesWithSingleClick(enabled));
    }

    @Override
    public void setMcpEnabled(final boolean enabled) {
        saveSetting(MagicDeskMcpPreferences.setEnabled(this, enabled));
    }

    @Override public void setRunCommandEnabled(boolean enabled) {
        if (!enabled) { saveSetting(RunCommandPreferences.setEnabled(this, false)); return; }
        UiDialogs.builder(this).setTitle(R.string.run_command_title)
                .setMessage(R.string.run_command_permission_description)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) ->
                        saveSetting(RunCommandPreferences.setEnabled(this, true)))
                .setOnDismissListener(dialog -> render()).show();
    }

    @Override
    public void configureMcpAccess(final boolean network) {
        final var values = MagicDeskMcpPreferences.load(this);
        final var access = network ? values.networkAccess : values.localAccess;
        final var permissions = McpAccessPolicy.Permission.values();
        final CharSequence[] labels = new CharSequence[permissions.length];
        final boolean[] checked = new boolean[permissions.length];
        for (int i = 0; i < permissions.length; i++) {
            labels[i] = getString(permissions[i].label);
            checked[i] = access.has(permissions[i]);
        }
        final android.widget.TextView warning = new android.widget.TextView(this);
        warning.setText(R.string.mcp_permissions_warning);
        final int padding = Math.round(16 * getResources().getDisplayMetrics().density);
        warning.setPadding(padding, padding, padding, padding);
        UiDialogs.builder(this)
                .setTitle(network ? R.string.settings_mcp_network_access : R.string.settings_mcp_local_access)
                .setView(warning)
                .setMultiChoiceItems(labels, checked, (dialog, index, selected) -> checked[index] = selected)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    final java.util.Set<String> selected = new java.util.HashSet<>();
                    for (int i = 0; i < permissions.length; i++) {
                        if (checked[i]) selected.add(permissions[i].id);
                    }
                    saveSetting(MagicDeskMcpPreferences.setAccess(this, network, selected));
                }).show();
    }

    @Override
    public void copyMcpConnection() {
        final String token = MagicDeskMcpPreferences.localConnectionToken(this);
        if (token.isEmpty()) {
            Toast.makeText(this, R.string.settings_mcp_copy_failed,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        final String value = "Endpoint: " + MagicDeskMcpPreferences.endpoint()
                + "\nAuthorization: Bearer " + token
                + "\nADB: adb forward tcp:"
                + MagicDeskMcpPreferences.PORT + " tcp:"
                + MagicDeskMcpPreferences.PORT;
        final AndroidClipboardGateway.OperationResult copied =
                AndroidClipboardGateway.get(this).writeText(
                        getString(R.string.settings_mcp_connection),
                        value,
                        true);
        if (!copied.successful) {
            Toast.makeText(this, R.string.settings_mcp_copy_failed,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, R.string.settings_mcp_copied,
                Toast.LENGTH_SHORT).show();
    }

    @Override
    public void regenerateMcpToken() {
        regenerateMcpToken(false);
    }

    @Override public void setMcpNetworkEnabled(final boolean enabled) {
        if (!enabled) {
            saveSetting(MagicDeskMcpPreferences.setNetworkEnabled(this, false));
        } else {
            McpNetworkSettingsDialog.show(this, true, this::saveMcpNetworkSetting, this::render);
        }
    }

    @Override public void configureMcpNetwork() {
        McpNetworkSettingsDialog.show(this, false, this::saveMcpNetworkSetting, this::render);
    }

    private void saveMcpNetworkSetting(final boolean saved) {
        saveSetting(saved);
        if (saved && android.os.Build.VERSION.SDK_INT >= 37
                && MagicDeskMcpPreferences.load(this).networkEnabled
                && !RuntimeCapabilities.canAccessLocalNetwork(this)) {
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_LOCAL_NETWORK},
                    LOCAL_NETWORK_PERMISSION_REQUEST);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != LOCAL_NETWORK_PERMISSION_REQUEST) return;
        MagicDeskRuntime.refreshSettings(this::render);
        if (results.length == 0 || RuntimeCapabilities.canAccessLocalNetwork(this)) return;
        UiDialogs.builder(this)
                .setTitle(R.string.settings_mcp_network_enabled)
                .setMessage(R.string.settings_mcp_network_permission_denied)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.control_app_settings, (dialog, which) ->
                        startActivityOnCurrentDisplay(new Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:" + getPackageName()))))
                .show();
    }

    @Override public void copyMcpNetworkConnection() {
        final var settings = MagicDeskMcpPreferences.load(this);
        final var runtime = MagicDeskMcpRuntime.snapshot();
        if (!runtime.networkRunning || settings.networkToken.isEmpty()) {
            Toast.makeText(this, R.string.settings_mcp_copy_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean copied = AndroidClipboardGateway.get(this).writeText(
                getString(R.string.settings_mcp_network_copy),
                "Endpoint: " + runtime.networkEndpoint
                        + "\nAuthorization: Bearer " + settings.networkToken, true).successful;
        Toast.makeText(this, copied ? R.string.settings_mcp_copied
                : R.string.settings_mcp_copy_failed, Toast.LENGTH_SHORT).show();
    }

    @Override public void regenerateMcpNetworkToken() {
        regenerateMcpToken(true);
    }

    private void regenerateMcpToken(final boolean network) {
        UiDialogs.builder(this)
                .setTitle(network ? R.string.settings_mcp_network_token
                        : R.string.settings_mcp_regenerate_token)
                .setMessage(R.string.settings_mcp_regenerate_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.action_reset, (dialog, which) -> {
                    final boolean saved =
                            network ? MagicDeskMcpPreferences.regenerateNetworkToken(this)
                                    : MagicDeskMcpPreferences.regenerateToken(this);
                    saveSetting(saved);
                    if (saved) {
                        Toast.makeText(
                                this,
                                R.string.settings_mcp_token_regenerated,
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    @Override
    public void openDeviceSetup() {
        startActivityOnCurrentDisplay(
                DeviceSetupActivity.createManualIntent(this));
    }

    @Override
    public void openControlPanel() {
        PhoneControlPanelLauncher.open(this);
    }

    @Override
    public void openWirelessSettings() {
        startActivityOnCurrentDisplay(new Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS));
    }

    @Override
    public void setPointerCrossesDisplays(final boolean enabled) {
        saveSetting(MagicDeskSettings.setPointerCrossesDisplays(enabled));
    }

    @Override
    public void setRetainShortcutFilter(final boolean enabled) {
        saveSetting(MagicDeskSettings.setRetainShortcutFilter(enabled));
        if (!ShellAccess.isReady()) return;
        // The privileged service changes Accessibility settings; keep Binder off the UI thread.
        new Thread(() -> {
            try {
                ShellAccess.setShortcutFilterRetained(enabled);
            } catch (java.io.IOException error) {
                runOnUiThread(() -> Toast.makeText(this, error.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "shortcut-filter-retention").start();
    }

    @Override
    public void configureDisplayArrangement() {
        // The inventory can reach the privileged service; read it off the UI thread.
        new Thread(() -> {
            DesktopDisplayInfo[] displays;
            try {
                displays = DesktopDisplayCatalog.read();
            } catch (java.io.IOException error) {
                displays = null;
            }
            final DesktopDisplayInfo[] live = displays;
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) showDisplayArrangement(live);
            });
        }, "MagicDeskDisplayArrangement").start();
    }

    private void showDisplayArrangement(final DesktopDisplayInfo[] displays) {
        if (displays == null || displays.length < 2) {
            UiDialogs.builder(this).setTitle(R.string.display_arrangement_title)
                    .setMessage(R.string.display_arrangement_single)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        final DisplayArrangementSet set = DisplayArrangementSet.of(displays);
        final DisplayArrangementView view = new DisplayArrangementView(this, set.resolve(), set.labels());
        final DesktopUiFactory ui = new DesktopUiFactory(this);
        final android.widget.LinearLayout content = new android.widget.LinearLayout(this);
        content.setOrientation(android.widget.LinearLayout.VERTICAL);
        content.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), 0);
        final android.widget.TextView hint = new android.widget.TextView(this);
        hint.setText(R.string.display_arrangement_hint);
        UiAppearance.text(hint, UiColor.MUTED);
        content.addView(hint);
        content.addView(view, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(260)));
        UiDialogs.builder(this).setTitle(R.string.display_arrangement_title).setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) ->
                        saveSetting(DisplayProfileStore.saveArrangement(view.arrangement(), set.densities())))
                .show();
    }

    @Override
    public void showKeyboardShortcuts() {
        final DesktopUiFactory ui = new DesktopUiFactory(this);
        final var scroll = new android.widget.ScrollView(this);
        scroll.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), 0);
        scroll.addView(ShortcutHelpController.createList(this, ui));
        UiDialogs.builder(this).setTitle(R.string.shortcuts_title).setView(scroll)
                .setPositiveButton(android.R.string.ok, null).show();
    }

    @Override
    public void configureShellBackend() {
        final ShellBackend[] backends = ShellBackend.values();
        final String[] labels = java.util.Arrays.stream(backends).map(value -> value.label).toArray(String[]::new);
        UiDialogs.builder(this).setTitle(R.string.settings_shell_backend)
                .setSingleChoiceItems(labels, ShellBackend.configured(this).ordinal(), (dialog, which) -> {
                    saveStartupSetting(backends[which].save(this));
                    dialog.dismiss();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    @Override
    public void configureMaximumAccess() {
        final RuntimeLimits.Access[] levels = RuntimeLimits.Access.values();
        final String[] labels = java.util.Arrays.stream(levels).map(value -> getString(value.label)).toArray(String[]::new);
        UiDialogs.builder(this).setTitle(R.string.settings_maximum_access)
                .setSingleChoiceItems(labels, RuntimeLimits.configured(this).access().ordinal(), (dialog, which) -> {
                    final var current = RuntimeLimits.configured(this);
                    saveStartupSetting(RuntimeLimits.save(this, new RuntimeLimits.Values(levels[which], current.termux(), current.desktop())));
                    dialog.dismiss();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    @Override
    public void setTermuxEnabled(boolean enabled) {
        final var current = RuntimeLimits.configured(this);
        saveStartupSetting(RuntimeLimits.save(this, new RuntimeLimits.Values(current.access(), enabled, current.desktop())));
    }

    @Override
    public void setDesktopEnabled(boolean enabled) {
        final var current = RuntimeLimits.configured(this);
        saveStartupSetting(RuntimeLimits.save(this, new RuntimeLimits.Values(current.access(), current.termux(), enabled)));
    }

    private void saveStartupSetting(boolean saved) {
        if (!saved) Toast.makeText(this, R.string.settings_save_failed, Toast.LENGTH_SHORT).show();
        render();
    }

    @Override
    public void configureIntegrationPackage(final IntegrationPackage integration) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setSingleLine(true);
        input.setTypeface(Typeface.MONOSPACE);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(IntegrationPackage.MAX_LENGTH)});
        input.setText(integration.configured(this));
        input.setSelectAllOnFocus(true);
        final AlertDialog dialog = UiDialogs.builder(this)
                .setTitle(SettingsView.integrationLabel(integration))
                .setView(input)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.action_reset, null)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view ->
                    input.setText(integration.defaultPackages));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                try {
                    if (!integration.save(this, input.getText().toString())) {
                        input.setError(getString(R.string.settings_save_failed));
                        return;
                    }
                } catch (IllegalArgumentException error) {
                    input.setError(getString(R.string.settings_integration_package_invalid));
                    return;
                }
                // The next process resolves the package list; running services retain their recipient.
                render();
                dialog.dismiss();
            });
        });
        dialog.show();
    }

    @Override
    public void configureConsoleFontSize() {
        ConsoleFontSizeDialog.show(this, R.string.settings_console_font_size,
                ConsolePreferences.fontSizeSp(this), ConsolePreferences.DEFAULT_FONT_SIZE_SP, size -> {
                    ConsolePreferences.setFontSizeSp(this, size);
                    render();
                });
    }

    @Override
    public void setConsoleVolumeBlackScreen(boolean enabled) {
        ConsolePreferences.setVolumeBlackScreen(this, enabled);
        render();
    }

    @Override
    public void setShrootVenus(boolean enabled) {
        GraphicalPreferences.setVenus(this, enabled);
        render();
    }

    @Override
    public void configureGraphicsRenderer() {
        var modes = io.github.mekhontsev.magicdesk.hosted.HostedRenderer.values();
        String[] labels = java.util.Arrays.stream(modes)
                .map(mode -> getString(GraphicalPreferences.rendererLabel(mode))).toArray(String[]::new);
        UiDialogs.builder(this).setTitle(R.string.graphics_renderer)
                .setSingleChoiceItems(labels, GraphicalPreferences.renderer(this).ordinal(), (dialog, which) -> {
                    GraphicalPreferences.setRenderer(this, modes[which]);
                    dialog.dismiss();
                    render();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    @Override
    public void openApplicationSettings() {
        openTool(AppPresentationSettingsActivity.createIntent(this));
    }

    @Override
    public void openDiagnostics() {
        openTool(DiagnosticsActivity.createIntent(this));
    }

    private void openTool(final Intent intent) {
        ToolApplications.openSibling(this, intent, error -> {
            if (error != null) {
                CompatibilityDiagnostics.record("SETTINGS-OPEN-001", "Could not open settings tool",
                        intent.getComponent().flattenToShortString(), error);
                Toast.makeText(this, ShellAccess.usefulMessage(error), Toast.LENGTH_LONG).show();
            }
        });
    }

    @Override
    public void showAbout() {
        AboutDialog.show(this);
    }

    @Override
    public void setKeyboardOnAppDisplay(final boolean enabled) {
        saveSetting(MagicDeskSettings.setKeyboardOnAppDisplay(enabled));
    }

    private void saveSetting(final boolean saved) {
        if (!saved) {
            Toast.makeText(
                    this,
                    R.string.settings_save_failed,
                    Toast.LENGTH_SHORT).show();
            render();
            return;
        }
        DesktopRuntimeBridge.refreshSettings();
        MagicDeskRuntime.refreshSettings(this::render);
    }

    private void startActivityOnCurrentDisplay(final Intent intent) {
        final ActivityOptions options = ActivityOptions.makeBasic();
        final android.view.Display display = getDisplay();
        options.setLaunchDisplayId(display == null
                ? android.view.Display.DEFAULT_DISPLAY
                : display.getDisplayId());
        startActivity(intent, options.toBundle());
    }

    private void render() {
        if (mView != null && !isFinishing() && !isDestroyed()) {
            final MagicDeskSettings.Values settings = ShellAccess.isReady() ? MagicDeskSettings.load() : null;
            mView.render(
                    settings,
                    MagicDeskMcpPreferences.load(this),
                    MagicDeskMcpRuntime.snapshot());
            mAppearance.renderSystemTheme(settings == null ? DesktopSystemThemeSession.Preference.UNCHANGED
                            : settings.systemTheme,
                    settings != null && RuntimeCapabilities.allowsDesktop(android.os.Build.VERSION.SDK_INT));
            renderSystemDesktopMode();
            renderChildProcessSetting();
        }
    }

    private void renderSystemDesktopMode() {
        if (mView == null || isFinishing() || isDestroyed()) {
            return;
        }
        try {
            final boolean enabled = SystemDesktopModeSetting.read(this);
            final boolean canChange = SystemDesktopModeSetting.canChange();
            final int status = mSystemSettingBusy
                    ? R.string.settings_system_desktop_mode_saving
                    : !ShellAccess.isReady()
                            ? R.string.settings_system_desktop_mode_shell
                            : !canChange
                                    ? R.string.settings_system_desktop_mode_close
                                    : R.string.settings_system_desktop_mode_apply_notice;
            mView.renderSystemDesktopMode(enabled, canChange, mSystemSettingBusy, status);
        } catch (IOException error) {
            mView.renderSystemDesktopMode(null, false, mSystemSettingBusy,
                    R.string.settings_system_desktop_mode_unavailable);
        }
    }

    private void renderChildProcessSetting() {
        if (mView == null || isFinishing() || isDestroyed()) return;
        Boolean disabled = SystemChildProcessSetting.disabledOrUnknown(this);
        boolean shell = ShellAccess.isReady();
        mView.renderChildProcessSetting(disabled, disabled != null && shell && !mSystemSettingBusy,
                !shell ? R.string.child_process_manual : disabled == null ? R.string.settings_child_process_unavailable
                        : mSystemSettingBusy ? R.string.settings_system_desktop_mode_saving : R.string.settings_child_process_description);
    }
}
