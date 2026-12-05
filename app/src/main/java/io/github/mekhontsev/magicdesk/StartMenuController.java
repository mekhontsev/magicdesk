package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;

import java.util.List;

/** Owns the desktop popup, not the shared Start contents or phone HOME. */
final class StartMenuController implements StartMenuContent.Host {
    static final int MENU_RECENT = StartMenuContent.MENU_RECENT;
    static final int MENU_APPS = StartMenuContent.MENU_APPS;
    static final int MENU_TOOLS = StartMenuContent.MENU_TOOLS;
    static final int MENU_CAPTURE = StartMenuContent.MENU_CAPTURE;

    private final DesktopShellActivity mActivity;
    private final DesktopUiFactory mUi;
    private final StartMenuContent mContent;
    private LinearLayout mPanel;
    private long mFocusRequest;

    StartMenuController(final DesktopShellActivity activity, final DesktopUiFactory ui) {
        mActivity = activity;
        mUi = ui;
        mContent = new StartMenuContent(activity, ui, StartMenuScope.DESKTOP, this);
    }

    LinearLayout create() {
        mPanel = mContent.create();
        mPanel.setVisibility(View.GONE);
        return mPanel;
    }

    void render() { if (requested()) mContent.render(); }
    void release() {
        ++mFocusRequest;
        mPanel = null;
        mContent.release();
    }
    void onHidden() {
        ++mFocusRequest;
        mContent.pause();
    }
    boolean ownsPanel(final View panel) { return panel != null && panel == mPanel; }

    boolean isVisible() {
        return mActivity.panels() != null && mActivity.panels().isVisible(mPanel);
    }

    boolean isToolsVisible() {
        return requested() && mContent.isUtilityVisible();
    }

    private boolean requested() {
        return mActivity.panels() != null && mActivity.panels().isRequested(mPanel);
    }

    void toggle() { setVisible(!requested()); }
    void toggleTools() {
        if (isToolsVisible()) {
            setVisible(false);
        } else {
            showSection(MENU_TOOLS, false);
        }
    }

    void showCapture() { mContent.showSection(MENU_CAPTURE); }
    void showSection(final int mode) { showSection(mode, true); }
    void showSection(final int mode, final boolean focusable) {
        mContent.showSection(mode);
        setVisible(true, focusable);
    }

    void setVisible(final boolean visible) { setVisible(visible, true); }
    void setVisible(final boolean visible, final boolean focusable) {
        ++mFocusRequest;
        final DesktopPanelWindowController panels = mActivity.panels();
        if (panels == null || mPanel == null) {
            return;
        }
        if (!visible) {
            panels.hide(mPanel);
            return;
        }
        mContent.prepare(focusable);
        final Rect area = mActivity.getDesktopPanelAreaBounds();
        final int width = getWidth(area);
        final int height = getHeight(area);
        final int margin = mUi.desktopDp(16, 6, mActivity.isCompactDesktopPreview());
        if (!panels.show(mPanel, panels.besideComponent(ShellComposition.Kind.START,
                width, height, false, margin, 0), focusable,
                "MagicDesk Start")) {
            mContent.pause();
            mActivity.setErrorStatus(
                    "PANEL-001", mActivity.getString(R.string.status_desktop_panel_unavailable));
            return;
        }
        if (focusable) mContent.focusSearch();
    }

    private int getWidth(final Rect area) {
        final int margin = mUi.desktopDp(16, 6, mActivity.isCompactDesktopPreview());
        return Math.min(mUi.dp(560), Math.max(
                1, area.width() - margin * 2));
    }

    private int getHeight(final Rect area) {
        final int margin = mUi.desktopDp(12, 4, mActivity.isCompactDesktopPreview());
        return Math.min(mUi.dp(620), Math.max(
                1, area.height() - margin));
    }

    @Override public List<AppItem> apps() { return mActivity.getLauncherApps(); }
    @Override public ApplicationCatalog.Snapshot catalog() { return ApplicationCatalog.get(mActivity).snapshot(); }
    @Override public List<DesktopApplicationRepository.Entry> desktopApplications() {
        return mActivity.getDesktopApplications();
    }
    @Override public DesktopAutomationUiRegistry automation() { return mActivity.automationUi(); }
    @Override public void dismiss() { mActivity.hideTopPanel(); }
    @Override public void requestSearchFocus() {
        if (!requested()) return;
        final long request = ++mFocusRequest;
        // Promoting the popup can reattach its Window; finish the current click first.
        mPanel.post(() -> {
            if (request == mFocusRequest && requested() && !mContent.isUtilityVisible()) setVisible(true, true);
        });
    }
    @Override public boolean mouseTouch(final MotionEvent event) {
        return mActivity.handleDesktopMouseTouchEvent(event, true);
    }
    @Override public boolean mouseMotion(final MotionEvent event) {
        return mActivity.handleDesktopMouseGenericEvent(event, true);
    }
    @Override public void clearAppContext(View view) { mActivity.contextMenus().unregisterTarget(view); }
    @Override public void appContext(final View view, final StartMenuEntry entry, final Runnable removeRecent) {
        mActivity.contextMenus().registerStartTarget(view, entry.app, mContent::destination, mContent::presentation, removeRecent);
    }
    @Override public void fileActions(final ApplicationContextMenu menu, final DesktopFile file) {
        menu.add(R.string.action_rename, () -> mActivity.renameDesktopFile(file));
        menu.add(R.string.action_delete_shortcut, () -> mActivity.confirmDeleteDesktopFile(file));
        menu.add(R.string.file_manager_properties, () -> mActivity.showDesktopFileProperties(file));
    }
    @Override public void populateTools(
            final LinearLayout parent, final int spacing, final boolean capture) {
        if (capture) {
            new DisplayCapturePanelController(mActivity, mUi).populate(parent, spacing);
        } else {
            mActivity.populateToolsControls(parent, spacing);
        }
    }

    @Override public void open(final StartMenuEntry result, final StartDisplaySelector.Target destination,
            final DesktopLaunchPresentation presentation) {
        // Release the panel's input lease before queuing the operation that needs focus.
        mActivity.hideAllPanels();
        if (result.action == null) {
            StartEntryLauncher.open(mActivity, result, destination,
                    presentation, () -> !mActivity.isActivityUnavailable(),
                    () -> { }, error -> android.widget.Toast.makeText(mActivity,
                            ShellAccess.usefulMessage(error), android.widget.Toast.LENGTH_LONG).show());
            return;
        }
        if (result.action == StartMenuEntry.Action.SHOW_DESKTOP) {
            mActivity.toggleDesktopWorkspace();
        } else if (result.action == StartMenuEntry.Action.SCREENSHOT) {
            mActivity.captureDesktopScreenshot();
        } else if (result.action
                == StartMenuEntry.Action.SCREEN_RECORDING) {
            mActivity.toggleDesktopRecording();
        }

    }
}
