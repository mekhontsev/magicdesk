package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.UiColor.BACKGROUND;
import static io.github.mekhontsev.magicdesk.UiColor.ACCENT;
import static io.github.mekhontsev.magicdesk.UiColor.MUTED;
import static io.github.mekhontsev.magicdesk.UiColor.DANGER;
import static io.github.mekhontsev.magicdesk.UiColor.TEXT;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class PhoneControlPanelController {
    interface Actions extends DisplayTableView.Actions {

        void openWirelessSettings();

        void openTouchpad();

        void showScreenPowerOptions();

        void openGraphics();

        void openLinuxInstaller();

        void openSettings();

        void openBlackScreen();

        void showAccessInfo();

        void showTermuxInfo();

        void showDesktopInfo();

        void releaseInput();

        void exitMagicDesk();
    }

    static final class State {
        final DesktopDisplayInfo[] displays;
        final TaskRepository.Snapshot tasks;
        final java.util.Set<Integer> desktopDisplays;
        final boolean displayOperation;
        final boolean sessionOperationInProgress;
        final boolean shellReady;
        final boolean externalOutputControlAvailable;
        final boolean wirelessConnectionUiAvailable;
        final String status;
        final String runtime;
        final TermuxIntegration.Endpoint termux;
        final RuntimeCapabilities capabilities;

        State(
                final DesktopDisplayInfo[] displays,
                final TaskRepository.Snapshot tasks,
                final java.util.Set<Integer> desktopDisplays,
                final boolean displayOperation,
                final boolean sessionOperationInProgress,
                final boolean shellReady,
                final boolean externalOutputControlAvailable,
                final boolean wirelessConnectionUiAvailable,
                final String status,
                final String runtime,
                final TermuxIntegration.Endpoint termux,
                final RuntimeCapabilities capabilities) {
            this.displays = displays;
            this.tasks = tasks;
            this.desktopDisplays = java.util.Set.copyOf(desktopDisplays);
            this.displayOperation = displayOperation;
            this.sessionOperationInProgress = sessionOperationInProgress;
            this.shellReady = shellReady;
            this.externalOutputControlAvailable =
                    externalOutputControlAvailable;
            this.wirelessConnectionUiAvailable =
                    wirelessConnectionUiAvailable;
            this.status = status;
            this.runtime = runtime;
            this.termux = termux;
            this.capabilities = capabilities;
        }
    }

    private static final int ACTION_HEIGHT_DP = 52;

    private final Activity mActivity;
    private final DesktopUiFactory mUi;
    private final Actions mActions;

    private TextView mStatus;
    private Button mProcessLimit;
    private Button mLocalApps;
    private Button mRuntime;
    private Button mTermux;
    private Button mDesktop;
    private Button mConnectWirelessDisplay;
    private Button mCreateDisplay;
    private DisplayTableView mDisplayTable;
    private View mDisplaysCard;
    private Button mTouchpad;
    private Button mReleaseInput;

    PhoneControlPanelController(
            final Activity activity,
            final DesktopUiFactory ui,
            final Actions actions) {
        mActivity = activity;
        mUi = ui;
        mActions = actions;
    }

    View createView() {
        final LinearLayout page = UiToolLayout.page(mActivity, BACKGROUND, true);

        page.addView(centered(createHeader()));

        final ScrollView scroll = new ScrollView(mActivity);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, dp(8), 0, 0);

        final LinearLayout content = new LinearLayout(mActivity);
        content.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout status = mUi.card(0);
        addStatus(status);
        content.addView(status, cardParams());
        addDesktopActions(content);
        addSystemActions(content);
        scroll.addView(centered(content), new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        page.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1));
        return page;
    }

    void render(final State state) {
        mStatus.setText(state.status);
        final String inputError = MagicDeskRuntime.inputError();
        final String keyboardError = MagicDeskRuntime.inputKeyboardPlacementError();
        if (!inputError.isEmpty()) {
            mStatus.setText(inputError);
        } else if (!keyboardError.isEmpty()) {
            mStatus.setText(mActivity.getString(R.string.keyboard_placement_failed, keyboardError));
        }
        mRuntime.setText(mActivity.getString(
                R.string.control_runtime_status, state.runtime));
        mTermux.setText(mActivity.getString(R.string.control_termux_status,
                mActivity.getString(IntegrationStatusDialogs.termuxStatus(state.termux))));
        mDesktop.setText(mActivity.getString(R.string.control_desktop_status,
                mActivity.getString(IntegrationStatusDialogs.desktopStatus(state.capabilities))));
        UiAppearance.text(mDesktop, IntegrationStatusDialogs.desktopColor(state.capabilities));
        mLocalApps.setVisibility(state.displays.length > 0 ? View.GONE : View.VISIBLE);
        mDisplaysCard.setVisibility(state.displays.length > 0 ? View.VISIBLE : View.GONE);
        mDisplayTable.render(state.displays, state.desktopDisplays, state.shellReady,
                state.sessionOperationInProgress || state.displayOperation,
                state.externalOutputControlAvailable, state.tasks);
        mConnectWirelessDisplay.setEnabled(state.wirelessConnectionUiAvailable
                && !state.sessionOperationInProgress
                && !state.displayOperation);
        final boolean busy = state.sessionOperationInProgress || state.displayOperation;
        mCreateDisplay.setEnabled(state.shellReady && !busy);
        final int inputDisplay = MagicDeskRuntime.inputDisplayId();
        mReleaseInput.setEnabled(state.shellReady && !busy && inputDisplay >= 0);
        mTouchpad.setEnabled(PhoneTouchpadController.canOpen());
    }

    static boolean canCloseDesktop(
            final boolean desktopSessionActive,
            final boolean shellReady,
            final boolean operationInProgress) {
        return desktopSessionActive && shellReady && !operationInProgress;
    }

    private View createHeader() {
        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        final ImageView icon = new ImageView(mActivity);
        icon.setImageResource(R.drawable.ic_magicdesk);
        header.addView(icon, new LinearLayout.LayoutParams(dp(36), dp(36)));

        final LinearLayout titleBlock = new LinearLayout(mActivity);
        titleBlock.setOrientation(LinearLayout.VERTICAL);
        titleBlock.setPadding(dp(12), 0, 0, 0);

        final TextView title = new TextView(mActivity);
        title.setText(R.string.app_name);
        UiAppearance.text(title, TEXT);
        title.setTextSize(20);
        title.setMaxLines(1);
        title.setAutoSizeTextTypeUniformWithConfiguration(14, 20, 1,
                android.util.TypedValue.COMPLEX_UNIT_SP);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleBlock.addView(title);

        final TextView subtitle = new TextView(mActivity);
        subtitle.setText(BuildConfig.VERSION_NAME);
        UiAppearance.text(subtitle, MUTED);
        subtitle.setTextSize(13);
        titleBlock.addView(subtitle);

        header.addView(titleBlock, new LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1));
        final ImageButton terminals = mUi.menuIconButton(
                R.drawable.ic_file_console, R.string.terminal_sessions);
        terminals.setOnClickListener(view -> TerminalSessionsDialog.showDropdown(mActivity, view));
        terminals.setOnLongClickListener(view -> { mActions.openGraphics(); return true; });
        header.addView(terminals, new LinearLayout.LayoutParams(dp(48), dp(48)));
        final ImageButton blackScreen = mUi.menuIconButton(
                R.drawable.ic_phone_screen_off, R.string.black_screen);
        blackScreen.setTooltipText(mActivity.getString(R.string.black_screen_hint));
        blackScreen.setOnClickListener(view -> mActions.openBlackScreen());
        blackScreen.setOnLongClickListener(view -> { mActions.showScreenPowerOptions(); return true; });
        header.addView(blackScreen, new LinearLayout.LayoutParams(dp(48), dp(48)));
        final ImageButton settings = mUi.menuIconButton(
                R.drawable.ic_settings, R.string.action_settings);
        settings.setOnClickListener(view -> mActions.openSettings());
        header.addView(settings, new LinearLayout.LayoutParams(dp(48), dp(48)));
        return header;
    }

    private void addStatus(final LinearLayout parent) {
        mStatus = statusText(TEXT, 14, true);
        mProcessLimit = integrationButton(R.string.child_process_title);
        mProcessLimit.setOnClickListener(v -> IntegrationStatusDialogs.showProcessLimit(mActivity));
        final LinearLayout summary = new LinearLayout(mActivity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                mStatus.measure(unspecified, unspecified);
                mProcessLimit.measure(unspecified, unspecified);
                boolean stacked = mStatus.getMeasuredWidth() + mProcessLimit.getMeasuredWidth() + dp(8)
                        > MeasureSpec.getSize(widthSpec);
                setOrientation(stacked ? VERTICAL : HORIZONTAL);
                LayoutParams label = (LayoutParams) mStatus.getLayoutParams();
                label.width = stacked ? LayoutParams.MATCH_PARENT : 0;
                label.weight = stacked ? 0 : 1;
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        summary.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        summary.addView(mStatus, fullWidthWrapParams(0));
        summary.addView(mProcessLimit, new LinearLayout.LayoutParams(-2, -2));
        parent.addView(summary, fullWidthWrapParams(0));

        final LinearLayout integrations = new LinearLayout(mActivity);
        integrations.setOrientation(LinearLayout.HORIZONTAL);
        integrations.setGravity(Gravity.CENTER_VERTICAL);
        mRuntime = integrationButton(R.string.control_access_title);
        mRuntime.setOnClickListener(view -> mActions.showAccessInfo());
        mTermux = integrationButton(R.string.console_shell_termux);
        mTermux.setOnClickListener(view -> mActions.showTermuxInfo());
        mDesktop = integrationButton(R.string.control_desktop_title);
        mDesktop.setOnClickListener(view -> mActions.showDesktopInfo());
        for (Button chip : new Button[] {mRuntime, mTermux, mDesktop}) {
            final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            params.setMargins(dp(3), 0, dp(3), 0);
            integrations.addView(chip, params);
        }
        parent.addView(integrations, fullWidthWrapParams(dp(4)));
    }

    void refreshProcessLimit() {
        Boolean disabled = SystemChildProcessSetting.disabledOrUnknown(mActivity);
        mProcessLimit.setText(IntegrationStatusDialogs.processLimitLabel(mActivity, disabled));
        UiAppearance.text(mProcessLimit, disabled == null ? MUTED : disabled ? UiColor.SUCCESS : UiColor.ATTENTION);
    }

    private Button integrationButton(final int title) {
        final Button button = mUi.menuItem(title, TEXT);
        button.setTextSize(14);
        UiAppearance.text(button, ACCENT);
        button.setSingleLine(false);
        button.setMaxLines(3);
        button.setEllipsize(null);
        button.setMinHeight(dp(40));
        mUi.chip(button);
        return button;
    }

    private void addDesktopActions(final LinearLayout parent) {
        final LinearLayout displays = mUi.card(R.string.display_selector);
        mDisplaysCard = displays;
        mDisplayTable = new DisplayTableView(mActivity, mUi, mActions, displays);
        parent.addView(displays, cardParams());

        final LinearLayout applications = mUi.card(R.string.control_section_tools);
        final GridLayout applicationActions = actionGrid();
        mLocalApps = mUi.controlAction(R.string.section_apps, R.drawable.ic_sections, TEXT);
        mLocalApps.setOnClickListener(view -> mActions.openApplications(null));
        addGridAction(applicationActions, mLocalApps);
        final Button installLinux = mUi.controlAction(R.string.linux_install_title, R.drawable.ic_linux_install, TEXT);
        installLinux.setOnClickListener(view -> mActions.openLinuxInstaller());
        addGridAction(applicationActions, installLinux);
        applications.addView(applicationActions, fullWidthWrapParams(0));
        parent.addView(applications, cardParams());

        final LinearLayout tools = mUi.card(R.string.section_tools);
        final GridLayout sessionActions = actionGrid();

        mConnectWirelessDisplay = mUi.controlAction(
                R.string.action_connect_wireless_display, R.drawable.ic_cast, TEXT);
        mConnectWirelessDisplay.setOnClickListener(view -> mActions.openWirelessSettings());
        addGridAction(sessionActions, mConnectWirelessDisplay);
        mCreateDisplay = mUi.controlAction(R.string.display_create, R.drawable.ic_add, TEXT);
        mCreateDisplay.setOnClickListener(view -> mDisplayTable.showCreationDialog());
        addGridAction(sessionActions, mCreateDisplay);

        mTouchpad = mUi.controlAction(
                R.string.action_open_touchpad, R.drawable.ic_touchpad, TEXT);
        mTouchpad.setOnClickListener(view -> mActions.openTouchpad());
        addGridAction(sessionActions, mTouchpad);
        mReleaseInput = mUi.controlAction(R.string.display_release_input, R.drawable.ic_close, TEXT);
        mReleaseInput.setOnClickListener(view -> mActions.releaseInput());
        addGridAction(sessionActions, mReleaseInput);


        tools.addView(sessionActions, fullWidthWrapParams(0));
        parent.addView(tools, cardParams());
    }

    private LinearLayout.LayoutParams cardParams() {
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, 0, 0, dp(12));
        return params;
    }

    private void addSystemActions(final LinearLayout parent) {
        final Button exit = mUi.controlAction(R.string.action_exit, R.drawable.ic_exit, DANGER);
        exit.setOnClickListener(view -> confirmExit());
        parent.addView(exit, fullWidthActionParams());
    }

    private void confirmExit() {
        UiDialogs.builder(mActivity)
                .setTitle(R.string.action_exit)
                .setMessage(R.string.confirm_exit_magicdesk)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.action_exit, (dialog, which) -> mActions.exitMagicDesk())
                .show();
    }

    private View centered(final View view) {
        return new UiContentColumn(view, 900);
    }

    private TextView statusText(
            final UiColor color, final int size, final boolean bold) {
        final TextView text = new TextView(mActivity);
        UiAppearance.text(text, color);
        text.setTextSize(size);
        if (bold) {
            text.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return text;
    }

    private GridLayout actionGrid() {
        final GridLayout grid = new GridLayout(mActivity);
        grid.setColumnCount(2);
        return grid;
    }

    private void addGridAction(final GridLayout grid, final Button button) {
        final GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = 0;
        params.height = dp(ACTION_HEIGHT_DP);
        params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        params.rowSpec = GridLayout.spec(GridLayout.UNDEFINED, GridLayout.FILL);
        params.setMargins(dp(3), dp(3), dp(3), dp(3));
        grid.addView(button, params);
    }

    private LinearLayout.LayoutParams fullWidthActionParams() {
        final LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(ACTION_HEIGHT_DP));
        params.setMargins(dp(3), dp(3), dp(3), dp(3));
        return params;
    }

    private LinearLayout.LayoutParams fullWidthWrapParams(
            final int topMargin) {
        final LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, topMargin, 0, 0);
        return params;
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }
}
