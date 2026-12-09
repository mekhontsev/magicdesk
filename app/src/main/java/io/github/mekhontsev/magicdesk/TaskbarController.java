package io.github.mekhontsev.magicdesk;

import android.content.Intent;
import android.os.BatteryManager;
import android.view.DragAndDropPermissions;
import android.view.DragEvent;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import static io.github.mekhontsev.magicdesk.ShellComposition.Kind;

final class TaskbarController {
    enum ContextArea {
        NONE,
        START,
        BLANK,
        ACTION
    }

    private final DesktopShellActivity mActivity;
    private final DesktopUiFactory mUi;
    private final ContentRequestScope mContentRequests =
            AndroidDesktopActionDispatcher.createContentScope();

    private final LinkedHashMap<String, PanelView> mPanels = new LinkedHashMap<>();
    private boolean mCreated;
    private final EnumMap<Kind, View> mComponents = new EnumMap<>(Kind.class);
    private final EnumMap<Kind, Integer> mNaturalWidths = new EnumMap<>(Kind.class);
    private TextClock mClock;
    private ShellComposition.Clock mClockPresentation;
    private java.util.Locale mClockLocale;
    private final TaskbarStatusIndicators mStatusIndicators;
    private boolean mPhoneActionVisible;
    private Button mStartButton;
    private LinearLayout mPins;
    private FrameLayout mTaskViewport;
    private boolean mTasksVertical;
    private TextView mKeyboardLayout;
    private ImageView mKeyboardSymbol;
    private final InputMethodMenuController mInputMethodMenu;
    private final TaskbarOverflowController mOverflow;
    private TextView mBatteryStatus;
    private final UiBatteryDrawable mBatteryIcon = new UiBatteryDrawable();
    private LinearLayout mStatusCluster;
    private final EnumMap<ShellComposition.StatusItem, View> mStatusViews =
            new EnumMap<>(ShellComposition.StatusItem.class);
    private final TaskbarTrayController mTray;
    private final List<TaskbarTrayController.Item> mTrayItems = new ArrayList<>();
    /** Linux applications' tray icons, in their registry's order, before Android's indicators. */
    private final List<TaskbarTrayController.Item> mLinuxItems = new ArrayList<>();
    private final Map<LinuxTray.Key, ImageButton> mLinuxButtons = new LinkedHashMap<>();
    private final Map<LinuxTray.Key, android.graphics.Bitmap> mLinuxImages = new java.util.HashMap<>();
    private final Runnable mLinuxTrayChanged = this::onLinuxTrayChanged;
    private ImageButton mTrayOverflow;
    private ImageButton mControlCenterButton;
    private ImageButton mPhoneScreenButton;
    private Intent mLastBatteryIntent;
    private boolean mChargeSeparationEnabled;
    private final LinkedHashMap<Integer, TaskRepository.TaskEntry> mOrderedTasks = new LinkedHashMap<>();
    private int mItemCount;
    private final Runnable mAppearanceChanged = this::applyAppearance;

    TaskbarController(
            final DesktopShellActivity activity,
            final DesktopUiFactory ui) {
        mActivity = activity;
        mUi = ui;
        mInputMethodMenu = new InputMethodMenuController(activity, ui);
        mStatusIndicators = new TaskbarStatusIndicators(activity);
        mOverflow = new TaskbarOverflowController(
                activity, ui, this::activate);
        mTray = new TaskbarTrayController(activity, ui, this::trayItems, () -> {
            applyAppearance();
            mActivity.onTaskbarContentChanged();
        });
    }

    private LinearLayout createPanelContainer() {
        final LinearLayout taskbar = new LinearLayout(mActivity) {
            private final int mTouchSlop = ViewConfiguration.get(
                    mActivity).getScaledTouchSlop();
            private float mBlankDownX;
            private float mBlankDownY;
            private boolean mBlankLongPressPending;
            private final Runnable mBlankLongPress = () -> {
                if (!mBlankLongPressPending) {
                    return;
                }
                mBlankLongPressPending = false;
                mActivity.captureInteractionStackForPanel();
                mActivity.showTaskbarContextMenu(mBlankDownX, mBlankDownY);
            };

            @Override
            public boolean dispatchTouchEvent(final MotionEvent event) {
                final int action = event.getActionMasked();
                if (mActivity.handleDesktopMouseTouchEvent(event, true)) {
                    cancelBlankLongPress();
                    return true;
                }
                if (action == MotionEvent.ACTION_DOWN) {
                    cancelBlankLongPress();
                    if (!isActionAt(this, event.getX(), event.getY())) {
                        mActivity.hideAllPanels();
                        mActivity.clearInteractionVisibleTasks();
                        mBlankDownX = event.getRawX();
                        mBlankDownY = event.getRawY();
                        mBlankLongPressPending = true;
                        postDelayed(
                                mBlankLongPress,
                                ViewConfiguration.getLongPressTimeout());
                    }
                } else if (action == MotionEvent.ACTION_MOVE
                        && mBlankLongPressPending
                        && (Math.abs(event.getRawX() - mBlankDownX) > mTouchSlop
                                || Math.abs(event.getRawY() - mBlankDownY)
                                        > mTouchSlop)) {
                    cancelBlankLongPress();
                } else if (action == MotionEvent.ACTION_UP
                        || action == MotionEvent.ACTION_CANCEL) {
                    cancelBlankLongPress();
                }
                return super.dispatchTouchEvent(event);
            }

            @Override
            public boolean dispatchGenericMotionEvent(
                    final MotionEvent event) {
                if (mActivity.handleDesktopMouseGenericEvent(event, true)) {
                    return true;
                }
                return super.dispatchGenericMotionEvent(event);
            }

            @Override
            protected void onDetachedFromWindow() {
                cancelBlankLongPress();
                super.onDetachedFromWindow();
            }

            private void cancelBlankLongPress() {
                mBlankLongPressPending = false;
                removeCallbacks(mBlankLongPress);
            }
        };
        taskbar.setOrientation(LinearLayout.HORIZONTAL);
        taskbar.setGravity(Gravity.CENTER_VERTICAL);
        taskbar.setPadding(
                desktopDp(10, 4),
                desktopDp(8, 4),
                desktopDp(10, 4),
                desktopDp(8, 4));
        return taskbar;
    }

    void create() {
        final LinearLayout taskbar = new LinearLayout(mActivity);

        final Button start = mUi.actionButton(
                R.string.action_start,
                UiColor.ACCENT);
        start.setTextSize(14);
        UiAppearance.component(start, ShellControls.Role.PANEL_BUTTON);
        start.setPadding(mUi.dp(4), 0, mUi.dp(4), 0);
        start.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        start.setAllCaps(false);
        start.setContentDescription(mActivity.getString(R.string.action_start));
        start.setTooltipText(mActivity.getString(R.string.action_start));
        start.setOnClickListener(view -> mActivity.toggleStartMenu());
        start.setOnLongClickListener(view -> {
            final int[] location = new int[2];
            view.getLocationOnScreen(location);
            mActivity.captureInteractionStackForPanel();
            mActivity.showStartButtonContextMenu(
                    location[0] + view.getWidth() / 2f,
                    location[1] + view.getHeight() / 2f);
            return true;
        });
        mActivity.registerAutomationUiElement(
                start, "taskbar.start", "button",
                mActivity.getString(R.string.action_start));
        mStartButton = start;
        start.setSingleLine(true);
        start.setEllipsize(android.text.TextUtils.TruncateAt.END);
        start.setAutoSizeTextTypeUniformWithConfiguration(8, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        addComponent(taskbar, Kind.START, start, new LinearLayout.LayoutParams(
                desktopDp(108, 72),
                LinearLayout.LayoutParams.MATCH_PARENT));

        final FrameLayout taskScroll = new FrameLayout(mActivity);
        taskScroll.addOnLayoutChangeListener((view,
                left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> {
            if ((right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) && mPins != null) {
                renderPins(mActivity.getLauncherApps());
            }
        });
        mTaskViewport = taskScroll;
        mPins = new LinearLayout(mActivity);
        mPins.setOrientation(LinearLayout.HORIZONTAL);
        mPins.setGravity(Gravity.CENTER_VERTICAL);
        taskScroll.addView(mPins, new FrameLayout.LayoutParams(-1, -1));
        final LinearLayout.LayoutParams pinsParams =
                new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
        pinsParams.setMargins(
                desktopDp(10, 4), 0, desktopDp(10, 4), 0);
        addComponent(taskbar, Kind.TASKS, taskScroll, pinsParams);

        final ImageButton showDesktop = taskbarButton(
                R.drawable.ic_show_desktop,
                R.string.action_show_desktop);
        showDesktop.setOnClickListener(view ->
                mActivity.toggleDesktopWorkspace());
        mActivity.registerAutomationUiElement(
                showDesktop, "taskbar.show_desktop", "button",
                mActivity.getString(R.string.action_show_desktop));
        addButton(taskbar, Kind.SHOW_DESKTOP, showDesktop);

        final ImageButton taskOverview = taskbarButton(
                R.drawable.ic_task_overview,
                R.string.action_open_tasks);
        taskOverview.setOnClickListener(view ->
                mActivity.toggleTaskOverview());
        mActivity.registerAutomationUiElement(
                taskOverview, "taskbar.open_tasks", "button",
                mActivity.getString(R.string.action_open_tasks));
        addButton(taskbar, Kind.OPEN_TASKS, taskOverview);

        final View notifications =
                mActivity.notifications().createTaskbarButton(
                        mActivity.isCompactDesktopPreview());
        addComponent(taskbar, Kind.NOTIFICATIONS, notifications,
                new LinearLayout.LayoutParams(
                        desktopDp(46, 38),
                        LinearLayout.LayoutParams.MATCH_PARENT));

        mKeyboardLayout = new TextView(mActivity);
        UiAppearance.text(mKeyboardLayout, UiColor.TEXT);
        mKeyboardLayout.setTextSize(
                mActivity.isCompactDesktopPreview() ? 11 : 13);
        mKeyboardLayout.setAutoSizeTextTypeUniformWithConfiguration(
                8,
                mActivity.isCompactDesktopPreview() ? 11 : 13,
                1,
                android.util.TypedValue.COMPLEX_UNIT_SP);
        mKeyboardLayout.setTypeface(
                android.graphics.Typeface.DEFAULT_BOLD);
        mKeyboardLayout.setGravity(Gravity.CENTER);
        final FrameLayout layoutButton = new FrameLayout(mActivity);
        layoutButton.setClickable(true);
        layoutButton.setFocusable(true);
        mKeyboardLayout.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        layoutButton.addView(mKeyboardLayout, new FrameLayout.LayoutParams(-1, -1));
        mKeyboardSymbol = new ImageView(mActivity);
        UiAppearance.icon(mKeyboardSymbol, R.drawable.ic_keyboard, UiColor.TEXT);
        mKeyboardSymbol.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        layoutButton.addView(mKeyboardSymbol, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        UiAppearance.component(layoutButton, ShellControls.Role.PANEL_BUTTON);
        layoutButton.setOnClickListener(mInputMethodMenu::toggle);
        layoutButton.setEnabled(
                ShellAccess.isReady());
        addComponent(taskbar, Kind.KEYBOARD_LAYOUT, layoutButton, new LinearLayout.LayoutParams(
                desktopDp(48, 38),
                LinearLayout.LayoutParams.MATCH_PARENT));
        if (mActivity.isCompactDesktopPreview()) {
            layoutButton.setVisibility(View.GONE);
        }
        mActivity.registerAutomationUiElement(
                layoutButton, "taskbar.keyboard_layout", "button",
                mActivity.getString(R.string.keyboard_layout_description,
                        ""));

        mPhoneScreenButton = taskbarButton(
                R.drawable.ic_phone_screen_off,
                R.string.tooltip_phone_screen);
        mPhoneScreenButton.setOnClickListener(view ->
                mActivity.togglePhoneScreen());
        mPhoneScreenButton.setEnabled(false);
        addButton(taskbar, Kind.PHONE_SCREEN, mPhoneScreenButton);
        if (mActivity.isCompactDesktopPreview()
                || mActivity.getCurrentDisplayId() == Display.DEFAULT_DISPLAY) {
            mPhoneScreenButton.setVisibility(View.GONE);
        }
        mActivity.registerAutomationUiElement(
                mPhoneScreenButton, "taskbar.phone_screen", "button",
                mActivity.getString(R.string.tooltip_phone_screen));

        final ImageButton network = statusButton(R.drawable.ic_network_off, R.string.appearance_network,
                "taskbar.network", ControlCenterController.Page.WIFI);
        final ImageButton volume = statusButton(R.drawable.ic_volume, R.string.appearance_volume,
                "taskbar.volume", ControlCenterController.Page.VOLUME);
        volume.setOnGenericMotionListener((view, event) -> {
            if (event.getActionMasked() != android.view.MotionEvent.ACTION_SCROLL) return false;
            final float delta = event.getAxisValue(android.view.MotionEvent.AXIS_VSCROLL);
            mStatusIndicators.adjustVolume(delta > 0 ? 1 : delta < 0 ? -1 : 0);
            return delta != 0;
        });
        final ImageButton signal = statusButton(R.drawable.ic_signal_cellular_0, R.string.appearance_signal,
                "taskbar.signal", ControlCenterController.Page.CELLULAR);
        final ImageButton bluetooth = statusButton(R.drawable.ic_bluetooth, R.string.appearance_bluetooth,
                "taskbar.bluetooth", ControlCenterController.Page.BLUETOOTH);

        mBatteryStatus = new TextView(mActivity);
        UiAppearance.text(mBatteryStatus, UiColor.MUTED);
        mBatteryStatus.setTextSize(
                mActivity.isCompactDesktopPreview() ? 10 : 12);
        mBatteryStatus.setGravity(Gravity.CENTER);
        mBatteryStatus.setSingleLine(true);
        mBatteryStatus.setClickable(true);
        mBatteryStatus.setFocusable(true);
        UiAppearance.component(mBatteryStatus, ShellControls.Role.PANEL_BUTTON);
        mBatteryStatus.setOnClickListener(view -> mActivity.toggleTrayPanel(ControlCenterController.Page.BATTERY, view));
        mActivity.registerAutomationUiElement(
                mBatteryStatus, "taskbar.battery", "button",
                mActivity.getString(R.string.battery_status_unknown));

        mStatusCluster = new LinearLayout(mActivity);
        mStatusCluster.setGravity(Gravity.CENTER);
        mStatusViews.put(ShellComposition.StatusItem.NETWORK, network);
        mStatusViews.put(ShellComposition.StatusItem.SIGNAL, signal);
        mStatusViews.put(ShellComposition.StatusItem.BLUETOOTH, bluetooth);
        mStatusViews.put(ShellComposition.StatusItem.VOLUME, volume);
        mStatusViews.put(ShellComposition.StatusItem.BATTERY, mBatteryStatus);
        mTrayItems.clear();
        mTrayItems.add(systemTrayItem(ShellComposition.StatusItem.NETWORK, network, ControlCenterController.Page.WIFI));
        mTrayItems.add(systemTrayItem(ShellComposition.StatusItem.SIGNAL, signal, ControlCenterController.Page.CELLULAR));
        mTrayItems.add(systemTrayItem(ShellComposition.StatusItem.BLUETOOTH, bluetooth, ControlCenterController.Page.BLUETOOTH));
        mTrayItems.add(systemTrayItem(ShellComposition.StatusItem.VOLUME, volume, ControlCenterController.Page.VOLUME));
        mTrayItems.add(systemTrayItem(ShellComposition.StatusItem.BATTERY, mBatteryStatus, ControlCenterController.Page.BATTERY));
        for (var item : mTrayItems) mActivity.registerActionsContextTarget(item.view(), () -> mTray.menu(item));
        mTrayOverflow = mTray.createOverflowButton(mActivity.isCompactDesktopPreview());
        mControlCenterButton = mTray.createControlCenterButton(mActivity.isCompactDesktopPreview());
        mActivity.registerAutomationUiElement(mStatusCluster, "taskbar.status", "group",
                mActivity.getString(R.string.control_center_title));
        addComponent(taskbar, Kind.STATUS, mStatusCluster, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
        mStatusIndicators.attach(network, volume, bluetooth, signal, () -> {
            applyAppearance();
            mActivity.onTaskbarContentChanged();
            mTray.refresh();
        }, () -> { });

        final TextClock clock = new TextClock(mActivity);
        mClock = clock;
        mClockPresentation = null;
        applyClockFormat(ShellComposition.Clock.TIME);
        UiAppearance.text(clock, UiColor.TEXT);
        clock.setTextSize(mActivity.isCompactDesktopPreview() ? 12 : 16);
        clock.setSingleLine(true);
        clock.setEllipsize(android.text.TextUtils.TruncateAt.END);
        clock.setAutoSizeTextTypeUniformWithConfiguration(8, mActivity.isCompactDesktopPreview() ? 12 : 16,
                1, android.util.TypedValue.COMPLEX_UNIT_SP);
        clock.setGravity(Gravity.CENTER);
        clock.setClickable(true);
        clock.setFocusable(true);
        UiAppearance.component(clock, ShellControls.Role.PANEL_BUTTON);
        clock.setContentDescription(
                mActivity.getString(R.string.action_calendar));
        clock.setTooltipText(mActivity.getString(R.string.action_calendar));
        clock.setOnClickListener(view -> mActivity.toggleCalendarPanel());
        mActivity.registerAutomationUiElement(
                clock, "taskbar.clock", "button",
                mActivity.getString(R.string.action_calendar));
        addComponent(taskbar, Kind.CLOCK, clock, new LinearLayout.LayoutParams(
                desktopDp(72, 50),
                LinearLayout.LayoutParams.MATCH_PARENT));
        taskbar.removeAllViews();
        mCreated = true;
        AppearanceStore.listen(mAppearanceChanged);
        LinuxTray.listen(mLinuxTrayChanged);
        syncLinuxTray();
        applyAppearance();
    }

    /** TextClock picks the 12- or 24-hour pattern from Android's setting; both follow the locale. */
    private void applyClockFormat(ShellComposition.Clock format) {
        final java.util.Locale locale = mActivity.getResources().getConfiguration().getLocales().get(0);
        if (format == mClockPresentation && locale.equals(mClockLocale)) return;
        mClockPresentation = format;
        mClockLocale = locale;
        final boolean stacked = format == ShellComposition.Clock.STACKED;
        mClock.setSingleLine(!stacked);
        mClock.setMaxLines(stacked ? 2 : 1);
        mClock.setLineSpacing(0, stacked ? 0.9f : 1f);
        mClock.setFormat12Hour(clockPattern(format, locale, false));
        mClock.setFormat24Hour(clockPattern(format, locale, true));
    }

    private static String clockPattern(ShellComposition.Clock format, java.util.Locale locale, boolean hours24) {
        final String time = hours24 ? "Hm" : "hm";
        if (format == ShellComposition.Clock.STACKED) {
            return android.text.format.DateFormat.getBestDateTimePattern(locale, time) + "\n"
                    + android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEMMMd");
        }
        return android.text.format.DateFormat.getBestDateTimePattern(locale, switch (format) {
            case TIME -> time;
            case DATE -> "EEEMMMd";
            default -> "MMMd" + time;
        });
    }

    void release() {
        mLinuxItems.clear();
        mLinuxButtons.clear();
        mLinuxImages.clear();
        mCreated = false;
        mPanels.clear();
        mOrderedTasks.clear();
        mComponents.clear(); mNaturalWidths.clear(); mClock = null;
        mClockPresentation = null;
        mStartButton = null;
        mPins = null;
        mTaskViewport = null;
        mKeyboardLayout = null;
        mKeyboardSymbol = null;
        mBatteryStatus = null;
        mStatusCluster = null;
        mStatusViews.clear();
        mTrayItems.clear();
        mTrayOverflow = null;
        mControlCenterButton = null;
        mPhoneScreenButton = null;
        ResourceCleanup.run(() -> AppearanceStore.unlisten(mAppearanceChanged),
                () -> LinuxTray.unlisten(mLinuxTrayChanged), mContentRequests::close,
                mOverflow::release, mInputMethodMenu::release, mStatusIndicators::release, mTray::release);
    }

    void setVisible(final boolean visible) {
        final DesktopTaskbarHost taskbarHost = mActivity.taskbarHost();
        if (taskbarHost != null && mCreated) {
            taskbarHost.setPresented(visible);
        }
    }

    void setPhoneScreenActionEnabled(final boolean enabled) {
        if (mPhoneScreenButton != null) {
            mPhoneScreenButton.setEnabled(enabled);
        }
    }

    private long mRenderedPinRevision;

    void refreshPublishedPins(long revision, List<AppItem> apps) {
        if (revision != mRenderedPinRevision) renderPins(apps);
    }

    void renderPins(final List<AppItem> apps) {
        if (mPins == null) {
            return;
        }
        mPins.removeAllViews();
        mRenderedPinRevision = DesktopStateStore.publication().pins();
        final List<TaskbarOverflowController.Entry> items =
                collectTaskbarItems(apps);
        if (mItemCount != items.size()) {
            mItemCount = items.size();
            for (var panel : mPanels.values()) panel.allocate();
            mActivity.onTaskbarContentChanged();
        }
        final int itemWidth = taskItemExtent();
        final int availableWidth = mTaskViewport == null
                ? 0 : mTasksVertical ? mTaskViewport.getHeight() : mTaskViewport.getWidth();
        final int visibleCount = TaskbarOverflowPolicy.visibleItemCount(
                items.size(), availableWidth, itemWidth);
        mOverflow.setItems(items.subList(visibleCount, items.size()));
        for (int index = 0; index < visibleCount; index++) {
            addPin(items.get(index));
        }
        if (visibleCount < items.size()) {
            addOverflowButton();
        }
    }

    View panelView(String id) { final var panel = mPanels.get(id); return panel == null ? null : panel.root; }
    int minimumLength(ShellPanel panel) { return contentLength(panel, false); }
    int preferredLength(ShellPanel panel) { return contentLength(panel, true); }

    /** The Control Center button in the status component; null before the taskbar is created. */
    View controlCenterButton() { return mControlCenterButton; }

    private int contentLength(ShellPanel panel, boolean preferred) {
        int width = 2 * panelPadding(panel);
        for (var item : panel.components()) {
            if (!componentVisible(item)) continue;
            width += componentLength(item, panel);
            if (preferred && item.type() == Kind.TASKS && item.widthDp() == 0) {
                width += dp(metrics(panel).itemExtent()) * Math.max(0, mItemCount - 1);
            }
        }
        return width;
    }

    private void applyAppearance() {
        if (!mCreated) return;
        var definitions = AppearanceStore.current(mActivity).composition().panels();
        var ids = definitions.stream().map(ShellPanel::id).toList();
        mPanels.keySet().removeIf(id -> !ids.contains(id));
        // Detach only moved/removed components, preserving live controls and their service bindings.
        for (var entry : mComponents.entrySet()) {
            var destination = definitions.stream().filter(p -> p.components().stream().anyMatch(c -> c.type() == entry.getKey()))
                    .findFirst().orElse(null);
            var host = destination == null ? null : mPanels.get(destination.id());
            if (entry.getValue().getParent() instanceof ViewGroup current && (host == null || current != host.row)) {
                current.removeView(entry.getValue());
            }
        }
        for (int i = 0; i < definitions.size(); i++) {
            ShellPanel definition = definitions.get(i);
            PanelView panel = mPanels.computeIfAbsent(definition.id(), id -> new PanelView());
            panel.update(definition);
            mActivity.registerAutomationUiElement(panel.root, i == 0 ? "taskbar" : "shell.panel." + definition.id(),
                    "taskbar", definition.id());
        }
        updateStatusSubscriptions();
        renderPins(mActivity.getLauncherApps());
        if (mLastBatteryIntent != null) updateBattery(mLastBatteryIntent);
        mActivity.onTaskbarContentChanged();
    }

    /** Only a status component on a panel observes Android's state. */
    private void updateStatusSubscriptions() {
        if (mCreated) mStatusIndicators.show(componentOnPanel(Kind.STATUS));
    }

    private boolean componentOnPanel(Kind kind) {
        var view = mComponents.get(kind);
        return view.getParent() != null && view.getVisibility() == View.VISIBLE;
    }

    private ShellPanelMetrics metrics(ShellPanel panel) { return ShellPanelMetrics.resolve(panel.style(), mActivity.isCompactDesktopPreview()); }
    private int panelPadding(ShellPanel panel) { return dp(metrics(panel).padding()); }
    private ShellPanel taskPanel() { return AppearanceStore.current(mActivity).composition().panelFor(Kind.TASKS); }
    private int taskItemExtent() { return dp(metrics(taskPanel()).itemExtent()); }
    private ShellComposition.Component component(Kind kind) {
        return AppearanceStore.current(mActivity).composition().panels().stream().flatMap(p -> p.components().stream())
                .filter(c -> c.type() == kind).findFirst().orElse(ShellComposition.Component.of(kind));
    }

    private boolean componentVisible(ShellComposition.Component item) {
        final var metrics = mActivity.getResources().getDisplayMetrics();
        return item.visible(mActivity.isCompactDesktopPreview(), mActivity.getCurrentDisplayId() != Display.DEFAULT_DISPLAY,
                Math.round(metrics.widthPixels / metrics.density))
                && (item.type() != Kind.PHONE_SCREEN || mPhoneActionVisible);
    }

    /** Present and not moved to hidden icons. */
    private boolean statusItemVisible(ShellComposition.StatusItem item) {
        if (!statusItemPresent(item)) return false;
        for (var entry : mTrayItems) if (entry.view() == mStatusViews.get(item)) return !mTray.hidden(entry);
        return true;
    }

    private boolean statusItemPresent(ShellComposition.StatusItem item) {
        return switch (item) {
            case BLUETOOTH -> mStatusIndicators.bluetoothVisible();
            case SIGNAL -> mStatusIndicators.signalVisible();
            default -> true;
        };
    }

    private TaskbarTrayController.Item systemTrayItem(ShellComposition.StatusItem status, View view,
            ControlCenterController.Page page) {
        return new TaskbarTrayController.Item(status.name().toLowerCase(java.util.Locale.ROOT), view, false,
                () -> statusItemPresent(status),
                () -> {
                    final CharSequence description = view.getContentDescription();
                    return description == null || description.length() == 0
                            ? mActivity.getString(statusTitle(status)) : description;
                },
                () -> UiAppearance.symbol(mActivity, trayIcon(status), UiColor.TEXT),
                anchor -> mActivity.toggleTrayPanel(page, anchor),
                () -> systemTrayMenu(status));
    }

    private static int statusTitle(ShellComposition.StatusItem status) {
        return switch (status) {
            case NETWORK -> R.string.appearance_network;
            case SIGNAL -> R.string.appearance_signal;
            case BLUETOOTH -> R.string.appearance_bluetooth;
            case VOLUME -> R.string.appearance_volume;
            case BATTERY -> R.string.appearance_battery;
        };
    }

    private int trayIcon(ShellComposition.StatusItem status) {
        final SystemControls.Snapshot state = mStatusIndicators.snapshot();
        return switch (status) {
            case NETWORK -> state == null ? R.drawable.ic_network_off : TaskbarStatusIndicators.networkIcon(state.network());
            case SIGNAL -> state == null ? R.drawable.ic_signal_cellular_0 : TaskbarStatusIndicators.signalIcon(state.signalLevel());
            case BLUETOOTH -> R.drawable.ic_bluetooth;
            case VOLUME -> state != null && state.muted() ? R.drawable.ic_volume_off : R.drawable.ic_volume;
            case BATTERY -> R.drawable.ic_battery;
        };
    }

    /** Each indicator's own commands; the tray adds moving it to or from hidden icons. */
    private List<ContextTarget.Entry> systemTrayMenu(ShellComposition.StatusItem status) {
        final ControlCenterController center = mActivity.controlCenter();
        final SystemControls.Snapshot state = mStatusIndicators.snapshot();
        final List<ContextTarget.Entry> entries = new ArrayList<>();
        switch (status) {
            case NETWORK -> {
                switchEntry(entries, SystemControls.Control.WIFI, R.string.control_wifi, state);
                settingsEntry(entries, R.string.control_wifi_settings, () -> center.openSystemSettings(SystemControls.Control.WIFI));
                settingsEntry(entries, R.string.control_network_settings,
                        () -> center.openSystemSettings(SystemControls.Control.MOBILE_DATA));
            }
            case SIGNAL -> {
                switchEntry(entries, SystemControls.Control.MOBILE_DATA, R.string.control_mobile_data, state);
                settingsEntry(entries, R.string.control_network_settings,
                        () -> center.openSystemSettings(SystemControls.Control.MOBILE_DATA));
            }
            case BLUETOOTH -> {
                switchEntry(entries, SystemControls.Control.BLUETOOTH, R.string.control_bluetooth, state);
                settingsEntry(entries, R.string.control_bluetooth_settings,
                        () -> center.openSystemSettings(SystemControls.Control.BLUETOOTH));
            }
            case VOLUME -> {
                settingsEntry(entries, state != null && state.muted() ? R.string.audio_unmute : R.string.audio_mute,
                        () -> SystemControls.get(mActivity).toggleMute());
                settingsEntry(entries, R.string.audio_sound_settings, () -> mActivity.invokeDesktopAction("sound-settings"));
            }
            case BATTERY -> {
                switchEntry(entries, SystemControls.Control.BATTERY_SAVER, R.string.control_battery_saver, state);
                settingsEntry(entries, R.string.control_battery_usage, center::openBatteryUsage);
            }
        }
        return entries;
    }

    private void switchEntry(List<ContextTarget.Entry> entries, SystemControls.Control control, int name,
            SystemControls.Snapshot state) {
        if (SystemControls.get(mActivity).access(control) == SystemControls.Access.UNAVAILABLE) return;
        final boolean on = state != null && state.isOn(control);
        entries.add(new ContextTarget.Entry(mActivity.getString(on ? R.string.control_turn_off : R.string.control_turn_on,
                mActivity.getString(name)), true, () -> mActivity.controlCenter().toggleControl(control)));
    }

    private void settingsEntry(List<ContextTarget.Entry> entries, int label, Runnable action) {
        entries.add(new ContextTarget.Entry(mActivity.getString(label), true, action));
    }

    private int statusItemLength(ShellComposition.StatusItem item, ShellComposition.Component component, ShellPanel panel) {
        var metrics = metrics(panel);
        if (item != ShellComposition.StatusItem.BATTERY || panel.edge().vertical()) return dp(metrics.itemExtent());
        return switch (component.battery()) {
            case ICON -> dp(metrics.itemExtent());
            case BOTH -> dp(metrics.scaled(mActivity.isCompactDesktopPreview() ? 76 : 92));
            case PERCENT -> Math.round(dp(mActivity.isCompactDesktopPreview() ? 44 : 58) * metrics.contentScale());
        };
    }

    private int componentLength(ShellComposition.Component item, ShellPanel panel) {
        if (item.widthDp() != 0) return dp(item.widthDp());
        var metrics = metrics(panel);
        if (item.type() == Kind.TASKS) return dp(metrics.itemExtent());
        if (item.type() == Kind.START && item.label().isEmpty()) return dp(metrics.itemExtent());
        if (item.type() == Kind.SPACER) return 0;
        if (panel.edge().vertical() && item.type() != Kind.STATUS) return dp(metrics.itemExtent());
        if (item.type() == Kind.CLOCK && item.clock() != ShellComposition.Clock.TIME) {
            return dp(metrics.scaled(item.clock() == ShellComposition.Clock.DATE ? 110 : 170));
        }
        if (item.type() == Kind.STATUS) {
            // The Control Center button, and the hidden-icons button while it has icons.
            int length = dp(metrics.itemExtent()) * (mTray.overflowVisible() ? 2 : 1);
            for (var entry : mLinuxItems) if (!mTray.hidden(entry)) length += dp(metrics.itemExtent());
            for (var entry : item.status()) if (statusItemVisible(entry)) length += statusItemLength(entry, item, panel);
            return length;
        }
        if (mComponents.get(item.type()) instanceof ImageButton || item.type() == Kind.NOTIFICATIONS) return dp(metrics.itemExtent());
        return Math.round(mNaturalWidths.getOrDefault(item.type(), 0) * metrics.contentScale());
    }

    private final class PanelView {
        final LinearLayout root = createPanelContainer();
        final FrameLayout row = new FrameLayout(mActivity);
        final List<View> spacers = new ArrayList<>();
        ShellPanel definition;
        Boolean vertical;
        PanelView() {
            root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (r - l != or - ol || b - t != ob - ot) {
                    allocate();
                    updateStatusSubscriptions();
                }
            });
        }
        void update(ShellPanel value) {
            boolean axis = value.edge().vertical();
            if (vertical == null || vertical != axis) {
                if (row.getParent() instanceof ViewGroup parent) parent.removeView(row);
                root.removeAllViews();
                if (axis) {
                    ScrollView scroll = new ScrollView(mActivity); scroll.setVerticalScrollBarEnabled(false); scroll.setFillViewport(true);
                    scroll.addView(row, new FrameLayout.LayoutParams(-1, -2)); root.addView(scroll, new LinearLayout.LayoutParams(-1, -1));
                } else {
                    HorizontalScrollView scroll = new HorizontalScrollView(mActivity); scroll.setHorizontalScrollBarEnabled(false); scroll.setFillViewport(true);
                    scroll.addView(row, new FrameLayout.LayoutParams(-2, -1)); root.addView(scroll, new LinearLayout.LayoutParams(-1, -1));
                }
                vertical = axis;
            }
            definition = value;
            int pad = panelPadding(value); root.setPadding(pad, pad, pad, pad);
            final List<View> ordered = new ArrayList<>();
            int spacer = 0;
            for (var item : value.components()) {
                final View view;
                if (item.type() == Kind.SPACER) {
                    if (spacer == spacers.size()) spacers.add(new View(mActivity));
                    view = spacers.get(spacer++);
                } else view = mComponents.get(item.type());
                ordered.add(view);
                if (view instanceof ImageButton icon) {
                    int inset = dp(metrics(value).iconInset());
                    UiAppearance.componentPadding(icon, inset, inset, inset, inset);
                }
                if (item.type() == Kind.START) {
                    mStartButton.setText(item.label());
                    var icon = UiAppearance.symbol(mActivity, R.drawable.ic_apps, UiColor.TEXT);
                    int size = dp(metrics(value).iconSize());
                    if (axis && !item.label().isEmpty()) size = Math.min(size, dp(24));
                    icon.setBounds(0, 0, size, size);
                    boolean above = axis && !item.label().isEmpty();
                    mStartButton.setCompoundDrawablesRelative(above ? null : icon, above ? icon : null, null, null);
                    mStartButton.setCompoundDrawablePadding(item.label().isEmpty() ? 0 : dp(4));
                }
                if (item.type() == Kind.CLOCK) applyClockFormat(item.clock());
                if (item.type() == Kind.STATUS) layoutStatus(item, value);
                if (item.type() == Kind.TASKS && mTasksVertical != axis) {
                    mTasksVertical = axis;
                    mPins.setOrientation(axis ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
                }
            }
            // Retain Views and their service bindings; reorder only changed positions.
            for (int i = row.getChildCount() - 1; i >= 0; i--) {
                if (!ordered.contains(row.getChildAt(i))) row.removeViewAt(i);
            }
            for (int i = 0; i < ordered.size(); i++) {
                View view = ordered.get(i);
                if (row.indexOfChild(view) == i) continue;
                if (view.getParent() instanceof ViewGroup parent) parent.removeView(view);
                row.addView(view, i, new FrameLayout.LayoutParams(axis ? -1 : 0, axis ? 0 : -1));
            }
            while (spacers.size() > spacer) spacers.remove(spacers.size() - 1);
            allocate();
        }
        void allocate() {
            if (definition == null) return;
            final List<ShellComponentLayout.Slot> slots = new ArrayList<>();
            for (var item : definition.components()) {
                boolean visible = componentVisible(item);
                int minimum = visible ? componentLength(item, definition) : 0;
                int preferred = minimum + (visible && item.type() == Kind.TASKS && item.widthDp() == 0
                        ? dp(metrics(definition).itemExtent()) * Math.max(0, mItemCount - 1) : 0);
                slots.add(new ShellComponentLayout.Slot(minimum, preferred,
                        visible && item.widthDp() == 0 && (item.type() == Kind.TASKS || item.type() == Kind.SPACER), item.group()));
            }
            var layout = ShellComponentLayout.resolve(slots, (vertical ? root.getHeight() : root.getWidth()) - 2 * panelPadding(definition));
            var rowParams = row.getLayoutParams();
            int rowWidth = vertical ? -1 : layout.extent(), rowHeight = vertical ? layout.extent() : -1;
            if (rowParams.width != rowWidth || rowParams.height != rowHeight) {
                rowParams.width = rowWidth; rowParams.height = rowHeight; row.setLayoutParams(rowParams);
            }
            for (int i = 0; i < definition.components().size(); i++) {
                View view = row.getChildAt(i);
                view.setVisibility(componentVisible(definition.components().get(i)) ? View.VISIBLE : View.GONE);
                var params = (FrameLayout.LayoutParams) view.getLayoutParams();
                int width = vertical ? -1 : layout.lengths()[i], height = vertical ? layout.lengths()[i] : -1;
                int left = vertical ? 0 : row.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL
                        ? layout.extent() - layout.offsets()[i] - width : layout.offsets()[i];
                int top = vertical ? layout.offsets()[i] : 0;
                if (params.width != width || params.height != height || params.leftMargin != left || params.topMargin != top) {
                    params.width = width; params.height = height; params.gravity = Gravity.TOP | Gravity.LEFT;
                    params.leftMargin = left; params.topMargin = top; view.setLayoutParams(params);
                }
            }
        }
    }

    private List<TaskbarOverflowController.Entry> collectTaskbarItems(
            final List<AppItem> apps) {
        final List<TaskbarOverflowController.Entry> items = new ArrayList<>();
        final List<AppItem> availableApps = apps == null
                ? new ArrayList<>() : apps;
        final List<AppReference> pinnedApps = DesktopPreferences.taskbarApps();
        final Map<String, RecentApplicationStore.Entry> recipes = DesktopPreferences.taskbarRecipes();
        final Set<Integer> renderedTaskIds = new HashSet<>();
        final List<TaskRepository.TaskEntry> orderedTasks =
                getOrderedTaskbarTasks();

        for (final AppReference reference : pinnedApps) {
            final AppItem app = reference.hostedRecipe.isEmpty()
                    ? LauncherAppRepository.find(availableApps, reference)
                    : hostedPin(reference, recipes.get(reference.hostedRecipe));
            if (app == null) {
                continue;
            }
            final List<TaskRepository.TaskEntry> packageTasks =
                    findTasks(orderedTasks, app);
            if (packageTasks.isEmpty()) {
                items.add(new TaskbarOverflowController.Entry(app, null));
                continue;
            }
            for (final TaskRepository.TaskEntry task : packageTasks) {
                items.add(new TaskbarOverflowController.Entry(BuiltInWindowRegistry.present(mActivity, app, task), task));
                renderedTaskIds.add(Integer.valueOf(task.taskId));
            }
        }

        for (final TaskRepository.TaskEntry task : orderedTasks) {
            if (renderedTaskIds.contains(
                    Integer.valueOf(task.taskId))) {
                continue;
            }
            final AppItem app = mActivity.findOrLoadApp(
                    availableApps, task);
            if (app != null) {
                items.add(new TaskbarOverflowController.Entry(app, task));
            }
        }
        return items;
    }

    /** A pinned hosted application, shown by its own name and icon until one of its windows opens. */
    private AppItem hostedPin(final AppReference reference, final RecentApplicationStore.Entry recipe) {
        if (recipe == null) {
            return null;
        }
        try {
            return new AppItem(mActivity.appProfile(), recipe.shortcut().name,
                    reference.application.packageName, true, AppItem.FULLSCREEN_REASON_NONE,
                    DesktopApplicationIconResolver.resolve(mActivity, recipe.shortcut(), recipe.termuxPackage()),
                    reference.launchTarget()).withReference(reference).withRecipe(recipe);
        } catch (IllegalArgumentException otherProfile) {
            return null;
        }
    }

    /**
     * Pins or unpins an application. Pinning a hosted application stores its {@code recipe};
     * one without a recipe cannot be pinned.
     */
    void setPinned(final AppReference reference, final RecentApplicationStore.Entry recipe,
            final boolean pinned) {
        if (reference == null) {
            return;
        }
        if (!DesktopPreferences.setPinned(reference, recipe, pinned)) {
            mActivity.setFailureStatus(R.string.settings_save_failed);
            return;
        }
        renderPins(mActivity.getLauncherApps());
    }

    private List<TaskRepository.TaskEntry> getOrderedTaskbarTasks() {
        final Set<Integer> liveTaskIds = new HashSet<>();
        for (final TaskRepository.TaskEntry task :
                mActivity.getTaskSnapshot().tasks) {
            if (!mActivity.isTaskbarTask(task)) {
                continue;
            }
            liveTaskIds.add(task.taskId);
            mOrderedTasks.put(task.taskId, task);
        }

        mOrderedTasks.keySet().retainAll(liveTaskIds);
        return new ArrayList<>(mOrderedTasks.values());
    }

    private static List<TaskRepository.TaskEntry> findTasks(
            final List<TaskRepository.TaskEntry> tasks,
            final AppItem app) {
        final List<TaskRepository.TaskEntry> result = new ArrayList<>();
        for (final TaskRepository.TaskEntry task : tasks) {
            if (app.matchesTask(task)) {
                result.add(task);
            }
        }
        return result;
    }

    void updateKeyboardLayout() {
        if (mKeyboardLayout == null) {
            return;
        }
        final var selection = HardwareKeyboardLayoutController.current();
        final String label = selection.code();
        mKeyboardLayout.setText(label);
        mKeyboardSymbol.setVisibility(label.isEmpty() ? View.VISIBLE : View.GONE);
        final String name = selection.name().isEmpty() ? label : selection.name();
        final String description = name.isEmpty() ? mActivity.getString(R.string.appearance_keyboard_layout)
                : mActivity.getString(R.string.keyboard_layout_description, name);
        View button = mComponents.get(Kind.KEYBOARD_LAYOUT);
        button.setContentDescription(description);
        button.setTooltipText(description);
    }

    void updatePhoneScreen(
            final boolean phoneScreenOff,
            final boolean visible,
            final boolean phoneScreenControl) {
        if (mPhoneScreenButton == null) {
            return;
        }
        final int actionResId = phoneScreenOff
                ? R.string.action_phone_screen_on
                : R.string.action_phone_screen_off;
        mPhoneScreenButton.setImageResource(phoneScreenOff
                ? R.drawable.ic_phone_screen_on
                : R.drawable.ic_phone_screen_off);
        UiAppearance.image(mPhoneScreenButton,
                phoneScreenOff
                        ? UiColor.ACCENT
                        : UiColor.TEXT);
        mPhoneScreenButton.setContentDescription(
                mActivity.getString(actionResId));
        mPhoneScreenButton.setTooltipText(
                mActivity.getString(actionResId));
        mPhoneScreenButton.setEnabled(phoneScreenControl);
        mPhoneScreenButton.setAlpha(phoneScreenControl ? 1f : 0.45f);
        if (mPhoneActionVisible != visible) {
            mPhoneActionVisible = visible;
            applyAppearance();
            mActivity.onTaskbarContentChanged();
        }
    }

    /** Privileged-service and shortcut readiness is presented by Control Center's header. */
    void updateSystemStatus(final boolean shortcutsReady) {
        mActivity.controlCenter().setShortcutsReady(shortcutsReady);
    }

    void updateBattery(final Intent battery) {
        if (mBatteryStatus == null || battery == null) {
            return;
        }
        mLastBatteryIntent = battery;
        final int level =
                battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        final int scale =
                battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        final int percent = level < 0 || scale <= 0
                ? -1
                : Math.max(
                        0,
                        Math.min(
                                100,
                                Math.round(level * 100f / scale)));
        final int status = battery.getIntExtra(
                BatteryManager.EXTRA_STATUS,
                BatteryManager.BATTERY_STATUS_UNKNOWN);
        final boolean charging =
                status == BatteryManager.BATTERY_STATUS_CHARGING;
        final boolean full =
                status == BatteryManager.BATTERY_STATUS_FULL;
        var batteryStyle = component(Kind.STATUS).battery();
        var panel = AppearanceStore.current(mActivity).composition().panelFor(Kind.STATUS);
        var size = metrics(panel);
        mBatteryIcon.setPercent(percent);
        final int iconWidth = dp(size.scaled(28)), iconHeight = dp(size.scaled(16));
        mBatteryIcon.setBounds(0, 0, iconWidth, iconHeight);
        boolean aboveText = panel.edge().vertical() && batteryStyle == ShellComposition.Battery.BOTH;
        final String percentText = batteryStyle == ShellComposition.Battery.ICON ? "" : percent < 0
                ? mActivity.getString(R.string.battery_compact_unknown)
                : mActivity.getString(
                        R.string.battery_compact,
                        Integer.valueOf(percent));
        mBatteryStatus.setCompoundDrawablesRelative(null, aboveText ? mBatteryIcon : null, null, null);
        mBatteryStatus.setCompoundDrawablePadding(dp(4));
        if (batteryStyle == ShellComposition.Battery.PERCENT || aboveText) {
            mBatteryStatus.setText(percentText);
        } else {
            // A start drawable stays at the start edge of the item; inline artwork is centered
            // with the text, so the hover highlight surrounds it.
            final android.text.SpannableString content =
                    new android.text.SpannableString("\uFFFC" + percentText);
            content.setSpan(mBatteryIcon.inline(iconWidth, iconHeight, percentText.isEmpty() ? 0 : dp(4)),
                    0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            mBatteryStatus.setText(content);
        }
        UiAppearance.text(mBatteryStatus,
                charging || mChargeSeparationEnabled
                        ? UiColor.ACCENT
                        : UiColor.TEXT);
        final String state = mActivity.getString(
                charging
                        ? R.string.battery_state_charging
                        : (full
                                ? R.string.battery_state_full
                                : R.string.battery_state_discharging));
        final String description = percent < 0
                ? mActivity.getString(R.string.battery_status_unknown)
                : (mChargeSeparationEnabled
                        ? mActivity.getString(
                                R.string.battery_status_bypass_description,
                                Integer.valueOf(percent))
                        : mActivity.getString(
                        R.string.battery_status_description,
                        Integer.valueOf(percent),
                        state));
        mBatteryStatus.setContentDescription(description);
        mBatteryStatus.setTooltipText(description);
    }

    void updateChargeSeparation(final boolean enabled) {
        mChargeSeparationEnabled = enabled;
        if (mLastBatteryIntent != null) {
            updateBattery(mLastBatteryIntent);
        }
    }

    private void addPin(final TaskbarOverflowController.Entry taskbarItem) {
        mPins.addView(
                createPin(taskbarItem),
                new LinearLayout.LayoutParams(
                        mTasksVertical ? -1 : taskItemExtent(),
                        mTasksVertical ? taskItemExtent() : -1));
    }

    private View createPin(
            final TaskbarOverflowController.Entry taskbarItem) {
        final AppItem app = taskbarItem.app;
        final TaskRepository.TaskEntry task = taskbarItem.task;
        final FrameLayout item = new FrameLayout(mActivity);
        item.setTag(R.id.appearance_dock_item, true);
        UiAppearance.component(item, ShellControls.Role.PANEL_BUTTON);
        item.setClickable(true);
        item.setFocusable(true);

        final ImageView icon = new ImageView(mActivity);
        if (task == null && app.recipe != null) {
            // A Linux application's icon may arrive after its pin is first shown.
            ApplicationIconBinding.bind(icon, app.recipe.shortcut(), app.recipe.termuxPackage());
        } else {
            UiApplicationIcon.bind(icon, app, UiColor.TEXT);
        }
        int inset = dp(metrics(taskPanel()).iconInset());
        icon.setPadding(inset, inset, inset, inset);
        item.addView(icon, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        var indicator = component(Kind.TASKS).indicator();
        if (task != null && indicator != ShellComposition.Indicator.NONE) {
            final View running = new View(mActivity);
            var presentation = BuiltInWindowRegistry.presentation(task);
            UiColor color = task.active || presentation != null && presentation.attention()
                    ? UiColor.ATTENTION
                    : UiColor.ACCENT;
            int length = dp(indicator == ShellComposition.Indicator.DOT ? (task.active ? 6 : 4)
                    : metrics(taskPanel()).scaled(task.active ? 26 : 20));
            int thickness = dp(indicator == ShellComposition.Indicator.DOT ? (task.active ? 6 : 4) : (task.active ? 3 : 2));
            int gravity = switch (taskPanel().edge()) {
                case BOTTOM -> Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                case TOP -> Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                case LEFT -> Gravity.LEFT | Gravity.CENTER_VERTICAL;
                case RIGHT -> Gravity.RIGHT | Gravity.CENTER_VERTICAL;
            };
            if (indicator == ShellComposition.Indicator.DOT) running.setBackground(mUi.rounded(
                    color, dp(3), UiColor.TRANSPARENT));
            else UiAppearance.background(running, color);
            final FrameLayout.LayoutParams runningParams = new FrameLayout.LayoutParams(
                    mTasksVertical ? thickness : length, mTasksVertical ? length : thickness, gravity);
            runningParams.setMargins(dp(2), dp(2), dp(2), dp(2));
            item.addView(running, runningParams);
        }

        final String description = task == null
                ? app.label
                : mActivity.getString(
                        R.string.taskbar_running_description,
                        app.label,
                        Integer.valueOf(task.taskId));
        item.setContentDescription(description);
        item.setTooltipText(description);
        item.setOnClickListener(view -> activate(taskbarItem));
        if (task != null || !app.hosted()) {
            // Content for a hosted application is delivered to its window, never to its host Activity.
            enableContentDrop(item, app, task);
        }
        mActivity.registerContextTarget(item, app, task);
        mActivity.registerAutomationUiElement(
                item,
                task == null
                        ? "taskbar.app."
                                + DesktopAutomationUiRegistry.identitySegment(
                                        app.packageName)
                                + (app.hosted() ? ".recipe." + app.reference.hostedRecipe.substring(0, 16) : "")
                        : "taskbar.task." + task.taskId,
                "application",
                app.label,
                app.packageName,
                task == null ? -1 : task.taskId);
        return item;
    }

    private void enableContentDrop(
            final View item,
            final AppItem app,
            final TaskRepository.TaskEntry task) {
        final float restingAlpha = item.getAlpha();
        item.setOnDragListener((target, event) -> {
            switch (event.getAction()) {
                case DragEvent.ACTION_DRAG_STARTED:
                    return !(event.getLocalState()
                                    instanceof DesktopGridLayout.DragToken)
                            && event.getClipDescription() != null;
                case DragEvent.ACTION_DRAG_ENTERED:
                    target.setAlpha(0.72f);
                    return true;
                case DragEvent.ACTION_DRAG_EXITED:
                case DragEvent.ACTION_DRAG_ENDED:
                    target.setAlpha(restingAlpha);
                    return true;
                case DragEvent.ACTION_DROP:
                    target.setAlpha(restingAlpha);
                    final AndroidContentPayload content =
                            AndroidContentPayload.fromClipData(
                                    event.getClipData(),
                                    AndroidContentPayload.Origin.DRAG);
                    if (content.isEmpty()) {
                        return false;
                    }
                    final DragAndDropPermissions permissions =
                            mActivity.requestDragAndDropPermissions(event);
                    deliverContent(app, task, content, permissions);
                    return true;
                default:
                    return true;
            }
        });
    }

    private void deliverContent(
            final AppItem app,
            final TaskRepository.TaskEntry task,
            final AndroidContentPayload content,
            final DragAndDropPermissions permissions) {
        final int displayId = mActivity.getCurrentDisplayId();
        if (task != null && !task.isDesktopWindow() && !task.isFullscreen()) {
            if (permissions != null) {
                permissions.release();
            }
            mActivity.setErrorStatus(
                    "CONTENT-DROP-001",
                    "target task has no supported desktop window mode",
                    "package=" + app.packageName,
                    null);
            return;
        }
        final DesktopLaunchPresentation presentation = task == null
                ? DesktopLaunchPresentation.automatic()
                : DesktopLaunchPresentation.forMode(
                        task.isDesktopWindow()
                                ? DesktopLaunchMode.WINDOWED
                                : DesktopLaunchMode.FULLSCREEN)
                        .withPreferredTask(task.taskId);
        AndroidDesktopActionDispatcher.deliverContent(
                mContentRequests,
                mActivity,
                content,
                app.identity,
                presentation,
                displayId,
                () -> {
                    if (permissions != null) {
                        permissions.release();
                    }
                },
                result -> {
                    if (!result.success) {
                        mActivity.setErrorStatus(
                                "CONTENT-DROP-001",
                                result.message,
                                "package=" + app.packageName,
                                null);
                    }
                });
    }

    private void addOverflowButton() {
        mPins.addView(mOverflow.createButton(metrics(taskPanel())),
                new LinearLayout.LayoutParams(
                mTasksVertical ? -1 : taskItemExtent(),
                mTasksVertical ? taskItemExtent() : -1));
    }

    private void activate(final TaskbarOverflowController.Entry taskbarItem) {
        if (taskbarItem.task != null) {
            mActivity.captureInteractionStackForPanel();
        }
        mActivity.hideAllPanels();
        if (taskbarItem.task == null && taskbarItem.app.hosted()) {
            DisplayAppLauncher.launch(mActivity, taskbarItem.app, mActivity.getCurrentDisplayId(), null,
                    () -> !mActivity.isActivityUnavailable(), () -> { },
                    error -> android.widget.Toast.makeText(mActivity, ShellAccess.usefulMessage(error),
                            android.widget.Toast.LENGTH_LONG).show());
        } else if (taskbarItem.task == null) {
            mActivity.launchDefault(taskbarItem.app);
        } else {
            mActivity.toggleTaskbarTask(
                    taskbarItem.app,
                    taskbarItem.task);
        }
    }

    private void addButton(
            final LinearLayout taskbar,
            final Kind kind,
            final ImageButton button) {
        addComponent(taskbar, kind, button, new LinearLayout.LayoutParams(
                desktopDp(46, 38),
                LinearLayout.LayoutParams.MATCH_PARENT));
    }

    private void addComponent(LinearLayout parent, Kind kind, View view, LinearLayout.LayoutParams params) {
        mComponents.put(kind, view); mNaturalWidths.put(kind, Math.max(0, params.width));
        parent.addView(view, params);
    }

    private ImageButton statusButton(int icon, int description, String automationId, ControlCenterController.Page page) {
        final ImageButton button = taskbarButton(icon, description);
        button.setOnClickListener(view -> mActivity.toggleTrayPanel(page, view));
        mActivity.registerAutomationUiElement(button, automationId, "button", mActivity.getString(description));
        return button;
    }

    /** Orders the indicators of the status component and sizes them like taskbar items. */
    private void layoutStatus(ShellComposition.Component component, ShellPanel panel) {
        if (mStatusCluster == null) return;
        final boolean vertical = panel.edge().vertical();
        mStatusCluster.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        final int inset = dp(metrics(panel).iconInset());
        mTray.setEdge(panel.edge());
        // Hidden icons lead the tray, applications' icons precede Android's indicators and Control
        // Center closes it, as other desktops place them.
        final int extent = dp(metrics(panel).itemExtent());
        final List<View> ordered = new ArrayList<>();
        final List<Integer> lengths = new ArrayList<>();
        final List<Boolean> shown = new ArrayList<>();
        ordered.add(mTrayOverflow);
        lengths.add(extent);
        shown.add(mTray.overflowVisible());
        for (var item : mLinuxItems) {
            ordered.add(item.view());
            lengths.add(extent);
            shown.add(!mTray.hidden(item));
        }
        for (var item : component.status()) {
            ordered.add(mStatusViews.get(item));
            lengths.add(statusItemLength(item, component, panel));
            shown.add(statusItemVisible(item));
        }
        ordered.add(mControlCenterButton);
        lengths.add(extent);
        shown.add(true);
        for (int i = mStatusCluster.getChildCount() - 1; i >= 0; i--) {
            if (!ordered.contains(mStatusCluster.getChildAt(i))) mStatusCluster.removeViewAt(i);
        }
        for (int i = 0; i < ordered.size(); i++) {
            final View view = ordered.get(i);
            final int length = lengths.get(i);
            var params = new LinearLayout.LayoutParams(vertical ? -1 : length, vertical ? length : -1);
            if (view.getParent() != mStatusCluster) {
                if (view.getParent() instanceof ViewGroup parent) parent.removeView(view);
                mStatusCluster.addView(view, i, params);
            } else {
                if (mStatusCluster.indexOfChild(view) != i) {
                    mStatusCluster.removeView(view);
                    mStatusCluster.addView(view, i, params);
                } else view.setLayoutParams(params);
            }
            if (view instanceof ImageButton icon) UiAppearance.componentPadding(icon, inset, inset, inset, inset);
            view.setVisibility(shown.get(i) ? View.VISIBLE : View.GONE);
        }
    }

    /** Applications' icons first, as the status component orders them. */
    private List<TaskbarTrayController.Item> trayItems() {
        final List<TaskbarTrayController.Item> items = new ArrayList<>(mLinuxItems);
        items.addAll(mTrayItems);
        return items;
    }

    private void onLinuxTrayChanged() {
        if (!mCreated) return;
        if (syncLinuxTray()) {
            applyAppearance();
            mActivity.onTaskbarContentChanged();
        }
        mTray.refresh();
    }

    /**
     * Matches the taskbar's Linux icons to the registry; true when icons appeared, left or moved
     * between the taskbar and hidden icons, rather than only changing their images or text.
     */
    private boolean syncLinuxTray() {
        final List<Object> before = linuxLayout();
        final List<LinuxTray.Icon> icons = LinuxTray.icons();
        final Set<LinuxTray.Key> live = new HashSet<>();
        mLinuxItems.clear();
        for (LinuxTray.Icon icon : icons) {
            live.add(icon.key);
            final ImageButton button = mLinuxButtons.computeIfAbsent(icon.key, this::linuxTrayButton);
            showLinuxIcon(button, icon);
            mLinuxItems.add(linuxTrayItem(icon, button));
        }
        mLinuxImages.keySet().retainAll(live);
        mLinuxButtons.entrySet().removeIf(entry -> {
            if (live.contains(entry.getKey())) return false;
            if (entry.getValue().getParent() instanceof ViewGroup parent) parent.removeView(entry.getValue());
            return true;
        });
        return !before.equals(linuxLayout());
    }

    private List<Object> linuxLayout() {
        final List<Object> layout = new ArrayList<>();
        for (var item : mLinuxItems) {
            layout.add(item.view());
            layout.add(mTray.hidden(item));
        }
        return layout;
    }

    private LinuxTray.Icon linuxIcon(LinuxTray.Key key) {
        for (LinuxTray.Icon icon : LinuxTray.icons()) if (icon.key.equals(key)) return icon;
        return null;
    }

    private TaskbarTrayController.Item linuxItem(LinuxTray.Key key) {
        final ImageButton button = mLinuxButtons.get(key);
        for (var item : mLinuxItems) if (item.view() == button) return item;
        return null;
    }

    private ImageButton linuxTrayButton(LinuxTray.Key key) {
        final ImageButton button = taskbarButton(R.drawable.ic_apps, R.string.action_open);
        button.setOnClickListener(view -> {
            final LinuxTray.Icon icon = linuxIcon(key);
            final var item = linuxItem(key);
            if (icon != null && item != null) openLinuxIcon(icon, item, view);
        });
        // A middle click is the icon's secondary action, as on Linux desktops; it must not also click.
        button.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() != MotionEvent.ACTION_DOWN
                    || !event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)
                    || (event.getButtonState() & MotionEvent.BUTTON_TERTIARY) == 0
                    || (event.getButtonState() & MotionEvent.BUTTON_PRIMARY) != 0) return false;
            final LinuxTray.Icon icon = linuxIcon(key);
            if (icon != null) icon.act(io.github.mekhontsev.magicdesk.hosted.HostedTrayItem.SECONDARY);
            return true;
        });
        button.setOnGenericMotionListener((view, event) -> {
            if (event.getAction() != MotionEvent.ACTION_SCROLL) return false;
            final float delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            final LinuxTray.Icon icon = linuxIcon(key);
            if (icon == null || delta == 0) return false;
            icon.act(delta > 0 ? io.github.mekhontsev.magicdesk.hosted.HostedTrayItem.SCROLL_UP
                    : io.github.mekhontsev.magicdesk.hosted.HostedTrayItem.SCROLL_DOWN);
            return true;
        });
        mActivity.registerActionsContextTarget(button, () -> {
            final var item = linuxItem(key);
            return item == null ? null : mTray.menu(item);
        });
        return button;
    }

    private void showLinuxIcon(ImageButton button, LinuxTray.Icon icon) {
        final var item = icon.item();
        final android.graphics.Bitmap image = icon.image();
        if (image == null) {
            if (mLinuxImages.remove(icon.key) != null || button.getDrawable() == null) {
                UiAppearance.icon(button, R.drawable.ic_apps, UiColor.TEXT);
            }
        } else if (mLinuxImages.get(icon.key) != image) {
            mLinuxImages.put(icon.key, image);
            final var drawable = new android.graphics.drawable.BitmapDrawable(mActivity.getResources(), image);
            // Monochrome images are symbolic icons: the control tints them like the shell's own symbols.
            button.setImageDrawable(icon.symbolic() ? drawable : new OwnColors(drawable));
        }
        final String label = linuxLabel(icon);
        final String tooltip = item.tooltip();
        button.setContentDescription(label);
        button.setTooltipText(tooltip.isEmpty() ? label : tooltip.startsWith(label) ? tooltip : label + "\n" + tooltip);
        mActivity.registerAutomationUiElement(button, "taskbar.linux." + DesktopAutomationUiRegistry.segment(
                icon.preference()), "button", label);
    }

    /** An application's colored image inside a control that tints its content. */
    private static final class OwnColors extends android.graphics.drawable.DrawableWrapper {
        OwnColors(android.graphics.drawable.Drawable drawable) { super(drawable); }
        @Override public void setTintList(android.content.res.ColorStateList tint) { }
        @Override public void setTintBlendMode(android.graphics.BlendMode mode) { }
    }

    private static String linuxLabel(LinuxTray.Icon icon) {
        final String label = icon.item().label();
        return label.isEmpty() ? icon.application() : label;
    }

    private TaskbarTrayController.Item linuxTrayItem(LinuxTray.Icon icon, ImageButton button) {
        final LinuxTray.Key key = icon.key;
        return new TaskbarTrayController.Item(icon.preference(), button,
                icon.item().status() == io.github.mekhontsev.magicdesk.hosted.HostedTrayItem.PASSIVE,
                () -> linuxIcon(key) != null,
                () -> {
                    final LinuxTray.Icon current = linuxIcon(key);
                    return current == null ? "" : linuxLabel(current);
                },
                () -> {
                    final LinuxTray.Icon current = linuxIcon(key);
                    final android.graphics.Bitmap image = current == null ? null : current.image();
                    if (image == null) return UiAppearance.symbol(mActivity, R.drawable.ic_apps, UiColor.TEXT);
                    final var drawable = new android.graphics.drawable.BitmapDrawable(mActivity.getResources(), image);
                    if (current.symbolic()) drawable.setTint(UiAppearance.color(mActivity, UiColor.TEXT));
                    return drawable;
                },
                anchor -> {
                    final LinuxTray.Icon current = linuxIcon(key);
                    final var item = linuxItem(key);
                    if (current != null && item != null) openLinuxIcon(current, item, anchor);
                },
                () -> {
                    final LinuxTray.Icon current = linuxIcon(key);
                    return current == null ? List.of() : linuxMenu(current);
                });
    }

    /** A click activates the icon; an icon that is only a menu shows it, as Linux desktops do. */
    private void openLinuxIcon(LinuxTray.Icon icon, TaskbarTrayController.Item item, View anchor) {
        if (icon.item().has(io.github.mekhontsev.magicdesk.hosted.HostedTrayItem.ITEM_IS_MENU)
                && icon.menu() != null && !ContextTarget.Entry.shown(linuxEntries(icon)).isEmpty()) {
            mActivity.showActionsMenu(anchor, mTray.menu(item));
            return;
        }
        mActivity.hideAllPanels();
        icon.act(io.github.mekhontsev.magicdesk.hosted.HostedTrayItem.ACTIVATE);
    }

    /** The application's menu as it last laid it out; an icon without one can still be activated. */
    private List<ContextTarget.Entry> linuxMenu(LinuxTray.Icon icon) {
        if (!icon.item().has(io.github.mekhontsev.magicdesk.hosted.HostedTrayItem.HAS_MENU)) {
            return List.of(new ContextTarget.Entry(mActivity.getString(R.string.action_open), true,
                    () -> icon.act(io.github.mekhontsev.magicdesk.hosted.HostedTrayItem.ACTIVATE)));
        }
        icon.menuShown();
        return linuxEntries(icon);
    }

    private static List<ContextTarget.Entry> linuxEntries(LinuxTray.Icon icon) {
        final io.github.mekhontsev.magicdesk.hosted.HostedTrayMenu menu = icon.menu();
        return menu == null ? List.of() : LinuxTrayMenus.entries(menu, icon::choose);
    }

    private ImageButton taskbarButton(
            final int drawableResId,
            final int descriptionResId) {
        return mUi.taskbarIconButton(
                drawableResId,
                descriptionResId,
                mActivity.isCompactDesktopPreview());
    }

    private boolean isActionAt(final LinearLayout panel, final float localX, final float localY) {
        for (int index = 0; index < panel.getChildCount(); index++) {
            if (isActionViewAt(
                    panel,
                    panel.getChildAt(index),
                    localX,
                    localY)) {
                return true;
            }
        }
        return false;
    }

    ContextArea contextAreaAt(final float screenX, final float screenY) {
        if (containsOnScreen(mStartButton, screenX, screenY)) {
            return ContextArea.START;
        }
        final int[] location = new int[2];
        for (var panel : mPanels.values()) {
            if (!containsOnScreen(panel.root, screenX, screenY)) continue;
            panel.root.getLocationOnScreen(location);
            return isActionAt(panel.root, screenX - location[0], screenY - location[1]) ? ContextArea.ACTION : ContextArea.BLANK;
        }
        return ContextArea.NONE;
    }

    private static boolean containsOnScreen(
            final View view,
            final float screenX,
            final float screenY) {
        if (view == null || !view.isShown()) {
            return false;
        }
        final int[] location = new int[2];
        view.getLocationOnScreen(location);
        return screenX >= location[0]
                && screenY >= location[1]
                && screenX < location[0] + view.getWidth()
                && screenY < location[1] + view.getHeight();
    }

    private boolean isActionViewAt(
            final ViewGroup parent,
            final View view,
            final float parentX,
            final float parentY) {
        if (view == null || !view.isShown() || !view.isEnabled()) {
            return false;
        }
        final float localX =
                parentX + parent.getScrollX() - view.getLeft();
        final float localY =
                parentY + parent.getScrollY() - view.getTop();
        if (localX < 0
                || localY < 0
                || localX >= view.getWidth()
                || localY >= view.getHeight()) {
            return false;
        }
        if (view.hasOnClickListeners()) {
            return true;
        }
        if (!(view instanceof ViewGroup)) {
            return false;
        }
        final ViewGroup group = (ViewGroup) view;
        for (int index = 0; index < group.getChildCount(); index++) {
            if (isActionViewAt(
                    group,
                    group.getChildAt(index),
                    localX,
                    localY)) {
                return true;
            }
        }
        return false;
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }

    private int desktopDp(
            final int normalValue,
            final int compactValue) {
        return mUi.desktopDp(
                normalValue,
                compactValue,
                mActivity.isCompactDesktopPreview());
    }

}
