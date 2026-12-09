package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;

import static io.github.mekhontsev.magicdesk.UiColor.ACCENT;
import static io.github.mekhontsev.magicdesk.UiColor.MUTED;
import static io.github.mekhontsev.magicdesk.UiColor.PANEL;
import static io.github.mekhontsev.magicdesk.UiColor.SURFACE;
import static io.github.mekhontsev.magicdesk.UiColor.DANGER;
import static io.github.mekhontsev.magicdesk.UiColor.TEXT;

import android.app.KeyguardManager;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.Date;

import io.github.mekhontsev.magicdesk.UiAppearance.Corner;

final class NotificationCenterController {
    private static final String TAG = "MagicDeskNotificationsUi";

    private final DesktopShellActivity mActivity;
    private final DesktopUiFactory mUi;
    private final DesktopNotificationListenerService.Listener mListener =
            new DesktopNotificationListenerService.Listener() {
                @Override
                public void onNotificationsChanged(
                        final DesktopNotificationListenerService.Snapshot snapshot) {
                    handleSnapshot(snapshot);
                }

                @Override
                public void onNotificationPopup(
                        final DesktopNotificationListenerService.Entry entry) {
                    showPopup(entry);
                }
            };

    private DesktopNotificationListenerService.Snapshot mSnapshot =
            DesktopNotificationListenerService.getSnapshot();
    private LinearLayout mPanel;
    private final java.util.Set<String> mExpandedGroups = new java.util.HashSet<>();
    private TextView mBadge;
    private ImageButton mButton;

    NotificationCenterController(
            final DesktopShellActivity activity, final DesktopUiFactory ui) {
        mActivity = activity;
        mUi = ui;
    }

    void start() {
        DesktopNotificationListenerService.addListener(mListener);
        DesktopNotificationListenerService.requestRebindIfGranted(mActivity);
    }

    void stop() {
        DesktopNotificationListenerService.removeListener(mListener);
        final var panels = mActivity.panels();
        final View transientView = panels == null ? null : panels.requestedTransient();
        if (transientView != null && transientView.getTag() instanceof DesktopNotificationListenerService.Entry) {
            panels.hideTransient();
        }
    }

    void refresh() {
        DesktopNotificationListenerService.requestRebindIfGranted(mActivity);
        handleSnapshot(DesktopNotificationListenerService.getSnapshot());
    }

    LinearLayout createPanel() {
        mPanel = new LinearLayout(mActivity);
        mPanel.setOrientation(LinearLayout.VERTICAL);
        mPanel.setPadding(dp(14), dp(14), dp(14), dp(12));
        mPanel.setBackground(mUi.popupSurface());
        mPanel.setVisibility(View.GONE);
        mPanel.setClickable(true);
        mPanel.setFocusable(true);
        mPanel.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                DesktopNotificationListenerService.markAllRead();
            }
            @Override public void onViewDetachedFromWindow(View view) { }
        });
        return mPanel;
    }

    View createTaskbarButton(final boolean compact) {
        final FrameLayout container = new FrameLayout(mActivity);
        mButton = mUi.taskbarIconButton(
                R.drawable.ic_notifications,
                R.string.action_notifications,
                compact);
        mButton.setOnClickListener(view -> toggle());
        mActivity.registerAutomationUiElement(
                mButton,
                "taskbar.notifications",
                "button",
                mActivity.getString(R.string.action_notifications));
        container.addView(mButton, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        mBadge = new TextView(mActivity);
        mBadge.setTextColor(Color.WHITE);
        mBadge.setTextSize(9);
        mBadge.setTypeface(Typeface.DEFAULT_BOLD);
        mBadge.setGravity(Gravity.CENTER);
        mBadge.setMinWidth(dp(17));
        mBadge.setMinHeight(dp(17));
        mBadge.setPadding(dp(3), 0, dp(3), 0);
        mBadge.setBackground(mUi.rounded(DANGER, dp(9), DANGER));
        mBadge.setVisibility(View.GONE);
        final FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, dp(17),
                Gravity.TOP | Gravity.END);
        badgeParams.setMargins(0, 0, dp(1), 0);
        container.addView(mBadge, badgeParams);
        updateBadge();
        return container;
    }

    void toggle() {
        final DesktopPanelWindowController panels = mActivity.panels();
        if (panels == null || mPanel == null) {
            return;
        }
        if (panels.isRequested(mPanel)) {
            mActivity.hideAllPanels();
            return;
        }
        mActivity.captureInteractionStackForPanel();
        render();
        final Rect area = mActivity.getDesktopPanelAreaBounds();
        final int margin = dp(8);
        final int width = Math.min(dp(400), Math.max(dp(280), area.width() - 2 * margin));
        final int height = Math.max(dp(180), area.height() - 2 * margin);
        // A full-height sidebar on the workspace's right edge, independent of where the bell is.
        if (!panels.show(mPanel, ShellPanelPlacement.anchored(width, height,
                ShellSurface.TOP | ShellSurface.RIGHT, 0, margin, margin, 0),
                false, "MagicDesk notifications")) {
            mActivity.setErrorStatus("PANEL-001", mActivity.getString(
                    R.string.status_desktop_panel_unavailable));
        }
    }

    private void handleSnapshot(
            final DesktopNotificationListenerService.Snapshot snapshot) {
        if (snapshot == null || mActivity.isActivityUnavailable()) {
            return;
        }
        mSnapshot = snapshot;
        updateBadge();
        final DesktopPanelWindowController panels = mActivity.panels();
        final View transientView = panels == null ? null : panels.requestedTransient();
        if (transientView != null && transientView.getTag() instanceof DesktopNotificationListenerService.Entry shown
                && !snapshot.entries.contains(shown)) {
            panels.hideTransient();
        }
        if (panels != null && panels.isRequested(mPanel)) {
            render();
        }
    }

    private void updateBadge() {
        if (mBadge == null) {
            return;
        }
        final int unread = mSnapshot == null ? 0 : mSnapshot.unreadCount;
        mBadge.setText(unread > 99 ? "99+" : Integer.toString(unread));
        mBadge.setVisibility(unread > 0 ? View.VISIBLE : View.GONE);
        if (mButton == null) {
            return;
        }
        final String description = unread > 0
                ? mActivity.getResources().getQuantityString(
                        R.plurals.notification_count_description,
                        unread,
                        Integer.valueOf(unread))
                : mActivity.getString(R.string.action_notifications);
        mButton.setContentDescription(description);
        mButton.setTooltipText(description);
    }

    private void render() {
        if (mPanel == null) {
            return;
        }
        mPanel.removeAllViews();
        addHeader();
        if (!DesktopNotificationListenerService.isAccessGranted(mActivity)) {
            addAccessState(R.string.notification_access_off, true);
            return;
        }
        if (mSnapshot == null || !mSnapshot.connected) {
            if (mSnapshot != null
                    && !TextUtils.isEmpty(mSnapshot.connectionIssueCode)) {
                addAccessState(mActivity.getString(
                        R.string.notification_listener_reconnect_failed,
                        mSnapshot.connectionIssueCode), false);
            } else {
                addAccessState(
                        R.string.notification_listener_connecting, false);
            }
            return;
        }
        if (mSnapshot.entries.isEmpty()) {
            final TextView empty = new TextView(mActivity);
            empty.setText(R.string.notifications_empty);
            UiAppearance.text(empty, MUTED);
            empty.setTextSize(14);
            empty.setGravity(Gravity.CENTER);
            mPanel.addView(empty, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
            return;
        }

        final ScrollView scroll = new ScrollView(mActivity);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, dp(10), 0, 0);
        final LinearLayout list = new LinearLayout(mActivity);
        list.setOrientation(LinearLayout.VERTICAL);
        for (final NotificationGroups.Group group : NotificationGroups.of(mSnapshot.entries)) {
            addGroup(list, group);
        }
        scroll.addView(list, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        mPanel.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
    }

    /**
     * One application's notifications: a header with expand and clear, then the newest entry,
     * or all of them while expanded.
     */
    private void addGroup(final LinearLayout list,
            final NotificationGroups.Group group) {
        final boolean expanded = mExpandedGroups.contains(group.id());
        final int count = group.entries().size();
        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4), dp(6), 0, dp(4));
        final TextView app = new TextView(mActivity);
        app.setText(count > 1 ? mActivity.getString(R.string.notification_group_title,
                group.appName(), Integer.valueOf(count)) : group.appName());
        UiAppearance.text(app, MUTED);
        app.setTextSize(12);
        app.setTypeface(Typeface.DEFAULT_BOLD);
        app.setSingleLine(true);
        app.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(app, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        if (count > 1) {
            final ImageButton expand = mUi.menuIconButton(R.drawable.ic_chevron_right,
                    expanded ? R.string.notification_group_collapse : R.string.notification_group_expand);
            expand.setRotation(expanded ? -90 : 90);
            expand.setPadding(dp(8), dp(8), dp(8), dp(8));
            expand.setOnClickListener(view -> toggleGroup(group.id()));
            header.addView(expand, new LinearLayout.LayoutParams(dp(32), dp(32)));
            mActivity.registerAutomationUiElement(expand, "notifications.group.expand." + group.id(), "button",
                    mActivity.getString(expanded ? R.string.notification_group_collapse
                            : R.string.notification_group_expand));
        }
        final java.util.List<String> clearable = group.clearableKeys();
        // A single entry keeps only its own dismiss button.
        if (count > 1 && !clearable.isEmpty()) {
            final ImageButton clear = mUi.menuIconButton(R.drawable.ic_close, R.string.notification_group_clear);
            clear.setPadding(dp(9), dp(9), dp(9), dp(9));
            clear.setOnClickListener(view -> {
                if (!DesktopNotificationListenerService.dismissNotifications(clearable)) {
                    mActivity.setErrorStatus("NOTIFICATIONS-002",
                            mActivity.getString(R.string.status_notifications_unavailable));
                }
            });
            header.addView(clear, new LinearLayout.LayoutParams(dp(32), dp(32)));
            mActivity.registerAutomationUiElement(clear, "notifications.group.clear." + group.id(), "button",
                    mActivity.getString(R.string.notification_group_clear));
        }
        list.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        final int shown = expanded ? count : 1;
        for (int index = 0; index < shown; index++) {
            final var entry = group.entries().get(index);
            final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, 0, 0, dp(6));
            final View item = createItem(entry, false);
            list.addView(item, params);
            mActivity.registerAutomationUiElement(item, "notifications.item." + entry.key, "button",
                    TextUtils.isEmpty(entry.title) ? entry.appName : entry.title);
        }
        if (!expanded && count > 1) {
            final TextView more = new TextView(mActivity);
            more.setText(mActivity.getString(R.string.notification_group_more, Integer.valueOf(count - 1)));
            UiAppearance.text(more, ACCENT);
            more.setTextSize(12);
            more.setPadding(dp(8), dp(4), dp(8), dp(6));
            more.setBackground(mUi.flatButtonBackground(dp(8)));
            more.setClickable(true);
            more.setFocusable(true);
            more.setOnClickListener(view -> toggleGroup(group.id()));
            list.addView(more, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        final View gap = new View(mActivity);
        list.addView(gap, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(8)));
    }

    private void toggleGroup(final String id) {
        if (!mExpandedGroups.remove(id)) mExpandedGroups.add(id);
        render();
    }

    private void addHeader() {
        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final int count = mSnapshot == null ? 0 : mSnapshot.entries.size();
        final TextView title = new TextView(mActivity);
        title.setText(mActivity.getString(
                R.string.notifications_title, Integer.valueOf(count)));
        UiAppearance.text(title, TEXT);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        final TextView clear = new TextView(mActivity);
        clear.setText(R.string.action_clear_notifications);
        UiAppearance.text(clear, hasClearableNotifications() ? ACCENT : MUTED);
        clear.setTextSize(13);
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(dp(10), dp(6), dp(10), dp(6));
        clear.setBackground(mUi.flatButtonBackground(dp(8)));
        clear.setEnabled(hasClearableNotifications());
        clear.setClickable(true);
        clear.setFocusable(true);
        clear.setOnClickListener(view -> {
            if (!DesktopNotificationListenerService.clearAllNotifications()) {
                mActivity.setErrorStatus(
                        "NOTIFICATIONS-002",
                        mActivity.getString(
                                R.string.status_notifications_unavailable));
            }
        });
        header.addView(clear, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        mActivity.registerAutomationUiElement(clear, "notifications.clear_all", "button",
                mActivity.getString(R.string.action_clear_notifications));
        mPanel.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private boolean hasClearableNotifications() {
        if (mSnapshot == null || !mSnapshot.connected) {
            return false;
        }
        for (final DesktopNotificationListenerService.Entry entry
                : mSnapshot.entries) {
            if (entry.clearable) {
                return true;
            }
        }
        return false;
    }

    private void addAccessState(
            final int messageResId, final boolean showSettings) {
        addAccessState(mActivity.getString(messageResId), showSettings);
    }

    private void addAccessState(
            final CharSequence text, final boolean showSettings) {
        final LinearLayout state = new LinearLayout(mActivity);
        state.setOrientation(LinearLayout.VERTICAL);
        state.setGravity(Gravity.CENTER);
        state.setPadding(dp(16), dp(20), dp(16), dp(20));
        final TextView message = new TextView(mActivity);
        message.setText(text);
        UiAppearance.text(message, MUTED);
        message.setTextSize(14);
        message.setGravity(Gravity.CENTER);
        state.addView(message, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        if (showSettings) {
            final Button settings = mUi.actionButton(
                    R.string.action_notification_access, ACCENT);
            settings.setOnClickListener(
                    view -> openNotificationAccessSettings());
            final LinearLayout.LayoutParams params =
                    new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, dp(14), 0, 0);
            state.addView(settings, params);
        }
        mPanel.addView(state, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
    }

    private View createItem(
            final DesktopNotificationListenerService.Entry entry,
            final boolean popup) {
        final LinearLayout item = new LinearLayout(mActivity);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setPadding(dp(12), dp(10), dp(10), dp(10));
        item.setBackground(popup ? mUi.rounded(SURFACE, mUi.corner(Corner.MEDIUM), SURFACE)
                : mUi.interactiveRounded(SURFACE, mUi.corner(Corner.MEDIUM), SURFACE));
        item.setClickable(true);
        item.setFocusable(true);
        addItemHeader(item, entry, popup);
        addItemText(item, entry, popup);
        addItemActions(item, entry, popup);
        item.setOnClickListener(view -> openNotification(entry));
        item.setContentDescription(mActivity.getString(
                R.string.notification_item_description,
                entry.appName,
                TextUtils.isEmpty(entry.title) ? entry.text : entry.title));
        return item;
    }

    private void addItemHeader(
            final LinearLayout item,
            final DesktopNotificationListenerService.Entry entry,
            final boolean popup) {
        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final ImageView icon = new ImageView(mActivity);
        icon.setImageDrawable(loadIcon(entry));
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        header.addView(icon, new LinearLayout.LayoutParams(dp(34), dp(34)));
        final TextView app = new TextView(mActivity);
        // In the sidebar the group header already names the application.
        app.setText(popup ? entry.appName : "");
        UiAppearance.text(app, MUTED);
        app.setTextSize(12);
        app.setSingleLine(true);
        app.setEllipsize(TextUtils.TruncateAt.END);
        final LinearLayout.LayoutParams appParams =
                new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        appParams.setMargins(dp(10), 0, dp(8), 0);
        header.addView(app, appParams);
        final TextView time = new TextView(mActivity);
        time.setText(DateFormat.getTimeFormat(mActivity)
                .format(new Date(entry.postTime)));
        UiAppearance.text(time, MUTED);
        time.setTextSize(11);
        time.setSingleLine(true);
        header.addView(time, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        if (entry.clearable) {
            final ImageButton dismiss = mUi.taskbarIconButton(
                    R.drawable.ic_close,
                    R.string.action_dismiss_notification,
                    mActivity.isCompactDesktopPreview());
            dismiss.setPadding(dp(7), dp(7), dp(7), dp(7));
            dismiss.setOnClickListener(view -> {
                final DesktopPanelWindowController panels =
                        mActivity.panels();
                if (popup && panels != null && panels.requestedTransient() == item) {
                    panels.hideTransient();
                }
                DesktopNotificationListenerService.dismissNotification(
                        entry);
            });
            final LinearLayout.LayoutParams params =
                    new LinearLayout.LayoutParams(dp(34), dp(34));
            params.setMargins(dp(6), 0, 0, 0);
            header.addView(dismiss, params);
        }
        item.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void addItemText(
            final LinearLayout item,
            final DesktopNotificationListenerService.Entry entry,
            final boolean popup) {
        if (!TextUtils.isEmpty(entry.title)) {
            final TextView title = new TextView(mActivity);
            title.setText(entry.title);
            UiAppearance.text(title, TEXT);
            title.setTextSize(14);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setMaxLines(popup ? 1 : 2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            final LinearLayout.LayoutParams params =
                    new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, dp(7), 0, 0);
            item.addView(title, params);
        }
        if (!TextUtils.isEmpty(entry.text)) {
            final TextView text = new TextView(mActivity);
            text.setText(entry.text);
            UiAppearance.text(text, TEXT);
            text.setTextSize(13);
            text.setMaxLines(popup ? 2 : 5);
            text.setEllipsize(TextUtils.TruncateAt.END);
            final LinearLayout.LayoutParams params =
                    new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, dp(4), 0, 0);
            item.addView(text, params);
        }
    }

    private void addItemActions(
            final LinearLayout item,
            final DesktopNotificationListenerService.Entry entry,
            final boolean popup) {
        if (entry.actions.isEmpty()) {
            return;
        }
        final LinearLayout actions = new LinearLayout(mActivity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        final int count = Math.min(popup ? 1 : 3, entry.actions.size());
        for (int index = 0; index < count; index++) {
            final DesktopNotificationListenerService.ActionEntry action =
                    entry.actions.get(index);
            final Button button = mUi.smallButton(action.title, ACCENT);
            button.setOnClickListener(view -> invokeAction(entry, action));
            final LinearLayout.LayoutParams params =
                    new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            if (index > 0) {
                params.setMargins(dp(6), 0, 0, 0);
            }
            actions.addView(button, params);
        }
        final LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dp(8), 0, 0);
        item.addView(actions, params);
    }

    private Drawable loadIcon(
            final DesktopNotificationListenerService.Entry entry) {
        if (!mActivity.appProfile().owns(entry.userId)) {
            return mActivity.getDrawable(android.R.drawable.sym_def_app_icon);
        }
        if (entry.icon != null) {
            try {
                final Drawable icon = entry.icon.loadDrawable(mActivity);
                if (icon != null) {
                    return icon;
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "failed to load notification icon for "
                        + entry.packageName, error);
            }
        }
        try {
            return mActivity.getPackageManager()
                    .getApplicationIcon(entry.packageName);
        } catch (PackageManager.NameNotFoundException error) {
            return mActivity.getDrawable(
                    android.R.drawable.sym_def_app_icon);
        }
    }

    private void showPopup(
            final DesktopNotificationListenerService.Entry entry) {
        if (mActivity.isActivityUnavailable()) {
            return;
        }
        final DesktopPanelWindowController panels = mActivity.panels();
        if (!mActivity.isDesktopShell() || entry == null || panels == null
                || isDeviceLocked()) {
            return;
        }
        if (panels.isRequested(mPanel)) {
            DesktopNotificationListenerService.markRead(entry);
            return;
        }
        final View popup = createItem(entry, true);
        popup.setTag(entry);
        final Rect area = mActivity.getDesktopPanelAreaBounds();
        final int areaWidth = area.width();
        final int areaHeight = area.height();
        final int width = Math.max(1, Math.min(dp(380), areaWidth - dp(24)));
        popup.measure(
                View.MeasureSpec.makeMeasureSpec(
                        width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(
                        Math.max(dp(100), areaHeight - dp(24)),
                        View.MeasureSpec.AT_MOST));
        final int height = Math.max(dp(92), popup.getMeasuredHeight());
        if (!panels.showTransient(
                popup, panels.besideComponent(ShellComposition.Kind.NOTIFICATIONS,
                        width, height, true, dp(12), dp(12)), 7000L,
                "MagicDesk notification")) {
            Log.w(TAG, "notification popup panel unavailable");
        }
    }

    private boolean isDeviceLocked() {
        final KeyguardManager manager =
                mActivity.getSystemService(KeyguardManager.class);
        return manager == null || manager.isDeviceLocked();
    }

    private void openNotification(
            final DesktopNotificationListenerService.Entry entry) {
        if (!DesktopNotificationListenerService.isCurrent(entry)) {
            return;
        }
        mActivity.hideAllPanels();
        if (entry.hasContentIntent) {
            AndroidDesktopActionDispatcher.notification(
                    mActivity,
                    entry, null,
                    mActivity.getCurrentDisplayId(),
                    result -> {
                        if (mActivity.isActivityUnavailable()) return;
                        if (result.definitiveFailure() && DesktopNotificationListenerService.isCurrent(entry)) {
                            launchNotificationApplication(entry);
                        } else if (!result.success) {
                            mActivity.setErrorStatus("NOTIFICATIONS-003", result.message);
                        }
                    });
            return;
        }
        launchNotificationApplication(entry);
    }

    private void launchNotificationApplication(
            final DesktopNotificationListenerService.Entry entry) {
        final AppItem app = LauncherAppRepository.findApplication(
                mActivity.getLauncherApps(), mActivity.appProfile()
                        .applicationForUser(entry.userId, entry.packageName));
        if (app != null) {
            mActivity.launchDefault(app);
        } else {
            mActivity.setErrorStatus(
                    "NOTIFICATIONS-003",
                    mActivity.getString(
                            R.string.status_notification_open_failed));
        }
    }

    private void invokeAction(
            final DesktopNotificationListenerService.Entry entry,
            final DesktopNotificationListenerService.ActionEntry action) {
        mActivity.hideAllPanels();
        AndroidDesktopActionDispatcher.notification(
                mActivity,
                entry,
                action.index,
                mActivity.getCurrentDisplayId(),
                result -> {
                    if (!result.success && !mActivity.isActivityUnavailable()) {
                        mActivity.setErrorStatus(
                                "NOTIFICATIONS-004",
                                result.definitiveFailure() ? mActivity.getString(
                                        R.string.status_notification_action_failed) : result.message);
                    }
                });
    }

    private void openNotificationAccessSettings() {
        mActivity.hideAllPanels();
        try {
            final JSONObject parameters = new JSONObject()
                    .put("listenerComponent",
                            DesktopNotificationListenerService
                                    .getComponentName(mActivity)
                                    .flattenToString())
                    .put("mode", "windowed");
            final AndroidDesktopAction action =
                    AndroidDesktopActionCatalog.create(
                            "notification-access",
                            parameters,
                            "notification-center");
            AndroidDesktopActionDispatcher.dispatch(
                    mActivity,
                    action,
                    mActivity.getCurrentDisplayId(),
                    result -> {
                        if (mActivity.isActivityUnavailable()) return;
                        if (result.definitiveFailure()) {
                            openNotificationAccessFallback();
                        } else if (!result.success) {
                            mActivity.setErrorStatus("NOTIFICATIONS-005", result.message);
                        }
                    });
        } catch (Exception error) {
            mActivity.showLaunchFailure(error);
        }
    }

    private void openNotificationAccessFallback() {
        try {
            AndroidDesktopActionDispatcher.dispatch(
                    mActivity,
                    AndroidDesktopActionCatalog.create(
                            "notification-access",
                            new JSONObject().put("mode", "windowed"),
                            "notification-center"),
                    mActivity.getCurrentDisplayId(),
                    result -> {
                        if (!result.success) {
                            mActivity.setErrorStatus(
                                    "NOTIFICATIONS-005",
                                    result.message);
                        }
                    });
        } catch (Exception error) {
            Log.w(TAG, "notification access settings unavailable", error);
            mActivity.showLaunchFailure(error);
        }
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }
}
