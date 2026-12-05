package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.lang.ref.WeakReference;

/** Phone-side touch surface for every external MagicDesk display. */
public final class MagicDeskTouchpadActivity extends Activity {
    private static final String TAG = "MagicDeskTouchpad";
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final String EXTRA_TARGET_DISPLAY_ID =
            "io.github.mekhontsev.magicdesk.extra.TOUCHPAD_DISPLAY_ID";
    private static final Object STATE_LOCK = new Object();
    private static WeakReference<MagicDeskTouchpadActivity> sVisibleActivity =
            new WeakReference<>(null);
    private static int sRequestedDisplayId = Display.INVALID_DISPLAY;
    private static int sRequestedTaskId = -1;

    private DisplayManager mDisplayManager;
    private DisplayManager.DisplayListener mDisplayListener;
    private int mTargetDisplayId = Display.INVALID_DISPLAY;
    private TouchSurface mGestureSurface;
    private FrameLayout mContentContainer;
    private ImageButton mHelpButton;
    private ImageButton mKeyboardButton;
    private boolean mKeyboardPending;
    private ScrollView mHelpView;
    private OnBackInvokedCallback mBackCallback;
    private PopupWindow mTouchSurface;
    private boolean mStarted;
    private final java.util.List<View> mDesktopActions = new java.util.ArrayList<>();

    static void refreshInputControls() {
        final MagicDeskTouchpadActivity activity;
        synchronized (STATE_LOCK) { activity = sVisibleActivity.get(); }
        if (activity != null) { activity.runOnUiThread(activity::updateDesktopActions); }
    }

    private void updateDesktopActions() {
        final boolean desktop = DesktopRuntimeBridge.getDesktopTarget(mTargetDisplayId) != null;
        for (final View view : mDesktopActions) {
            view.setEnabled(desktop);
            view.setAlpha(desktop ? 1f : 0.4f);
        }
        if (mKeyboardButton != null) {
            boolean ready = !mKeyboardPending && mTargetDisplayId > 0
                    && mTargetDisplayId == MagicDeskRuntime.readyInputDisplayId()
                    && !MagicDeskRuntime.inputTransitioning();
            mKeyboardButton.setEnabled(ready);
            mKeyboardButton.setAlpha(ready ? 1f : 0.4f);
        }
    }

    static void open(final Context context, final int displayId) {
        if (context == null || displayId <= Display.DEFAULT_DISPLAY) {
            return;
        }
        final Intent intent = createLaunchIntent(context, displayId);
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
        DesktopShellActivity.setLaunchWindowingMode(
                options, WINDOWING_MODE_FULLSCREEN);
        context.startActivity(intent, options.toBundle());
    }

    static Intent createLaunchIntent(final Context context, final int displayId) {
        return new Intent(context, MagicDeskTouchpadActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_TARGET_DISPLAY_ID, displayId);
    }

    static boolean isRequested(final int displayId) {
        return requestedTaskId(displayId) >= 0;
    }

    static int requestedTaskId(int displayId) {
        synchronized (STATE_LOCK) {
            return displayId > Display.DEFAULT_DISPLAY && sRequestedDisplayId == displayId ? sRequestedTaskId : -1;
        }
    }

    private static void requestDisplay(int displayId, int taskId) {
        if (taskId < 0 || displayId <= Display.DEFAULT_DISPLAY) return;
        final int previous;
        synchronized (STATE_LOCK) {
            previous = sRequestedDisplayId;
            if (previous == displayId && sRequestedTaskId == taskId) return;
            sRequestedDisplayId = displayId;
            sRequestedTaskId = taskId;
        }
        if (previous > Display.DEFAULT_DISPLAY && previous != displayId) MagicDeskRuntime.touchpadRequestChanged(previous);
        MagicDeskRuntime.touchpadRequestChanged(displayId);
    }

    private static void clearRequest(int displayId, int expectedTaskId) {
        synchronized (STATE_LOCK) {
            if (displayId <= Display.DEFAULT_DISPLAY || sRequestedDisplayId != displayId
                    || (expectedTaskId >= 0 && sRequestedTaskId != expectedTaskId)) return;
            sRequestedDisplayId = Display.INVALID_DISPLAY;
            sRequestedTaskId = -1;
        }
        MagicDeskRuntime.touchpadRequestChanged(displayId);
    }

    static boolean isVisible(final int displayId) {
        synchronized (STATE_LOCK) {
            final MagicDeskTouchpadActivity activity = sVisibleActivity.get();
            return activity != null
                    && !activity.isFinishing()
                    && !activity.isDestroyed()
                    && activity.mTargetDisplayId == displayId;
        }
    }

    static boolean startIfRequested(
            final Context context,
            final int displayId) {
        if (!isRequested(displayId)) {
            return false;
        }
        open(context, displayId);
        return true;
    }

    static boolean bringRequestedTaskToFront(
            final Context context,
            final int displayId) {
        final int requestedTask = requestedTaskId(displayId);
        if (context == null || requestedTask < 0) return false;
        final ActivityManager activityManager =
                context.getSystemService(ActivityManager.class);
        if (activityManager == null) {
            return false;
        }
        final ComponentName expected = new ComponentName(
                context, MagicDeskTouchpadActivity.class);
        for (final ActivityManager.AppTask appTask
                : activityManager.getAppTasks()) {
            final ActivityManager.RecentTaskInfo taskInfo =
                    AndroidAppTasks.info(appTask);
            if (taskInfo == null || taskInfo.taskId != requestedTask
                    || (!expected.equals(taskInfo.topActivity) && !expected.equals(taskInfo.baseActivity))) {
                continue;
            }
            if (requestedTaskId(displayId) != requestedTask) return false;
            return AndroidAppTasks.raise(appTask);
        }
        return false;
    }

    static void release(final int displayId) {
        clearRequest(displayId, -1);
        final MagicDeskTouchpadActivity activity;
        synchronized (STATE_LOCK) { activity = sVisibleActivity.get(); }
        if (activity != null) activity.runOnUiThread(() -> {
            if (activity.mTargetDisplayId == displayId && !isRequested(displayId)) activity.finish();
        });
    }

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DesktopTaskDescription.apply(this, R.string.app_name, R.drawable.ic_magicdesk);
        mDisplayManager = getSystemService(DisplayManager.class);
        updateTargetDisplay(getIntent());
        final FrameLayout host = new FrameLayout(this);
        host.setBackgroundColor(Color.BLACK);
        setContentView(host);
        // Touching this child must not take input focus from the external
        // editor. The ordinary Activity remains a valid phone focus/Back host;
        // INPUT_METHOD_NEEDED keeps the child below Android's keyboard.
        mTouchSurface = new PopupWindow(createContent(),
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT, false);
        mTouchSurface.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        mTouchSurface.setIsLaidOutInScreen(true);
        mTouchSurface.setIsClippedToScreen(true);
        mTouchSurface.setAnimationStyle(0);
        mBackCallback = this::handleBack;
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                mBackCallback);
    }

    @Override
    protected void onNewIntent(final Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        updateTargetDisplay(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        mStarted = true;
        synchronized (STATE_LOCK) {
            sVisibleActivity = new WeakReference<>(this);
        }
        recordAutomationVisibility(true);
        DesktopSelfTestPhoneUiObserver.noteTouchpadStarted(mTargetDisplayId);
        registerDisplayListener();
        finishIfTargetUnavailable();
        showTouchSurface();
    }

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        showTouchSurface();
    }

    private void showTouchSurface() {
        final View decor = getWindow().getDecorView();
        if (mStarted && !isFinishing() && mTouchSurface != null
                && !mTouchSurface.isShowing() && decor.getWindowToken() != null) {
            mTouchSurface.showAtLocation(decor, Gravity.TOP | Gravity.LEFT, 0, 0);
        }
    }

    @Override
    protected void onStop() {
        mStarted = false;
        cancelPointerGesture();
        mTouchSurface.dismiss();
        DesktopSelfTestPhoneUiObserver.noteTouchpadStopped(mTargetDisplayId);
        synchronized (STATE_LOCK) {
            if (sVisibleActivity.get() == this) {
                sVisibleActivity.clear();
            }
        }
        recordAutomationVisibility(false);
        unregisterDisplayListener();
        super.onStop();
    }

    private void recordAutomationVisibility(final boolean visible) {
        recordAutomationVisibility(visible, mTargetDisplayId);
    }

    private void recordAutomationVisibility(
            final boolean visible,
            final int displayId) {
        try {
            DesktopAutomationEventJournal.record(
                    "ui",
                    visible ? "touchpad_shown" : "touchpad_hidden",
                    true,
                    "display=" + displayId,
                    new org.json.JSONObject()
                            .put("displayId", displayId)
                            .put("visible", visible));
        } catch (org.json.JSONException ignored) {
            DesktopAutomationEventJournal.record(
                    "ui",
                    visible ? "touchpad_shown" : "touchpad_hidden",
                    true,
                    "display=" + displayId);
        }
    }

    @Override
    protected void onDestroy() {
        if (mTouchSurface != null) {
            mTouchSurface.dismiss();
        }
        if (mBackCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                    mBackCallback);
            mBackCallback = null;
        }
        super.onDestroy();
    }

    private View createContent() {
        final DesktopUiFactory ui = new DesktopUiFactory(this);
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setMotionEventSplittingEnabled(true);
        root.setBackgroundColor(Color.BLACK);
        root.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            final Insets bars = windowInsets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return windowInsets;
        });

        final LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(ui.dp(18), ui.dp(8), ui.dp(8), ui.dp(8));

        final ImageButton close = new ImageButton(this);
        close.setImageResource(R.drawable.ic_close);
        touchpadIcon(close);
        close.setBackgroundColor(Color.TRANSPARENT);
        close.setContentDescription(getString(R.string.action_close));
        close.setTooltipText(getString(R.string.action_close));
        close.setOnClickListener(view -> dismissFromUser());
        header.addView(close, new LinearLayout.LayoutParams(
                ui.dp(48), ui.dp(48)));

        header.addView(new View(this), new LinearLayout.LayoutParams(
                0, 0, 1));

        final ImageButton fullscreen = headerButton(
                R.drawable.ic_arrow_up,
                R.string.touchpad_fullscreen_current_window,
                view -> manageActiveWindow(
                        DesktopWindowAction.FULLSCREEN));
        mDesktopActions.add(fullscreen);
        header.addView(fullscreen, headerButtonParams(ui));

        final ImageButton restore = headerButton(
                R.drawable.ic_arrow_down,
                R.string.touchpad_restore_current_window,
                view -> manageActiveWindow(
                        DesktopWindowAction.RESTORE));
        mDesktopActions.add(restore);
        header.addView(restore, headerButtonParams(ui));

        final ImageButton desktop = new ImageButton(this);
        desktop.setImageResource(R.drawable.ic_show_desktop);
        mDesktopActions.add(desktop);
        updateDesktopActions();
        touchpadIcon(desktop);
        desktop.setBackgroundColor(Color.TRANSPARENT);
        desktop.setContentDescription(
                getString(R.string.touchpad_present_desktop_workspace));
        desktop.setTooltipText(
                getString(R.string.touchpad_present_desktop_workspace));
        desktop.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            presentDesktopWorkspace();
        });
        header.addView(desktop, new LinearLayout.LayoutParams(
                ui.dp(48), ui.dp(48)));

        mHelpButton = new ImageButton(this);
        mHelpButton.setImageResource(R.drawable.ic_help);
        touchpadIcon(mHelpButton);
        mHelpButton.setBackgroundColor(Color.TRANSPARENT);
        mHelpButton.setContentDescription(
                getString(R.string.touchpad_help));
        mHelpButton.setTooltipText(getString(R.string.touchpad_help));
        mHelpButton.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            toggleHelp();
        });
        header.addView(mHelpButton, new LinearLayout.LayoutParams(
                ui.dp(48), ui.dp(48)));

        header.addView(headerButton(R.drawable.ic_mouse_pointer,
                R.string.touchpad_release_cursor, view -> releaseCursor()), headerButtonParams(ui));
        mKeyboardButton = headerButton(R.drawable.ic_keyboard, R.string.touchpad_show_keyboard,
                view -> showKeyboard());
        header.addView(mKeyboardButton, headerButtonParams(ui));
        updateDesktopActions();

        final HorizontalScrollView toolbar = new HorizontalScrollView(this);
        toolbar.setFillViewport(true);
        toolbar.addView(header);
        root.addView(toolbar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        mGestureSurface = new TouchSurface(this);
        mGestureSurface.setBackgroundColor(Color.BLACK);
        mContentContainer = new FrameLayout(this);
        final FrameLayout.LayoutParams surfaceParams =
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT);
        surfaceParams.setMargins(
                ui.dp(12), 0, ui.dp(12), ui.dp(12));
        mContentContainer.addView(mGestureSurface, surfaceParams);
        root.addView(mContentContainer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1));
        return root;
    }

    private ImageButton headerButton(
            final int iconResource,
            final int descriptionResource,
            final View.OnClickListener listener) {
        final ImageButton button = new ImageButton(this);
        button.setImageResource(iconResource);
        touchpadIcon(button);
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setContentDescription(getString(descriptionResource));
        button.setTooltipText(getString(descriptionResource));
        button.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            listener.onClick(view);
        });
        return button;
    }

    private static LinearLayout.LayoutParams headerButtonParams(
            final DesktopUiFactory ui) {
        return new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48));
    }

    private static void touchpadIcon(ImageButton button) {
        button.setImageTintList(new android.content.res.ColorStateList(
                new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {android.R.attr.state_selected}, new int[0]},
                new int[] {0xff777777, 0xff80caff, Color.WHITE}));
    }

    private void manageActiveWindow(final DesktopWindowAction shortcut) {
        if (DesktopRuntimeBridge.getDesktopTarget(mTargetDisplayId) == null) { return; }
        hideHelp();
        DesktopOperations.manageActiveWindow(shortcut);
    }

    private void showKeyboard() {
        if (mKeyboardPending) return;
        hideHelp();
        mKeyboardPending = true;
        updateDesktopActions();
        final int displayId = mTargetDisplayId;
        MagicDeskRuntime.showInputKeyboard(displayId, result -> runOnUiThread(() -> {
            mKeyboardPending = false;
            if (isDestroyed() || isFinishing()) return;
            updateDesktopActions();
            if (!result.success && displayId == mTargetDisplayId)
                Toast.makeText(this, getString(R.string.touchpad_keyboard_failed, result.message),
                        Toast.LENGTH_LONG).show();
        }));
    }

    private void releaseCursor() {
        // Android revokes pointer capture when focus leaves the capturing display.
        // Raise this phone task without changing where the touchpad sends its input.
        final ActivityManager tasks = getSystemService(ActivityManager.class);
        if (tasks != null) {
            try {
                tasks.moveTaskToFront(getTaskId(), 0);
                return;
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not focus the phone touchpad", error);
            }
        }
        Toast.makeText(this, R.string.touchpad_release_cursor_failed, Toast.LENGTH_SHORT).show();
    }

    private void presentDesktopWorkspace() {
        final DesktopDisplayTarget target =
                DesktopRuntimeBridge.getDesktopTarget(mTargetDisplayId);
        if (target != null && target.workspaceDisplayId == mTargetDisplayId) {
            DesktopOperations.presentDesktopWorkspace(target, null);
        }
    }

    private void toggleHelp() {
        if (mHelpView != null) {
            hideHelp();
            return;
        }
        if (mContentContainer == null) {
            return;
        }
        final DesktopUiFactory ui = new DesktopUiFactory(this);
        mHelpView = TouchpadHelpContent.create(this, ui);
        final FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT);
        params.setMargins(ui.dp(12), 0, ui.dp(12), ui.dp(12));
        mContentContainer.addView(mHelpView, params);
        mHelpButton.setSelected(true);
    }

    private void hideHelp() {
        if (mHelpView == null) {
            return;
        }
        if (mContentContainer != null) {
            mContentContainer.removeView(mHelpView);
        }
        mHelpView = null;
        if (mHelpButton != null) {
            mHelpButton.setSelected(false);
        }
    }

    private void handleBack() {
        if (mHelpView != null) {
            hideHelp();
            return;
        }
        dismissFromUser();
    }

    private void cancelPointerGesture() {
        if (mGestureSurface != null) mGestureSurface.cancelGesture();
    }

    private void updateTargetDisplay(final Intent intent) {
        final int targetDisplayId = intent == null
                ? Display.INVALID_DISPLAY
                : intent.getIntExtra(
                        EXTRA_TARGET_DISPLAY_ID,
                        Display.INVALID_DISPLAY);
        if (PhoneTouchpadController.isSupported(targetDisplayId)) {
            // All entry points, including notifications, commit only an accepted Activity target.
            requestDisplay(targetDisplayId, getTaskId());
        } else {
            clearRequestedDisplay();
        }
        if (targetDisplayId == mTargetDisplayId) {
            finishIfTargetUnavailable();
            return;
        }

        final int previousDisplayId = mTargetDisplayId;
        final boolean visible;
        synchronized (STATE_LOCK) {
            visible = sVisibleActivity.get() == this;
        }
        if (visible && previousDisplayId > Display.DEFAULT_DISPLAY) {
            recordAutomationVisibility(false, previousDisplayId);
            DesktopSelfTestPhoneUiObserver.noteTouchpadStopped(
                    previousDisplayId);
        }

        cancelPointerGesture();
        mTargetDisplayId = targetDisplayId;

        if (visible && targetDisplayId > Display.DEFAULT_DISPLAY) {
            recordAutomationVisibility(true, targetDisplayId);
            DesktopSelfTestPhoneUiObserver.noteTouchpadStarted(
                    targetDisplayId);
        }
        finishIfTargetUnavailable();
    }

    private void registerDisplayListener() {
        if (mDisplayManager == null || mDisplayListener != null) {
            return;
        }
        mDisplayListener = new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(final int displayId) {
            }

            @Override
            public void onDisplayRemoved(final int displayId) {
                if (displayId == mTargetDisplayId) {
                    finish();
                }
            }

            @Override
            public void onDisplayChanged(final int displayId) {
                if (displayId == mTargetDisplayId) {
                    finishIfTargetUnavailable();
                }
            }
        };
        mDisplayManager.registerDisplayListener(mDisplayListener, null);
    }

    private void unregisterDisplayListener() {
        if (mDisplayManager != null && mDisplayListener != null) {
            mDisplayManager.unregisterDisplayListener(mDisplayListener);
        }
        mDisplayListener = null;
    }

    private void finishIfTargetUnavailable() {
        if (mTargetDisplayId <= Display.DEFAULT_DISPLAY
                || !PhoneTouchpadController.isSupported(mTargetDisplayId)
                || mDisplayManager == null
                || mDisplayManager.getDisplay(mTargetDisplayId) == null) {
            clearRequestedDisplay();
            finish();
        }
    }

    private void dismissFromUser() {
        clearRequestedDisplay();
        finish();
    }

    private void clearRequestedDisplay() {
        clearRequest(mTargetDisplayId, getTaskId());
    }

    private final class TouchSurface extends View {
        private final GestureDetector mGestureDetector;
        private final TouchpadPointerMotion mPointerMotion =
                new TouchpadPointerMotion();
        private final float mTouchSlop;
        private float mLastX;
        private float mLastY;
        private float mTravel;
        private float mPendingScroll;
        private float mPendingDragX;
        private float mPendingDragY;
        private boolean mGestureActive;
        private boolean mPointerDragActive;
        private boolean mUsedTwoFingers;
        private boolean mScrolling;
        private boolean mLongPressHandled;
        private boolean mInputResultLogged;

        TouchSurface(final Context context) {
            super(context);
            mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            mGestureDetector = new GestureDetector(
                    context,
                    new GestureDetector.SimpleOnGestureListener() {
                        @Override
                        public boolean onDown(final MotionEvent event) {
                            return true;
                        }

                        @Override
                        public void onLongPress(final MotionEvent event) {
                            if (!mUsedTwoFingers && !mScrolling) {
                                mLongPressHandled = true;
                                mPendingDragX = 0.0f;
                                mPendingDragY = 0.0f;
                                performHapticFeedback(
                                        HapticFeedbackConstants.CONFIRM);
                            }
                        }
                    });
            setClickable(true);
        }

        @Override
        public boolean onTouchEvent(final MotionEvent event) {
            final int action = event.getActionMasked();
            if (action != MotionEvent.ACTION_DOWN && !mGestureActive) return true;
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    cancelGesture();
                    mGestureActive = true;
                    mLastX = event.getX();
                    mLastY = event.getY();
                    mTravel = 0.0f;
                    mPendingScroll = 0.0f;
                    mPendingDragX = 0.0f;
                    mPendingDragY = 0.0f;
                    mUsedTwoFingers = false;
                    mScrolling = false;
                    mLongPressHandled = false;
                    mGestureDetector.onTouchEvent(event);
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                    if (event.getPointerCount() >= 2) {
                        finishPointerDrag();
                        stopPointerMotion();
                        mUsedTwoFingers = true;
                        mLastX = averageX(event);
                        mLastY = averageY(event);
                    }
                    mGestureDetector.onTouchEvent(event);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    handleMove(event);
                    mGestureDetector.onTouchEvent(event);
                    return true;
                case MotionEvent.ACTION_POINTER_UP:
                    mGestureDetector.onTouchEvent(event);
                    return true;
                case MotionEvent.ACTION_UP:
                    mGestureDetector.onTouchEvent(event);
                    if (mPointerDragActive) {
                        finishPointerDrag();
                    } else if (mUsedTwoFingers) {
                        if (!mScrolling) {
                            click(MotionEvent.BUTTON_SECONDARY);
                        }
                    } else if (mLongPressHandled) {
                        click(MotionEvent.BUTTON_SECONDARY);
                    } else if (!mLongPressHandled && mTravel <= mTouchSlop) {
                        performClick();
                    }
                    resetGesture();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    mGestureDetector.onTouchEvent(event);
                    finishPointerDrag();
                    resetGesture();
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }

        @Override
        public boolean performClick() {
            super.performClick();
            click(MotionEvent.BUTTON_PRIMARY);
            return true;
        }

        private void handleMove(final MotionEvent event) {
            if (mUsedTwoFingers) {
                if (event.getPointerCount() < 2) {
                    return;
                }
                final float currentX = averageX(event);
                final float currentY = averageY(event);
                final float deltaX = currentX - mLastX;
                final float deltaY = currentY - mLastY;
                mTravel += (float) Math.hypot(deltaX, deltaY);
                mPendingScroll -= deltaY;
                if (mScrolling || mTravel > mTouchSlop) {
                    mScrolling = true;
                    final float scrollStep = Math.max(1.0f, mTouchSlop * 2.0f);
                    reportInputResult(
                            "scroll",
                            MagicDeskRuntime
                                    .scrollPointer(
                                            mTargetDisplayId,
                                            mPendingScroll / scrollStep));
                    mPendingScroll = 0.0f;
                }
                mLastX = currentX;
                mLastY = currentY;
                return;
            }
            final float currentX = event.getX();
            final float currentY = event.getY();
            final float deltaX = currentX - mLastX;
            final float deltaY = currentY - mLastY;
            mTravel += (float) Math.hypot(deltaX, deltaY);
            mLastX = currentX;
            mLastY = currentY;
            if (mLongPressHandled && !mPointerDragActive) {
                mPendingDragX += deltaX;
                mPendingDragY += deltaY;
                if (Math.hypot(mPendingDragX, mPendingDragY)
                        <= mTouchSlop) {
                    return;
                }
                startPointerMotion(event);
                mPointerDragActive = MagicDeskRuntime
                        .setPointerButtonPressed(
                                mTargetDisplayId,
                                MotionEvent.BUTTON_PRIMARY,
                                true);
                reportInputResult("drag", mPointerDragActive);
                mPendingDragX = 0.0f;
                mPendingDragY = 0.0f;
                if (!mPointerDragActive) {
                    stopPointerMotion();
                    return;
                }
                return;
            }
            if (!mPointerMotion.isActive()) {
                if (mTravel > mTouchSlop) startPointerMotion(event);
                return;
            }
            if (!mPointerMotion.move(currentX, currentY)) {
                return;
            }
            final boolean accepted = MagicDeskRuntime.movePointer(
                            mTargetDisplayId,
                            mPointerMotion.deltaX(),
                            mPointerMotion.deltaY());
            reportInputResult("move", accepted);
            if (!accepted) {
                stopPointerMotion();
            }
        }

        private void startPointerMotion(final MotionEvent event) {
            mPointerMotion.start(event.getX(), event.getY());
        }

        private void finishPointerDrag() {
            if (!mPointerDragActive) return;
            mPointerDragActive = false;
            MagicDeskRuntime.setPointerButtonPressed(mTargetDisplayId, MotionEvent.BUTTON_PRIMARY, false);
        }

        private void cancelGesture() {
            if (!mGestureActive) return;
            long now = android.os.SystemClock.uptimeMillis();
            MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
            try {
                onTouchEvent(cancel);
            } finally {
                cancel.recycle();
            }
        }

        private void click(final int button) {
            performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            reportInputResult(
                    "click",
                    MagicDeskRuntime.clickPointer(
                            mTargetDisplayId, button));
        }

        private void reportInputResult(
                final String operation,
                final boolean accepted) {
            if (mInputResultLogged) {
                return;
            }
            mInputResultLogged = true;
            Log.i(TAG, "pointer input operation=" + operation
                    + " accepted=" + accepted
                    + " display=" + mTargetDisplayId);
        }

        private void resetGesture() {
            mGestureActive = false;
            stopPointerMotion();
            mUsedTwoFingers = false;
            mScrolling = false;
            mLongPressHandled = false;
            mTravel = 0.0f;
            mPendingScroll = 0.0f;
            mPendingDragX = 0.0f;
            mPendingDragY = 0.0f;
        }

        private void stopPointerMotion() {
            mPointerMotion.stop();
        }

        private float averageX(final MotionEvent event) {
            float result = 0.0f;
            for (int index = 0; index < event.getPointerCount(); index++) {
                result += event.getX(index);
            }
            return result / event.getPointerCount();
        }

        private float averageY(final MotionEvent event) {
            float result = 0.0f;
            for (int index = 0; index < event.getPointerCount(); index++) {
                result += event.getY(index);
            }
            return result / event.getPointerCount();
        }
    }
}
