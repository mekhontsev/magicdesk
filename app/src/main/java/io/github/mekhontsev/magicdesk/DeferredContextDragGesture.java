package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/** Resolves one pointer gesture into either a deferred context menu or drag. */
final class DeferredContextDragGesture
        implements View.OnTouchListener, View.OnLongClickListener {
    interface Listener {
        boolean onStartDrag(View target, MotionEvent event);

        void onShowContextMenu(View target);

        default boolean onTap(final View target, final MotionEvent event) {
            return false;
        }
    }

    private final Listener mListener;
    private final boolean mRequireLongPressForDrag;
    private final boolean mContextMenuEnabled;
    private final int mTouchSlop;
    private float mDownX;
    private float mDownY;
    private boolean mLongPressRecognized;
    private boolean mDragging;
    private boolean mContextMenuPending;
    private boolean mPrimaryGesture;
    private boolean mDiscardUntilUp;

    DeferredContextDragGesture(
            final View target,
            final boolean requireLongPressForDrag,
            final boolean contextMenuEnabled,
            final Listener listener) {
        mListener = listener;
        mRequireLongPressForDrag = requireLongPressForDrag;
        mContextMenuEnabled = contextMenuEnabled;
        mTouchSlop = ViewConfiguration.get(target.getContext())
                .getScaledTouchSlop();
        target.setOnTouchListener(this);
        target.setOnLongClickListener(contextMenuEnabled
                || requireLongPressForDrag ? this : null);
    }

    void cancelForRebind(final View view) {
        mDiscardUntilUp |= mPrimaryGesture || view.isPressed();
        reset();
        view.cancelPendingInputEvents();
        finishPress(view);
    }

    private static void finishPress(View target) {
        target.cancelLongPress();
        target.setPressed(false);
    }

    @Override
    public boolean onLongClick(final View view) {
        if (!mPrimaryGesture) {
            if (!mContextMenuEnabled) return false;
            mListener.onShowContextMenu(view);
            return true;
        }
        mLongPressRecognized = true;
        mContextMenuPending = mContextMenuEnabled;
        return true;
    }

    @Override
    @SuppressLint("ClickableViewAccessibility")
    public boolean onTouch(final View target, final MotionEvent event) {
        final int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            mDiscardUntilUp = false;
            mDownX = event.getX();
            mDownY = event.getY();
            reset();
            mPrimaryGesture = !event.isFromSource(InputDevice.SOURCE_MOUSE)
                    || (event.getButtonState()
                            & MotionEvent.BUTTON_PRIMARY) != 0;
        } else if (mDiscardUntilUp) {
            if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) mDiscardUntilUp = false;
            return true;
        } else if (action == MotionEvent.ACTION_MOVE
                && mPrimaryGesture
                && !mDragging
                && movedPastSlop(event)
                && (!mRequireLongPressForDrag || mLongPressRecognized)) {
            target.cancelLongPress();
            mContextMenuPending = false;
            mDragging = mListener.onStartDrag(target, event);
            return mDragging;
        } else if (action == MotionEvent.ACTION_UP) {
            if (!mDragging && mContextMenuPending) {
                reset();
                finishPress(target);
                mListener.onShowContextMenu(target);
                return true;
            }
            if (mDragging) {
                reset();
                finishPress(target);
                return true;
            }
            if (mPrimaryGesture) {
                reset();
                final boolean consumed = mListener.onTap(target, event);
                if (consumed) finishPress(target);
                return consumed;
            }
            reset();
        } else if (action == MotionEvent.ACTION_CANCEL) {
            reset();
        }
        return false;
    }

    private boolean movedPastSlop(final MotionEvent event) {
        return Math.abs(event.getX() - mDownX) > mTouchSlop
                || Math.abs(event.getY() - mDownY) > mTouchSlop;
    }

    private void reset() {
        mLongPressRecognized = false;
        mDragging = false;
        mContextMenuPending = false;
        mPrimaryGesture = false;
    }
}
