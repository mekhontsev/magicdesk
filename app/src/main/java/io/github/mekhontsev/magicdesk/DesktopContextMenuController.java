package io.github.mekhontsev.magicdesk;

import android.appwidget.AppWidgetProviderInfo;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.mekhontsev.magicdesk.hosted.HostedMaximization;

import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

final class DesktopContextMenuController {
    private final DesktopShellActivity mActivity;
    private final DesktopUiFactory mUi;
    private final AppShortcutRepository mShortcuts;
    private final Map<View, ContextTarget> mTargets = new WeakHashMap<>();
    private final DesktopMenuNavigator mMenuNavigator;
    private ContentRequestScope mShortcutRequest;

    private LinearLayout mPanel;
    private ScrollView mMenuRoot;
    private View mHoveredTargetView;
    private boolean mRetainOwnerPanel;
    private boolean mRequestKeyboardFocus = true;

    DesktopContextMenuController(
            final DesktopShellActivity activity,
            final DesktopUiFactory ui) {
        mActivity = activity;
        mUi = ui;
        mShortcuts = new AppShortcutRepository(activity);
        mMenuNavigator = new DesktopMenuNavigator(activity::hideTopPanel);
    }

    View create() {
        final LinearLayout menu = FileItemContextMenu.createPanel(
                mActivity, mUi);
        menu.setBackground(null);
        mPanel = menu;
        mMenuRoot = new ScrollView(mActivity);
        mMenuRoot.setFillViewport(false);
        mMenuRoot.setBackground(mUi.menuSurface());
        mMenuRoot.addView(menu, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        mMenuRoot.setVisibility(View.GONE);
        mMenuRoot.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(final View view) {
            }

            @Override
            public void onViewDetachedFromWindow(final View view) {
                cancelShortcutRequest();
            }
        });
        mActivity.registerAutomationUiElement(
                mMenuRoot,
                "panel.context_menu",
                "menu",
                "Context menu");
        return mMenuRoot;
    }

    void registerTarget(
            final View view,
            final AppItem app,
            final TaskRepository.TaskEntry task) {
        if (view == null || app == null) {
            return;
        }
        registerTarget(view, ContextTarget.app(app, task));
    }

    void registerDraggableFileTarget(final View view, final DesktopFile file) {
        if (view == null || file == null) {
            return;
        }
        registerTarget(view, ContextTarget.file(file), false);
    }

    void registerFileTarget(final View view, final DesktopFile file) {
        if (view == null || file == null) {
            return;
        }
        registerTarget(view, ContextTarget.file(file));
    }

    void registerDraggableDesktopAppTarget(
            final View view,
            final AppItem app,
            final DesktopFile file) {
        if (view == null || app == null || file == null) {
            return;
        }
        registerTarget(view, ContextTarget.desktopApp(app, file), false);
    }

    void registerWidgetTarget(
            final View view,
            final int appWidgetId,
            final String label,
            final boolean configurable,
            final int resizeMode) {
        if (view == null || appWidgetId < 0) {
            return;
        }
        registerTarget(
                view,
                ContextTarget.widget(
                        appWidgetId, label, configurable, resizeMode),
                true);
    }

    private void registerTarget(
            final View view,
            final ContextTarget contextTarget) {
        registerTarget(view, contextTarget, true);
    }

    private void registerTarget(
            final View view,
            final ContextTarget contextTarget,
            final boolean installLongClickListener) {
        mTargets.put(view, contextTarget);
        view.setHapticFeedbackEnabled(false);
        view.setOnContextClickListener(target -> {
            mActivity.captureInteractionStackForPanel();
            showForView(target, contextTarget, false);
            return true;
        });
        if (installLongClickListener) {
            view.setOnLongClickListener(target -> {
                mActivity.captureInteractionStackForPanel();
                showForView(target, contextTarget);
                return true;
            });
        }
        view.setOnHoverListener((hoveredView, event) -> {
            final int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_HOVER_ENTER
                    || action == MotionEvent.ACTION_HOVER_MOVE) {
                mHoveredTargetView = hoveredView;
            } else if (action == MotionEvent.ACTION_HOVER_EXIT
                    && mHoveredTargetView == hoveredView) {
                mHoveredTargetView = null;
            }
            return false;
        });
    }

    void handleSecondaryClick(final float x, final float y) {
        mRequestKeyboardFocus = false;
        final TaskbarController.ContextArea taskbarArea =
                mActivity.taskbar().contextAreaAt(x, y);
        if (taskbarArea == TaskbarController.ContextArea.START) {
            populateStartButtonMenu(x, y);
            return;
        }
        if (taskbarArea == TaskbarController.ContextArea.BLANK) {
            populateTaskbarMenu(x, y);
            return;
        }
        final DesktopPanelWindowController panels = mActivity.panels();
        final boolean insidePanel = panels != null && panels.contains(x, y);
        ContextTarget target = findHoveredTarget(x, y, insidePanel);
        if (target == null) {
            target = findTargetAt(x, y, insidePanel);
        }
        if (target != null) {
            showTargetMenu(x, y, target, insidePanel);
            return;
        }
        if (taskbarArea == TaskbarController.ContextArea.ACTION) {
            return;
        }
        if (insidePanel) {
            return;
        }
        populateDesktopMenu(x, y);
    }

    void showStartButtonMenu(final float x, final float y) {
        mRequestKeyboardFocus = true;
        populateStartButtonMenu(x, y);
    }

    private void populateStartButtonMenu(final float x, final float y) {
        mRetainOwnerPanel = false;
        prepareMenuTitle(mActivity.getString(R.string.action_start));
        addAction(
                R.string.section_apps,
                UiColor.ACCENT,
                true,
                view -> mActivity.showStartSection(
                        StartMenuController.MENU_APPS, false));
        addAction(
                R.string.file_manager_title,
                UiColor.SURFACE,
                true,
                view -> mActivity.openFiles());
        addAction(
                R.string.terminal_sessions,
                UiColor.SURFACE,
                true,
                view -> TerminalSessionsDialog.show(mActivity));
        addAction(
                R.string.task_manager_title,
                UiColor.SURFACE,
                true,
                view -> mActivity.openTaskManager());
        addAction(
                R.string.settings_title,
                UiColor.SURFACE,
                true,
                view -> mActivity.openSettings());
        addAction(
                R.string.action_close_desktop,
                UiColor.ATTENTION,
                true,
                view -> mActivity.closeDesktop());
        positionAndShow(x, y);
    }

    void showTaskbarMenu(final float x, final float y) {
        mRequestKeyboardFocus = true;
        populateTaskbarMenu(x, y);
    }

    private void populateTaskbarMenu(final float x, final float y) {
        mActivity.captureInteractionStackForPanel();
        final TaskRepository.TaskEntry activeTask = mActivity.interactionActiveTask();
        mRetainOwnerPanel = false;
        prepareMenuTitle(mActivity.getString(R.string.context_taskbar));
        addAction(R.string.action_back_to_application, UiColor.SURFACE,
                activeTask != null, view -> mActivity.backToTask(activeTask));
        addAction(R.string.display_switch_menu, UiColor.SURFACE,
                ShellAccess.isReady(), view -> DisplaySwitchController.show(mActivity));
        addAction(
                R.string.action_show_desktop,
                UiColor.ACCENT,
                true,
                view -> mActivity.toggleDesktopWorkspace());
        addAction(
                R.string.task_manager_title,
                UiColor.SURFACE,
                true,
                view -> mActivity.openTaskManager());
        final MagicDeskSettings.Values settings = MagicDeskSettings.load();
        addCheckableAction(R.string.settings_taskbar_auto_hide,
                settings.taskbarAutoHide, mActivity::setTaskbarAutoHide);
        addCheckableAction(R.string.settings_keyboard_on_app_display,
                settings.keyboardOnAppDisplay, mActivity::setKeyboardOnAppDisplay);
        addAction(
                R.string.action_settings,
                UiColor.SURFACE,
                true,
                view -> mActivity.openSettings());
        // Do not force focus for pointer-opened menus: after dismissal Android can
        // retain the removed child as its input target and report a no-focused-window ANR.
        // Keyboard entry points still request focus explicitly; IME targeting stays excluded.
        positionAndShow(x, y);
    }

    /** Shows a component menu at its control, such as a tray icon whose click opens its menu. */
    void showActionsFor(final View anchor, final ContextTarget.Actions menu) {
        if (anchor == null || menu == null || !anchor.isAttachedToWindow() || !anchor.isShown()) return;
        mActivity.captureInteractionStackForPanel();
        showForView(anchor, ContextTarget.actions(() -> menu), false);
    }

    /** Shows a window's menu at (x, y), as the title bar of its frame asks. */
    void showWindowMenu(final float x, final float y, final AppItem app,
            final TaskRepository.TaskEntry task) {
        mRequestKeyboardFocus = false;
        mActivity.captureInteractionStackForPanel();
        showTargetMenu(x, y, ContextTarget.app(app, task), false);
    }

    void showForRegisteredView(final View view) {
        mRequestKeyboardFocus = true;
        final ContextTarget target = mTargets.get(view);
        if (target != null && view.isAttachedToWindow() && view.isShown()) {
            mActivity.captureInteractionStackForPanel();
            showForView(view, target);
        }
    }

    void showDesktopMenu(final float x, final float y) {
        mRequestKeyboardFocus = true;
        populateDesktopMenu(x, y);
    }

    private void populateDesktopMenu(final float x, final float y) {
        final DesktopPanelWindowController panels = mActivity.panels();
        if (mPanel == null || panels == null) {
            return;
        }
        mRetainOwnerPanel = false;
        cancelShortcutRequest();
        panels.hide(mMenuRoot);
        mPanel.removeAllViews();
        mMenuNavigator.prepare(null);

        final TextView title = mUi.menuHeader(
                mActivity.getString(R.string.context_desktop),
                TextUtils.TruncateAt.END);
        mPanel.addView(title, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        addAction(
                R.string.action_new_file,
                UiColor.ACCENT,
                true,
                view -> mActivity.createDesktopFile(false));
        addAction(
                R.string.action_new_folder,
                UiColor.ACCENT,
                true,
                view -> mActivity.createDesktopFile(true));
        addAction(
                R.string.action_new_terminal_application,
                UiColor.ACCENT,
                true,
                view -> mActivity.createCommandApplication());
        final boolean hasClipboardContent =
                FileClipboardInterop.canPaste(mActivity);
        addAction(
                R.string.file_manager_paste,
                UiColor.SURFACE,
                hasClipboardContent,
                view -> mActivity.pasteDesktopFiles());
        addAction(
                R.string.action_open_clipboard_content,
                UiColor.SURFACE,
                hasClipboardContent,
                view -> mActivity.openClipboardContent());
        addAction(
                R.string.action_share_clipboard_content,
                UiColor.SURFACE,
                hasClipboardContent,
                view -> mActivity.shareClipboardContent());
        addAction(
                R.string.action_add_widget,
                UiColor.SURFACE,
                true,
                view -> mActivity.addDesktopWidget());
        addAction(
                R.string.action_choose_wallpaper,
                UiColor.SURFACE,
                true,
                view -> mActivity.chooseDesktopWallpaper());
        var source = mActivity.wallpaperSource();
        boolean android = source.usesAndroid();
        if (source.available()) {
            addCheckableAction(R.string.action_use_system_wallpaper, android, (selected, done) -> {
                source.selectAndroid(selected);
                done.run();
            });
        }
        if (!android) {
            addAction(R.string.action_use_default_wallpaper, UiColor.SURFACE, mActivity.isUsingCustomDesktopWallpaper(),
                    view -> mActivity.useDefaultDesktopWallpaper());
            addSubmenuAction(R.string.action_wallpaper_fit, view -> showWallpaperFitMenu(x, y));
        }
        addAction(
                R.string.action_refresh,
                UiColor.ACCENT,
                true,
                view -> {
                    mActivity.renderApps();
                    mActivity.refreshDesktopFolder(true);
                });
        addAction(
                R.string.action_open_tasks,
                UiColor.SURFACE,
                true,
                view -> mActivity.showTaskOverview());
        addAction(
                R.string.action_open_desktop_folder,
                UiColor.SURFACE,
                true,
                view -> mActivity.openDesktopFolder());
        addAction(
                R.string.settings_title,
                UiColor.SURFACE,
                true,
                view -> mActivity.openSettings());
        positionAndShow(x, y);
    }

    private ContextTarget findHoveredTarget(
            final float x,
            final float y,
            final boolean insidePanel) {
        final View view = mHoveredTargetView;
        if (!isEligibleTarget(view, x, y, insidePanel)) {
            mHoveredTargetView = null;
            return null;
        }
        return mTargets.get(view);
    }

    private ContextTarget findTargetAt(
            final float x,
            final float y,
            final boolean insidePanel) {
        for (final Map.Entry<View, ContextTarget> entry : mTargets.entrySet()) {
            final View view = entry.getKey();
            if (isEligibleTarget(view, x, y, insidePanel)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private boolean isEligibleTarget(
            final View view,
            final float x,
            final float y,
            final boolean insidePanel) {
        if (view == null
                || !view.isAttachedToWindow()
                || !view.isShown()
                || !mActivity.isPointInside(view, x, y)) {
            return false;
        }
        final DesktopPanelWindowController panels = mActivity.panels();
        return !insidePanel
                || (panels != null
                        && panels.containsVisiblePanelView(view));
    }

    private void showForView(
            final View view,
            final ContextTarget target) {
        showForView(view, target, true);
    }

    private void showForView(final View view, final ContextTarget target, final boolean keyboardFocus) {
        mRequestKeyboardFocus = keyboardFocus;
        final int[] location = new int[2];
        view.getLocationOnScreen(location);
        final DesktopPanelWindowController panels = mActivity.panels();
        showTargetMenu(
                location[0] + view.getWidth() / 2f,
                location[1] + view.getHeight() / 2f,
                target,
                panels != null && panels.containsVisiblePanelView(view));
    }

    /** Registers a menu that its component builds when the menu opens, such as a tray item's. */
    void registerActionsTarget(final View view, final java.util.function.Supplier<ContextTarget.Actions> actions) {
        if (view == null || actions == null) return;
        registerTarget(view, ContextTarget.actions(actions));
    }

    void registerStartTarget(View view, AppItem app,
            java.util.function.Supplier<StartDisplaySelector.Target> destination,
            java.util.function.Supplier<DesktopLaunchPresentation> presentation, Runnable removeRecent) {
        registerTarget(view, ContextTarget.startApp(app, destination, presentation, removeRecent));
    }

    void unregisterTarget(View view) {
        if (mTargets.remove(view) == null) return;
        if (mHoveredTargetView == view) mHoveredTargetView = null;
        view.setOnHoverListener(null);
    }

    private void showTargetMenu(
            final float x,
            final float y,
            final ContextTarget target,
            final boolean retainOwnerPanel) {
        mRetainOwnerPanel = retainOwnerPanel;
        if (target.app != null) {
            showAppMenu(
                    x, y, target.app, target.task, target.file,
                    target.launchDestination == null ? null : target.launchDestination.get(),
                    target.launchPresentation == null ? DesktopLaunchPresentation.automatic() : target.launchPresentation.get(),
                    target.removeRecent);
        } else if (target.file != null) {
            showFileMenu(x, y, target.file);
        } else if (target.appWidgetId >= 0) {
            showWidgetMenu(x, y, target);
        } else if (target.actions != null) {
            showActionsMenu(x, y, target.actions.get());
        }
    }

    private void showActionsMenu(final float x, final float y, final ContextTarget.Actions menu) {
        if (menu == null || ContextTarget.Entry.shown(menu.entries()).isEmpty() || mPanel == null
                || mActivity.panels() == null) return;
        showActions(x, y, menu, List.of());
    }

    /** One level of a component menu; {@code trail} is the path of submenus opened to reach it. */
    private void showActions(final float x, final float y, final ContextTarget.Actions menu,
            final List<ContextTarget.Entry> trail) {
        final List<ContextTarget.Entry> entries;
        if (trail.isEmpty()) {
            prepareMenuTitle(menu.title());
            entries = ContextTarget.Entry.shown(menu.entries());
        } else {
            final ContextTarget.Entry parent = trail.get(trail.size() - 1);
            prepareSubmenuTitle(parent.label(), view -> showActions(x, y, menu, trail.subList(0, trail.size() - 1)));
            entries = ContextTarget.Entry.shown(parent.children());
        }
        // Like other desktops, a menu with check or radio entries aligns every label after the mark.
        boolean marks = false;
        for (final ContextTarget.Entry entry : entries) marks |= entry.mark() != ContextTarget.Entry.Mark.NONE;
        for (final ContextTarget.Entry entry : entries) {
            if (entry.separator()) {
                addSeparator();
                continue;
            }
            final Drawable mark = !marks ? null : entry.mark() == ContextTarget.Entry.Mark.CHECKED
                    ? mActivity.getDrawable(R.drawable.ic_check)
                    : new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT);
            final Button button;
            if (entry.children().isEmpty()) {
                button = addAction(entry.label(), mark, UiColor.SURFACE, entry.enabled(), view -> entry.action().run());
            } else {
                final List<ContextTarget.Entry> next = new java.util.ArrayList<>(trail);
                next.add(entry);
                button = addMenuItem(entry.label(), mark, UiColor.SURFACE, entry.enabled(), false, true,
                        view -> showActions(x, y, menu, List.copyOf(next)));
                final Drawable arrow = mActivity.getDrawable(R.drawable.ic_file_forward).mutate();
                arrow.setBounds(0, 0, dp(20), dp(20));
                button.setCompoundDrawables(button.getCompoundDrawables()[0], null, arrow, null);
            }
            if (mark != null || !entry.children().isEmpty()) UiAppearance.compound(button, UiColor.TEXT);
        }
        positionAndShow(x, y);
    }

    private void addSeparator() {
        final View line = new View(mActivity);
        UiAppearance.background(line, UiColor.OUTLINE);
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(1) / 2));
        params.setMargins(dp(10), dp(4), dp(10), dp(4));
        mPanel.addView(line, params);
    }

    private void showFileMenu(
            final float x,
            final float y,
            final DesktopFile file) {
        final DesktopPanelWindowController panels = mActivity.panels();
        if (mPanel == null || panels == null) {
            return;
        }
        cancelShortcutRequest();
        panels.hide(mMenuRoot);
        mMenuNavigator.prepare(null);
        FileItemContextMenu.populate(
                mActivity,
                mUi,
                mPanel,
                FileItemContextMenu.Target.from(file),
                new FileItemContextMenu.Actions() {
                    @Override
                    public void open() {
                        mActivity.openDesktopFile(file);
                    }

                    @Override
                    public void openWith() {
                        mActivity.openDesktopFileWith(file);
                    }

                    @Override
                    public void share() {
                        mActivity.shareDesktopFile(file);
                    }

                    @Override
                    public void install() {
                        mActivity.installDesktopApk(file);
                    }

                    @Override
                    public void runScript() {
                        mActivity.runDesktopScript(file);
                    }

                    @Override
                    public void createTerminalApplication() {
                        mActivity.createCommandApplication(file);
                    }

                    @Override
                    public void setWallpaper() {
                        mActivity.setDesktopWallpaperFromFile(file);
                    }

                    @Override
                    public void createDesktopShortcut() {
                        // Desktop entries cannot create links to themselves.
                    }

                    @Override
                    public void copy() {
                        mActivity.copyDesktopFile(file, false);
                    }

                    @Override
                    public void cut() {
                        mActivity.copyDesktopFile(file, true);
                    }

                    @Override
                    public void rename() {
                        mActivity.renameDesktopFile(file);
                    }

                    @Override
                    public void delete() {
                        mActivity.confirmDeleteDesktopFile(file);
                    }

                    @Override
                    public void copyPath() {
                        mActivity.copyDesktopFilePath(file);
                    }

                    @Override
                    public void properties() {
                        mActivity.showDesktopFileProperties(file);
                    }
                },
                mActivity::hideAllPanels);
        final var shortcut = file.applicationShortcut();
        final String sourcePath = ProfileSharedStorage.app().desktop + "/" + file.relativePath;
        if (GraphicalScaleDialog.supports(shortcut, sourcePath)) {
            FileItemContextMenu.addAction(mPanel, mUi, R.string.app_presentation_scale,
                    UiColor.SURFACE, true, mActivity::hideAllPanels,
                    () -> GraphicalScaleDialog.show(mActivity, shortcut, sourcePath, null));
        }
        positionAndShow(x, y);
    }

    private void showWidgetMenu(
            final float x,
            final float y,
            final ContextTarget target) {
        prepareMenuTitle(target.widgetLabel == null
                ? mActivity.getString(R.string.widget_default_name)
                : target.widgetLabel);
        addAction(R.string.action_widget_move,
                UiColor.ACCENT, true,
                view -> mActivity.beginDesktopWidgetMove(
                        target.appWidgetId));
        addAction(R.string.action_widget_wider,
                UiColor.SURFACE,
                (target.widgetResizeMode
                        & AppWidgetProviderInfo.RESIZE_HORIZONTAL) != 0,
                view -> mActivity.resizeDesktopWidget(
                        target.appWidgetId, 1, 0));
        addAction(R.string.action_widget_narrower,
                UiColor.SURFACE,
                (target.widgetResizeMode
                        & AppWidgetProviderInfo.RESIZE_HORIZONTAL) != 0,
                view -> mActivity.resizeDesktopWidget(
                        target.appWidgetId, -1, 0));
        addAction(R.string.action_widget_taller,
                UiColor.SURFACE,
                (target.widgetResizeMode
                        & AppWidgetProviderInfo.RESIZE_VERTICAL) != 0,
                view -> mActivity.resizeDesktopWidget(
                        target.appWidgetId, 0, 1));
        addAction(R.string.action_widget_shorter,
                UiColor.SURFACE,
                (target.widgetResizeMode
                        & AppWidgetProviderInfo.RESIZE_VERTICAL) != 0,
                view -> mActivity.resizeDesktopWidget(
                        target.appWidgetId, 0, -1));
        addAction(R.string.action_widget_configure,
                UiColor.SURFACE,
                target.widgetConfigurable,
                view -> mActivity.configureDesktopWidget(
                        target.appWidgetId));
        addAction(R.string.action_delete,
                UiColor.DANGER, true,
                view -> mActivity.removeDesktopWidget(
                        target.appWidgetId));
        positionAndShow(x, y);
    }

    private void prepareMenuTitle(final CharSequence text) {
        final DesktopPanelWindowController panels = mActivity.panels();
        if (mPanel == null || panels == null) {
            return;
        }
        cancelShortcutRequest();
        panels.hide(mMenuRoot);
        mPanel.removeAllViews();
        mMenuNavigator.prepare(null);
        final TextView title = mUi.menuHeader(
                text, TextUtils.TruncateAt.END);
        mPanel.addView(title, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void showAppMenu(
            final float x,
            final float y,
            final AppItem app,
            final TaskRepository.TaskEntry exactTask,
            final DesktopFile desktopFile,
            final StartDisplaySelector.Target destination,
            final DesktopLaunchPresentation presentation, final Runnable removeRecent) {
        final DesktopPanelWindowController panels = mActivity.panels();
        if (mPanel == null || panels == null) {
            return;
        }
        final TaskRepository.TaskEntry task = exactTask != null
                ? exactTask
                : destination == null ? mActivity.findFirstTask(app) : null;
        final var options = new ApplicationContextMenu.Options();
        showAppMenu(new AppMenuState(
                x,
                y,
                app,
                task,
                desktopFile,
                List.of(),
                false, destination, presentation, removeRecent, options));
        if (!panels.isRequested(mMenuRoot)) {
            return;
        }
        final ContentRequestScope request = AndroidDesktopActionDispatcher.createContentScope();
        mShortcutRequest = request;
        request.submit(cancelled -> {
            final List<AppShortcutAction> shortcuts = mShortcuts.load(app);
            if (cancelled.getAsBoolean()) {
                return null;
            }
            final boolean hasWidgets = mActivity.hasDesktopWidgets(app.packageName);
            return new AppMenuState(x, y, app, task, desktopFile,
                    shortcuts, hasWidgets, destination, presentation, removeRecent, options);
        }, null).thenAccept(completion -> request.deliver(mActivity::runOnUiThread, () -> {
            if (request != mShortcutRequest) {
                return;
            }
            cancelShortcutRequest();
            if (mActivity.isActivityUnavailable() || !panels.isRequested(mMenuRoot)) {
                return;
            }
            if (completion.failure != null) {
                Log.w("MagicDesk", "Cannot load application menu actions", completion.failure);
            } else if (completion.value != null) {
                showAppMenu(completion.value);
            }
        }));
    }

    private void cancelShortcutRequest() {
        final ContentRequestScope request = mShortcutRequest;
        mShortcutRequest = null;
        if (request != null) {
            request.close();
        }
    }

    private void showAppMenu(final AppMenuState state) {
        prepareAppMenuTitle(state.app, state.task);
        if (state.removeRecent != null) addAction(R.string.action_remove_recent, UiColor.SURFACE,
                true, view -> state.removeRecent.run());

        addAction(
                state.task == null
                        ? R.string.action_open
                        : R.string.action_switch_to,
                UiColor.ACCENT,
                true,
                view -> {
                    if (state.task == null) {
                        launchApp(state, state.presentation);
                    } else {
                        mActivity.focusTask(state.app, state.task);
                    }
                });
        if (!state.shortcuts.isEmpty()) {
            addSubmenuAction(
                    R.string.action_app_actions,
                    view -> showAppActionsMenu(state));
        }
        addSubmenuAction(
                R.string.action_window,
                view -> showWindowMenu(state));

        addPinAction(state.app);
        if (state.desktopFile != null) {
            addAction(
                    R.string.action_rename,
                    UiColor.SURFACE,
                    true,
                    view -> mActivity.renameDesktopFile(state.desktopFile));
            addAction(
                    R.string.action_delete,
                    UiColor.DANGER,
                    true,
                    view -> mActivity.confirmDeleteDesktopFile(
                            state.desktopFile));
        } else if (!state.app.hosted()) {
            // A Desktop shortcut opens an Activity; it cannot express a hosted application's recipe.
            final boolean desktopShortcut =
                    mActivity.isDesktopShortcut(state.app);
            addAction(
                    desktopShortcut
                            ? R.string.action_remove_from_desktop
                            : R.string.action_add_to_desktop,
                    UiColor.SURFACE,
                    true,
                    view -> mActivity.toggleDesktopShortcut(state.app));
        }
        if (state.hasWidgets) {
            addAction(
                    R.string.action_app_widgets,
                    UiColor.SURFACE,
                    true,
                    view -> mActivity.addDesktopWidgets(
                            state.app.packageName));
        }
        if (!BuildConfig.APPLICATION_ID.equals(state.app.packageName)) {
            addAction(
                    R.string.action_app_presentation_settings,
                    UiColor.SURFACE,
                    true,
                    view -> mActivity.openApplicationSettings(
                            state.app.identity));
        }
        if (!state.app.hosted()) {
            // A Linux application has no Android package of its own to describe.
            addAction(
                    R.string.action_app_info,
                    UiColor.SURFACE,
                    true,
                    view -> mActivity.openAppInfo(state.app));
        }
        addAction(
                R.string.action_close_window,
                UiColor.ATTENTION,
                state.task != null,
                view -> mActivity.closeTask(state.app, state.task));
        final var stop = ApplicationMenuActions.Stop.forEntry(state.app, state.task);
        if (stop != null) addAction(stop.label(), UiColor.DANGER, stop.enabled(),
                view -> mActivity.confirmForceStop(stop));
        addNewWindowOption(state);
        positionAndShow(state.x, state.y);
    }

    private void addPinAction(final AppItem app) {
        // A hosted application is pinned together with the recipe that starts it.
        if (DesktopPreferences.canPin(app.reference, app.recipe)) {
            final boolean pinned = DesktopPreferences.isPinned(app.reference);
            addAction(pinned ? R.string.action_unpin : R.string.action_pin,
                    UiColor.SURFACE, true, view -> mActivity.setPinned(app, !pinned));
        }
    }

    private void showAppActionsMenu(final AppMenuState state) {
        prepareSubmenuTitle(
                mActivity.getString(
                        R.string.context_app_actions_title,
                        state.app.label),
                view -> showAppMenu(state));
        addSubmenuAction(
                R.string.action_add_app_action_to_desktop,
                view -> showAddAppActionMenu(state));
        for (final AppShortcutAction shortcut : state.shortcuts) {
            addAction(
                    shortcut.label,
                    shortcut.icon,
                    UiColor.ACCENT,
                    true,
                    view -> {
                        if (state.destination == null) {
                            mActivity.launchShortcut(state.app, shortcut);
                        } else {
                            StartEntryLauncher.request(mActivity, new DesktopLaunchRequest(
                                    shortcut.label, state.app.packageName, null,
                                    new AndroidShortcutSpec(state.app.identity, state.app.launchTarget, shortcut.id),
                                    null, DesktopLaunchPresentation.forMode(state.presentation.mode), DesktopLaunchArguments.empty(), ""),
                                    state.destination, () -> !mActivity.isActivityUnavailable(),
                                    () -> { }, this::launchFailed);
                        }
                    });
        }
        positionAndShow(state.x, state.y);
    }

    private void showAddAppActionMenu(final AppMenuState state) {
        prepareSubmenuTitle(
                mActivity.getString(
                        R.string.context_add_app_action_title,
                        state.app.label),
                view -> showAppActionsMenu(state));
        for (final AppShortcutAction shortcut : state.shortcuts) {
            addAction(
                    shortcut.label,
                    shortcut.icon,
                    UiColor.SURFACE,
                    true,
                    view -> mActivity.addDesktopShortcut(
                            state.app, shortcut));
        }
        positionAndShow(state.x, state.y);
    }

    private void showWindowMenu(final AppMenuState state) {
        prepareSubmenuTitle(
                mActivity.getString(
                        R.string.context_window_title,
                        state.app.label),
                view -> showAppMenu(state));

        final boolean windowControl = ShellAccess.isReady()
                && (state.destination == null || DesktopRuntimeBridge.hasWorkspace(state.destination.displayId()));
        if (state.task != null && windowControl) {
            addAction(R.string.action_restore_window, UiColor.SURFACE,
                    true, view -> mActivity.arrangeTask(state.task, DesktopWindowAction.RESTORE));
            if (state.task.isDesktopWindow() && WindowMaximization.observe(state.task.bounds,
                    mActivity.getDesktopWorkAreaBounds()) != HostedMaximization.BOTH) {
                addAction(R.string.action_maximize_window, UiColor.SURFACE, true,
                        view -> mActivity.arrangeTask(state.task, DesktopWindowAction.MAXIMIZE));
            }
            addSubmenuAction(R.string.action_arrange_window, view -> showArrangeMenu(state));
        }
        if (state.app.canFloat && (windowControl || OrdinaryActivityLaunch.canLaunchWindowed())) {
            addAction(
                    R.string.action_open_floating,
                    UiColor.SURFACE,
                    true,
                    view -> launchApp(state, DesktopLaunchPresentation.forMode(DesktopLaunchMode.WINDOWED)));
        }
        addAction(
                R.string.action_open_fullscreen,
                UiColor.SURFACE,
                true,
                view -> {
                    if (state.task == null || state.options.newWindow) {
                        launchApp(state, DesktopLaunchPresentation.forMode(DesktopLaunchMode.FULLSCREEN));
                    } else {
                        mActivity.openTaskFullscreen(
                                state.app, state.task);
                    }
                });
        final int otherDisplayId = mActivity.getOtherDisplayId(state.task);
        if (state.task != null && otherDisplayId >= 0) {
            addAction(
                    otherDisplayId == 0
                            ? R.string.action_send_to_phone
                            : R.string.action_send_to_external_display,
                    UiColor.SURFACE,
                    ShellAccess.isReady(),
                    view -> mActivity.moveTaskToOtherDisplay(
                            state.app, state.task));
        }
        addNewWindowOption(state);
        positionAndShow(state.x, state.y);
    }

    private void addNewWindowOption(AppMenuState state) {
        if (!BuiltInDesktopAppCatalog.supportsMultipleWindows(state.app.launchTarget)) return;
        final var checkbox = mUi.menuCheckBox(mActivity.getString(R.string.start_new_window), state.options.newWindow);
        addMenuItem(checkbox, null, true, false, false,
                view -> state.options.newWindow = checkbox.isChecked());
        mActivity.registerAutomationUiElement(checkbox, "context.action.start_new_window", "checkbox", checkbox.getText());
    }

    private void showArrangeMenu(final AppMenuState state) {
        prepareSubmenuTitle(mActivity.getString(R.string.action_arrange_window),
                view -> showWindowMenu(state));
        final GridLayout grid = new GridLayout(mActivity);
        grid.setColumnCount(2);
        addArrangement(grid, state, DesktopWindowAction.SNAP_LEFT,
                R.drawable.ic_snap_left, R.string.arrange_left);
        addArrangement(grid, state, DesktopWindowAction.SNAP_RIGHT,
                R.drawable.ic_snap_right, R.string.arrange_right);
        addArrangement(grid, state, DesktopWindowAction.SNAP_TOP_LEFT,
                R.drawable.ic_snap_top_left, R.string.arrange_top_left);
        addArrangement(grid, state, DesktopWindowAction.SNAP_TOP_RIGHT,
                R.drawable.ic_snap_top_right, R.string.arrange_top_right);
        addArrangement(grid, state, DesktopWindowAction.SNAP_BOTTOM_LEFT,
                R.drawable.ic_snap_bottom_left, R.string.arrange_bottom_left);
        addArrangement(grid, state, DesktopWindowAction.SNAP_BOTTOM_RIGHT,
                R.drawable.ic_snap_bottom_right, R.string.arrange_bottom_right);
        mPanel.addView(grid, new LinearLayout.LayoutParams(-1, -2));
        positionAndShow(state.x, state.y);
    }

    private void showWallpaperFitMenu(final float x, final float y) {
        prepareSubmenuTitle(mActivity.getString(R.string.action_wallpaper_fit),
                view -> populateDesktopMenu(x, y));
        final ShellResources.WallpaperFit current = AppearanceStore.current(mActivity).resources().fit();
        addWallpaperFitChoice(R.string.action_wallpaper_fit_cover, ShellResources.WallpaperFit.COVER, current);
        addWallpaperFitChoice(R.string.action_wallpaper_fit_contain, ShellResources.WallpaperFit.CONTAIN, current);
        positionAndShow(x, y);
    }

    private void addWallpaperFitChoice(int label, ShellResources.WallpaperFit choice,
            ShellResources.WallpaperFit current) {
        addCheckableAction(label, choice == current, (checked, done) -> {
            if (choice != current) mActivity.setWallpaperFit(choice);
            done.run();
        });
    }

    private void addArrangement(final GridLayout grid, final AppMenuState state,
            final DesktopWindowAction arrangement, final int icon, final int label) {
        final ImageButton button = mUi.menuIconButton(icon, label);
        button.setTooltipText(mActivity.getString(label));
        button.setOnClickListener(view -> {
            mActivity.hideAllPanels();
            mActivity.arrangeTask(state.task, arrangement);
        });
        final GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        params.width = 0;
        params.height = dp(56);
        params.setMargins(dp(2), dp(2), dp(2), dp(2));
        grid.addView(button, params);
        mMenuNavigator.prefer(button);
        mActivity.registerAutomationUiElement(button,
                "context.arrange." + mActivity.getResources().getResourceEntryName(label),
                "button", mActivity.getString(label));
    }

    private void launchApp(AppMenuState state, DesktopLaunchPresentation presentation) {
        presentation = state.options.apply(presentation);
        final var selected = state.destination == null
                ? new StartDisplaySelector.Target(mActivity.getCurrentDisplayId(), null, "desktop")
                : state.destination;
        final StartDisplaySelector.Target destination = presentation.mode == DesktopLaunchMode.WINDOWED
                ? new StartDisplaySelector.Target(selected.displayId(), selected.uniqueId(), "auto")
                : selected;
        DisplayAppLauncher.launch(mActivity, state.app, StartEntryLauncher.placement(destination), destination.uniqueId(),
                presentation, () -> !mActivity.isActivityUnavailable(),
                () -> { }, this::launchFailed);
    }

    private void launchFailed(Throwable error) {
        android.widget.Toast.makeText(mActivity, ShellAccess.usefulMessage(error),
                android.widget.Toast.LENGTH_LONG).show();
    }

    private void prepareAppMenuTitle(
            final AppItem app,
            final TaskRepository.TaskEntry task) {
        final DesktopPanelWindowController panels = mActivity.panels();
        cancelShortcutRequest();
        panels.hide(mMenuRoot);
        mPanel.removeAllViews();
        mMenuNavigator.prepare(null);

        final TextView title = mUi.menuHeader(
                app.label, TextUtils.TruncateAt.END);
        mPanel.addView(title, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        if (task != null) {
            final TextView taskInfo = new TextView(mActivity);
            taskInfo.setText(mActivity.getString(
                    R.string.context_task_status,
                    Integer.valueOf(task.taskId),
                    mActivity.getString(task.isDesktopWindow()
                            ? R.string.badge_window
                            : R.string.badge_fullscreen)));
            UiAppearance.text(taskInfo, UiColor.MUTED);
            taskInfo.setTextSize(12);
            taskInfo.setPadding(dp(10), 0, dp(10), dp(4));
            final LinearLayout.LayoutParams taskInfoParams =
                    new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
            taskInfoParams.setMargins(0, dp(2), 0, dp(6));
            mPanel.addView(taskInfo, taskInfoParams);
        }
    }

    private void prepareSubmenuTitle(
            final CharSequence text,
            final View.OnClickListener backListener) {
        final DesktopPanelWindowController panels = mActivity.panels();
        cancelShortcutRequest();
        panels.hide(mMenuRoot);
        mPanel.removeAllViews();
        mMenuNavigator.prepare(() -> backListener.onClick(mMenuRoot));

        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final ImageButton back = mUi.menuIconButton(
                R.drawable.ic_file_back,
                R.string.action_back);
        back.setOnClickListener(backListener);
        mActivity.registerAutomationUiElement(
                back,
                "context.action.back",
                "menu_item",
                mActivity.getString(R.string.action_back));
        header.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));

        final TextView title = mUi.menuHeader(
                text, TextUtils.TruncateAt.END);
        final LinearLayout.LayoutParams titleParams =
                new LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f);
        header.addView(title, titleParams);
        mPanel.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                mUi.menuItemHeight()));
    }

    private Button addAction(
            final int textResId,
            final UiColor color,
            final boolean enabled,
            final View.OnClickListener listener) {
        final Button button = addAction(
                mActivity.getString(textResId),
                null,
                color,
                enabled,
                listener);
        mActivity.registerAutomationUiElement(
                button,
                "context.action."
                        + mActivity.getResources()
                                .getResourceEntryName(textResId),
                "menu_item",
                button.getText());
        return button;
    }

    private Button addAction(
            final String text,
            final Drawable icon,
            final UiColor color,
            final boolean enabled,
            final View.OnClickListener listener) {
        return addMenuItem(
                text, icon, color, enabled, true, false, listener);
    }

    private void addCheckableAction(final int textResId, final boolean checked,
            final java.util.function.BiConsumer<Boolean, Runnable> action) {
        final android.widget.CheckBox button = mUi.menuCheckBox(
                mActivity.getString(textResId), checked);
        addMenuItem(button, null, true, false, false, view -> {
            button.setEnabled(false);
            // Returning editor focus must follow application of the new IME policy.
            action.accept(button.isChecked(), () -> {
                button.setEnabled(true);
                final DesktopPanelWindowController panels = mActivity.panels();
                if (button.isShown() && button.getParent() == mPanel && panels != null) {
                    panels.hide(mMenuRoot);
                }
            });
        });
        mActivity.registerAutomationUiElement(button,
                "context.action." + mActivity.getResources().getResourceEntryName(textResId),
                "checkbox", button.getText());
    }

    private Button addMenuItem(
            final String text,
            final Drawable icon,
            final UiColor color,
            final boolean enabled,
            final boolean dismissBeforeAction,
            final boolean submenu,
            final View.OnClickListener listener) {
        final Button button = mUi.menuItem(text, color);
        return addMenuItem(button, icon, enabled, dismissBeforeAction, submenu, listener);
    }

    private Button addMenuItem(final Button button, final Drawable icon,
            final boolean enabled, final boolean dismissBeforeAction,
            final boolean submenu, final View.OnClickListener listener) {
        final String text = button.getText().toString();
        button.setEnabled(enabled);
        if (icon != null) {
            final Drawable menuIcon = icon.mutate();
            final int size = dp(20);
            menuIcon.setBounds(0, 0, size, size);
            button.setCompoundDrawables(menuIcon, null, null, null);
            button.setCompoundDrawablePadding(dp(10));
        }
        button.setOnClickListener(view -> {
            if (dismissBeforeAction) {
                mActivity.hideAllPanels();
            }
            listener.onClick(view);
        });
        mActivity.registerAutomationUiElement(
                button,
                "context.action."
                        + DesktopAutomationUiRegistry.segment(text),
                "menu_item",
                text);
        mMenuNavigator.prefer(button);
        if (submenu) {
            mMenuNavigator.markSubmenu(button);
        }
        final LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        mUi.menuItemHeight());
        mPanel.addView(button, params);
        return button;
    }

    private void addSubmenuAction(
            final int textResId,
            final View.OnClickListener listener) {
        final Button button = addMenuItem(
                mActivity.getString(textResId),
                null,
                UiColor.SURFACE,
                true,
                false,
                true,
                listener);
        mActivity.registerAutomationUiElement(
                button,
                "context.action."
                        + mActivity.getResources()
                                .getResourceEntryName(textResId),
                "menu_item",
                button.getText());
        final Drawable arrow = mActivity.getDrawable(
                R.drawable.ic_file_forward).mutate();
        final int size = dp(20);
        arrow.setBounds(0, 0, size, size);
        button.setCompoundDrawables(null, null, arrow, null);
    }

    private void positionAndShow(
            final float pointerX,
            final float pointerY) {
        final Rect workArea = mActivity.getDesktopPanelAreaBounds();
        final int width = getWidth(workArea.width());
        final int maxHeight = workArea.height();
        mPanel.measure(
                View.MeasureSpec.makeMeasureSpec(
                        width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(
                        0, View.MeasureSpec.UNSPECIFIED));
        final int menuHeight = Math.min(
                mPanel.getMeasuredHeight(),
                Math.max(1, maxHeight - dp(16)));
        final ShellPanelPlacement placement = ShellPanelPlacement.atPointer(
                Math.round(pointerX), Math.round(pointerY), width, menuHeight, dp(8));

        final DesktopPanelWindowController panels = mActivity.panels();
        mMenuRoot.scrollTo(0, 0);
        final boolean shown = panels != null
                && (mRetainOwnerPanel
                        ? panels.showChild(
                                mMenuRoot,
                                placement,
                                "MagicDesk context menu",
                                mActivity::handleSecondaryClick)
                        : panels.show(
                                mMenuRoot,
                                placement,
                                mRequestKeyboardFocus,
                                false,
                                "MagicDesk context menu"));
        if (!shown) {
            mActivity.setErrorStatus(
                    "PANEL-001",
                    mActivity.getString(
                            R.string.status_desktop_panel_unavailable));
        } else if (panels.requestsKeyboardFor(mMenuRoot)) {
            mMenuNavigator.activate(mMenuRoot);
        }
    }

    private int getWidth(final int availableWidth) {
        return mUi.menuWidth(availableWidth, dp(8));
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }

    private static final class AppMenuState {
        final float x;
        final float y;
        final AppItem app;
        final TaskRepository.TaskEntry task;
        final DesktopFile desktopFile;
        final List<AppShortcutAction> shortcuts;
        final boolean hasWidgets;
        final StartDisplaySelector.Target destination;
        final DesktopLaunchPresentation presentation;
        final Runnable removeRecent;
        final ApplicationContextMenu.Options options;

        AppMenuState(
                final float x,
                final float y,
                final AppItem app,
                final TaskRepository.TaskEntry task,
                final DesktopFile desktopFile,
                final List<AppShortcutAction> shortcuts,
                final boolean hasWidgets, final StartDisplaySelector.Target destination,
                final DesktopLaunchPresentation presentation, final Runnable removeRecent,
                final ApplicationContextMenu.Options options) {
            this.x = x;
            this.y = y;
            this.app = app;
            this.task = task;
            this.desktopFile = desktopFile;
            this.shortcuts = shortcuts;
            this.hasWidgets = hasWidgets;
            this.destination = destination;
            this.presentation = presentation;
            this.removeRecent = removeRecent;
            this.options = options;
        }
    }
}
