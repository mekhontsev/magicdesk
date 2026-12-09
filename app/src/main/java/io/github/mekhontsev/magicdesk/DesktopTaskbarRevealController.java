package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import java.util.Set;

/** Resolves automatic chrome visibility and explicit edge/navigation reveals. */
final class DesktopTaskbarRevealController {
    enum Presentation {
        EDGE,
        VISIBLE
    }

    private static final int EDGE_STRIP_HEIGHT_PX = 1;
    private static final long REVEAL_DWELL_MILLIS = 450L;
    private static final long HIDE_DELAY_MILLIS = 300L;

    private final DesktopShellActivity mActivity;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final PointerEdgeRevealState mPointerState =
            new PointerEdgeRevealState();
    private final TouchEdgeRevealState mTouchState =
            new TouchEdgeRevealState();
    private final boolean mTouchEdgeEnabled;
    private final int mTouchSlop;
    private final int mTouchEdgeHeight;

    private boolean mPolicyVisible = true;
    private boolean mAutoHide;
    private boolean mAutomaticHold;
    private boolean mInteractionHold;
    private boolean mStarted;
    private boolean mReleased;
    private ShellPanel.Edge mTouchEdge;
    private String mPointerPanel;

    private final Runnable mRevealTimeout = () -> {
        if (!mReleased && mPointerState.onRevealTimeout()) {
            applyPresentation();
        }
    };

    private final Runnable mHideTimeout = () -> {
        if (!mReleased && mPointerState.onHideTimeout()) {
            applyPresentation();
        }
    };

    DesktopTaskbarRevealController(final DesktopShellActivity activity) {
        mActivity = activity;
        mTouchEdgeEnabled = activity.getCurrentDisplayId()
                == Display.DEFAULT_DISPLAY;
        final ViewConfiguration configuration = ViewConfiguration.get(activity);
        mTouchSlop = configuration.getScaledTouchSlop();
        mTouchEdgeHeight = configuration.getScaledEdgeSlop();
    }

    void start() {
        if (mStarted || mReleased) {
            return;
        }
        mStarted = true;
        final DesktopTaskbarHost taskbarHost = mActivity.taskbarHost();
        if (taskbarHost == null) {
            throw new IllegalStateException("desktop taskbar host is missing");
        }
        taskbarHost.setEdgeInputListener(this::onEdgeInput);
        updateArmedState();
        applyPresentation();
    }

    void setPolicyVisible(final boolean visible) {
        if (mReleased) {
            return;
        }
        if (mPolicyVisible == visible) {
            return;
        }
        mPolicyVisible = visible;
        updateArmedState();
        if (mStarted) {
            applyPresentation();
        }
    }

    void setAutoHide(final boolean enabled) {
        if (mReleased || mAutoHide == enabled) {
            return;
        }
        mAutoHide = enabled;
        updateArmedState();
        if (mStarted) {
            applyPresentation();
        }
    }

    void setVisibilityHolds(final boolean automatic, final boolean interaction) {
        if (mReleased || (mAutomaticHold == automatic && mInteractionHold == interaction)) {
            return;
        }
        mAutomaticHold = automatic;
        mInteractionHold = interaction;
        // The open panel owns visibility until it closes, regardless of input source.
        if (interaction) {
            mTouchState.dismiss();
        }
        updateArmedState();
        if (mStarted) {
            applyPresentation();
        }
    }

    void updateViewport() {
        if (mStarted && !mReleased) {
            final var host = mActivity.taskbarHost();
            if (mPointerPanel != null && (host == null
                    || host.panels().stream().noneMatch(panel -> panel.id().equals(mPointerPanel)))) {
                clearPointerPanel();
            }
            applyPresentation();
        }
    }

    void reveal() {
        if (!mStarted || mReleased || !mTouchEdgeEnabled
                || sharedPresentation() == Presentation.VISIBLE) {
            return;
        }
        applyTouchAction(mTouchState.reveal(), false);
    }

    void release() {
        if (mReleased) {
            return;
        }
        mReleased = true;
        cancelTimers();
        final DesktopTaskbarHost taskbarHost = mActivity.taskbarHost();
        if (taskbarHost != null) {
            taskbarHost.setEdgeInputListener(null);
        }
    }

    private void onEdgeInput(String panel, ShellPanel.Edge edge, boolean inside, final MotionEvent event) {
        if (mReleased || event == null) {
            return;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
            // A sibling panel receives its own direct input. An outside notification
            // can dismiss a reveal, but is never evidence that the pointer entered.
            if (!OutsideTouch.hasLocation(event) || !contains(event.getRawX(), event.getRawY())) {
                mTouchEdge = null;
                applyTouchAction(mTouchState.dismiss(), false);
                applyTimerAction(mPointerState.onPointerExited());
            }
            return;
        }
        if (handleTouchEdgeInput(edge, event)) {
            return;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_HOVER_ENTER:
            case MotionEvent.ACTION_HOVER_MOVE:
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                if (inside) {
                    if (!panel.equals(mPointerPanel)) {
                        boolean previousVisible = mPointerState.isRevealed();
                        clearPointerPanel();
                        mPointerPanel = panel;
                        if (previousVisible) applyPresentation();
                    }
                    applyTimerAction(mPointerState.onPointerEntered());
                } else if (panel.equals(mPointerPanel)) {
                    applyTimerAction(mPointerState.onPointerExited());
                }
                break;
            case MotionEvent.ACTION_UP:
                // Android may already have ended hover before DOWN. Do not invent
                // a new hover on release; the next real hover can cancel dismissal.
            case MotionEvent.ACTION_HOVER_EXIT:
            case MotionEvent.ACTION_CANCEL:
                // Exit may carry the last interior position, not a new hit-test location.
                if (panel.equals(mPointerPanel)) applyTimerAction(mPointerState.onPointerExited());
                break;
            default:
                break;
        }
    }

    private void applyTimerAction(
            final PointerEdgeRevealState.TimerAction action) {
        switch (action) {
            case START_REVEAL:
                mHandler.postDelayed(mRevealTimeout, REVEAL_DWELL_MILLIS);
                break;
            case CANCEL_REVEAL:
                mHandler.removeCallbacks(mRevealTimeout);
                break;
            case START_HIDE:
                mHandler.postDelayed(mHideTimeout, HIDE_DELAY_MILLIS);
                break;
            case CANCEL_HIDE:
                mHandler.removeCallbacks(mHideTimeout);
                break;
            case NONE:
            default:
                break;
        }
    }

    private void applyPresentation() {
        mActivity.shellPresentation().update(resolveShellLayers(
                mPolicyVisible, mAutomaticHold,
                mPointerState.isRevealed(), isExplicitlyRevealed()));
        final TaskbarController taskbar = mActivity.taskbar();
        final DesktopTaskbarHost taskbarHost = mActivity.taskbarHost();
        if (taskbar == null || taskbarHost == null) {
            return;
        }
        taskbarHost.setPresented(true);
        boolean hidden = sharedPresentation() == Presentation.EDGE;
        // Auto-hide keeps status bands; fullscreen policy conceals them with the panels.
        taskbarHost.setReveal(hidden, !mPolicyVisible, edgeThickness(),
                hidden && mPointerState.isRevealed() ? mPointerPanel : null);
    }

    private int edgeThickness() {
        return mTouchEdgeEnabled ? Math.max(1, mTouchEdgeHeight) : EDGE_STRIP_HEIGHT_PX;
    }

    private boolean contains(final float x, final float y) {
        final DesktopTaskbarHost host = mActivity.taskbarHost();
        return host != null && host.contains(x, y);
    }

    static float gestureX(final ShellPanel.Edge edge, final float x, final float y) {
        return edge.vertical() ? y : x;
    }

    static float gestureY(final ShellPanel.Edge edge, final float x, final float y) {
        return switch (edge) {
            case TOP -> -y;
            case BOTTOM -> y;
            case LEFT -> -x;
            case RIGHT -> x;
        };
    }

    private void cancelTimers() {
        mHandler.removeCallbacks(mRevealTimeout);
        mHandler.removeCallbacks(mHideTimeout);
    }

    private void clearPointerPanel() {
        cancelTimers();
        mPointerState.clearPointer();
        mPointerPanel = null;
    }

    private boolean isExplicitlyRevealed() {
        return mInteractionHold || mTouchState.isRevealed();
    }

    private Presentation sharedPresentation() {
        return resolvePresentation(mPolicyVisible, mAutoHide, mAutomaticHold,
                false, isExplicitlyRevealed());
    }

    static Set<ShellSurface.Layer> resolveShellLayers(boolean policyVisible,
            boolean automaticHold, boolean pointerRevealed, boolean explicitlyRevealed) {
        // HOME layers remain naturally occluded by Android tasks. Taskbar auto-hide is a
        // preference for the native taskbar, not a request to hide every external panel.
        if (policyVisible || automaticHold || pointerRevealed || explicitlyRevealed) {
            return Set.of(ShellSurface.Layer.values());
        }
        return Set.of(ShellSurface.Layer.BACKGROUND, ShellSurface.Layer.BOTTOM, ShellSurface.Layer.OVERLAY);
    }

    static Presentation resolvePresentation(
            final boolean policyVisible,
            final boolean autoHide,
            final boolean automaticHold,
            final boolean pointerRevealed,
            final boolean explicitlyRevealed) {
        return automaticHold || (policyVisible && !autoHide) || pointerRevealed || explicitlyRevealed
                ? Presentation.VISIBLE : Presentation.EDGE;
    }

    private void updateArmedState() {
        final boolean armed = resolvePresentation(
                mPolicyVisible, mAutoHide, mAutomaticHold,
                false, mInteractionHold) == Presentation.EDGE;
        if (mPointerState.setArmed(armed)) {
            cancelTimers();
        }
        // A navigation reveal lasts until user input, across HOME visibility changes.
        mTouchState.setArmed(mTouchEdgeEnabled && armed);
    }

    private boolean handleTouchEdgeInput(ShellPanel.Edge edge, final MotionEvent event) {
        final int action = event.getActionMasked();
        if (!mTouchEdgeEnabled
                || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
            return false;
        }
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                mTouchEdge = edge;
                applyTouchAction(mTouchState.onDown(
                        gestureX(mTouchEdge, event.getRawX(), event.getRawY()),
                        gestureY(mTouchEdge, event.getRawX(), event.getRawY())), false);
                break;
            case MotionEvent.ACTION_MOVE:
                if (mTouchEdge == null) return false;
                applyTouchAction(mTouchState.onMove(
                        gestureX(mTouchEdge, event.getRawX(), event.getRawY()),
                        gestureY(mTouchEdge, event.getRawX(), event.getRawY()), mTouchSlop), false);
                break;
            case MotionEvent.ACTION_UP:
                mTouchEdge = null;
                applyTouchAction(mTouchState.onUp(), true);
                break;
            case MotionEvent.ACTION_CANCEL:
                mTouchEdge = null;
                applyTouchAction(mTouchState.onCancel(), false);
                break;
            default:
                break;
        }
        return true;
    }

    private void applyTouchAction(
            final TouchEdgeRevealState.Action action,
            final boolean afterDispatch) {
        if (action == TouchEdgeRevealState.Action.NONE) {
            return;
        }
        if (afterDispatch) {
            mHandler.post(() -> {
                if (!mReleased) {
                    applyPresentation();
                }
            });
        } else {
            applyPresentation();
        }
    }
}
