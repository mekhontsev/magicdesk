package io.github.mekhontsev.magicdesk;

import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

final class DesktopInputController {
    private final DesktopShellActivity mActivity;

    // Android can dispatch both button events and a DOWN..UP stream for one press.
    private enum ContextPress { NONE, BUTTON, TOUCH }

    private boolean mPanelBackDown;
    private ContextPress mContextPress = ContextPress.NONE;
    private float mContextClickX;
    private float mContextClickY;

    DesktopInputController(final DesktopShellActivity activity) {
        mActivity = activity;
    }

    void onDesktopClick() {
        if (!ShellAccess.requestHideCurrentInputMethod(mActivity.getCurrentDisplayId())) {
            Log.w("MagicDeskInput", "Could not request keyboard dismissal");
        }
    }

    boolean handleTouchEvent(final MotionEvent event) {
        if (!mActivity.isDesktopShell() || event == null) {
            return false;
        }
        final int action = event.getActionMasked();
        final boolean mouse = event.isFromSource(InputDevice.SOURCE_MOUSE);
        if (action == MotionEvent.ACTION_DOWN) {
            // A fresh down owns its coordinates even after a lost release or cancellation.
            if (mouse && hasContextButtonState(event)) {
                beginContextButtonSequence(event, ContextPress.TOUCH);
                return true;
            }
            if (mouse) mContextPress = ContextPress.NONE;
            if (!mActivity.hasVisiblePanel()) mActivity.captureInteractionStackForPanel();
        }
        if (!mouse) return false;
        if (action == MotionEvent.ACTION_CANCEL) return cancelContextPress();
        if (mContextPress == ContextPress.TOUCH) {
            if (action == MotionEvent.ACTION_UP) completeContextButtonClick();
            return true;
        }
        return false;
    }

    boolean handleGenericMotionEvent(final MotionEvent event) {
        if (!mActivity.isDesktopShell() || event == null
                || !event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            return false;
        }
        final int action = event.getActionMasked();
        // Hover boundaries refer to the old or new hover target, not to a button press.
        if (action == MotionEvent.ACTION_HOVER_EXIT || action == MotionEvent.ACTION_HOVER_ENTER) {
            return false;
        }
        if (action == MotionEvent.ACTION_CANCEL) return cancelContextPress();
        final boolean secondary = hasContextButtonState(event);
        if ((action == MotionEvent.ACTION_BUTTON_PRESS && isContextActionButton(event))
                || (secondary && mContextPress == ContextPress.NONE)) {
            if (mContextPress != ContextPress.TOUCH) {
                beginContextButtonSequence(event, ContextPress.BUTTON);
            }
            return true;
        }
        if (mContextPress != ContextPress.NONE && (!secondary || action == MotionEvent.ACTION_UP
                || (action == MotionEvent.ACTION_BUTTON_RELEASE && isContextActionButton(event)))) {
            if (mContextPress == ContextPress.BUTTON) completeContextButtonClick();
            return true;
        }
        return false;
    }

    boolean handleKeyEvent(final KeyEvent event) {
        final int keyCode = event.getKeyCode();
        if (mActivity.isDesktopShell()
                && !mActivity.hasVisiblePanel()
                && mActivity.handleDesktopFileKey(event)) {
            return true;
        }
        if (mActivity.isDesktopShell()
                && (keyCode == KeyEvent.KEYCODE_META_LEFT
                        || keyCode == KeyEvent.KEYCODE_META_RIGHT)) {
            if (event.getAction() == KeyEvent.ACTION_UP
                    && !MagicDeskRuntime.isFullKeyboardShortcutMode()) {
                mActivity.captureInteractionStackForPanel();
                mActivity.toggleStartMenu();
            }
            return true;
        }
        if (mActivity.isDesktopShell() && keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                mActivity.captureInteractionStackForPanel();
                mActivity.showDesktopContextMenu(
                        mActivity.getResources().getDisplayMetrics().widthPixels / 2f,
                        mActivity.getResources().getDisplayMetrics().heightPixels / 2f);
            }
            return true;
        }
        if ((keyCode == KeyEvent.KEYCODE_BACK
                || keyCode == KeyEvent.KEYCODE_ESCAPE)
                && (mActivity.hasVisiblePanel() || mPanelBackDown)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && mActivity.hasVisiblePanel()) {
                mPanelBackDown = true;
                mActivity.resetAltTabState();
                mActivity.hideTopPanel();
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_UP && mPanelBackDown) {
                mPanelBackDown = false;
                return true;
            }
        }
        return false;
    }

    private boolean hasContextButtonState(final MotionEvent event) {
        return (event.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0;
    }

    private boolean isContextActionButton(final MotionEvent event) {
        return event.getActionButton() == MotionEvent.BUTTON_SECONDARY;
    }

    private void beginContextButtonSequence(MotionEvent event, ContextPress owner) {
        mContextPress = owner;
        mContextClickX = event.getRawX();
        mContextClickY = event.getRawY();
        mActivity.captureInteractionStackForPanel();
    }

    private void completeContextButtonClick() {
        mContextPress = ContextPress.NONE;
        // Replacing a panel while its button sequence is still active can
        // route the remaining events to the desktop underneath it.
        mActivity.handleSecondaryClick(mContextClickX, mContextClickY);
    }

    private boolean cancelContextPress() {
        boolean consumed = mContextPress != ContextPress.NONE;
        mContextPress = ContextPress.NONE;
        return consumed;
    }
}
