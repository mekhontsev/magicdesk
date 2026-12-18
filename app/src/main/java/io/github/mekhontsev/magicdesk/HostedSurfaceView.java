package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.util.SparseIntArray;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/** Android input, IME and Surface lifetime, independent of the guest display protocol. */
final class HostedSurfaceView extends SurfaceView implements SurfaceHolder.Callback2 {
    interface SurfaceBinding {
        void changed(android.view.Surface surface, int width, int height);
        default void redraw(Runnable finished) { finished.run(); }
    }
    private final HostedPointerInput pointerInput;
    private final HostedPointerCapture pointerCapture;
    private final HostedCursor cursor = new HostedCursor();
    private HostedSurfaceOutput output;
    private LinuxGamepads gamepads;
    private SurfaceBinding surfaceBinding;
    private boolean inputAllowed = true;
    private boolean keyboardAllowed = true;
    private int frameWidth, frameHeight;
    private HostedViewport viewport = HostedViewport.EMPTY;
    private boolean contentDrag;
    private Runnable beforeInteraction;
    private java.util.function.Consumer<int[]> screenOrigin;
    private boolean ownsOutput = true;
    private Runnable focusBoundary;
    private SparseIntArray keys = new SparseIntArray();
    private boolean borrowedKeyboard;
    private long keyboardGeneration;
    private HostedTextInputConnection textConnection;
    private java.util.function.Predicate<MotionEvent> windowMotion;
    private float rawX, rawY;

    HostedSurfaceView(Context context) {
        super(context);
        pointerInput = new HostedPointerInput(this);
        pointerCapture = new HostedPointerCapture(new HostedPointerCapture.Host() {
            @Override public void request() { requestPointerCapture(); }
            @Override public void release() { releasePointerCapture(); }
            @Override public boolean captured() { return hasPointerCapture(); }
            @Override public void captureActive(boolean active) {
                // Captured mice report relative axes; captured touchpads report contacts.
                requestUnbufferedDispatch(active
                        ? InputDevice.SOURCE_CLASS_TRACKBALL | InputDevice.SOURCE_CLASS_POSITION
                        : InputDevice.SOURCE_CLASS_NONE);
                releasePointer();
            }
        });
        setFocusable(true);
        setFocusableInTouchMode(true);
        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (textConnection != null) textConnection.cursorChanged();
        });
        getHolder().addCallback(this);
    }

    void bind(HostedSurfaceOutput next) {
        bind(next, next == null ? null : next::setSurface);
    }

    void bind(HostedSurfaceOutput next, SurfaceBinding surfaces) {
        bind(next, surfaces, true);
    }

    void bind(HostedSurfaceOutput next, SurfaceBinding surfaces, boolean ownsOutput) {
        release();
        this.ownsOutput = ownsOutput;
        output = next;
        surfaceBinding = next == null ? null : java.util.Objects.requireNonNull(surfaces);
        pointerInput.bind(next);
        updatePointerCapture();
        pointerCapture.bind(next);
        if (output != null && getHolder().getSurface().isValid() && getWidth() > 0 && getHeight() > 0)
            attachSurface(getHolder(), getWidth(), getHeight());
    }

    void frame(int width, int height) {
        frameWidth = width;
        frameHeight = height;
        var next = HostedViewport.fit(getWidth(), getHeight(), width, height);
        boolean moved = !next.equals(viewport);
        viewport = next;
        pointerInput.viewport(viewport);
        updatePointerCapture();
        updateCursor();
        if (moved && textConnection != null) textConnection.cursorChanged();
    }

    void gamepads(LinuxGamepads lease) {
        if (gamepads != null) gamepads.focus(this, false);
        gamepads = lease;
        updateGamepadFocus();
    }

    private void updateGamepadFocus() {
        if (gamepads != null) gamepads.focus(this,
                inputAllowed && output != null && isFocused() && hasWindowFocus());
    }

    private void updatePointerCapture() {
        if (pointerCapture != null) pointerCapture.eligible(inputAllowed && keyboardAllowed && !contentDrag
                && output != null && isAttachedToWindow() && isShown() && isFocused()
                && hasWindowFocus() && viewport.available() && getHolder().getSurface().isValid());
    }

    @Override public void onPointerCaptureChange(boolean captured) {
        super.onPointerCaptureChange(captured);
        pointerCapture.changed(captured);
        DesktopAutomationEventJournal.record("hosted_input", "pointer_capture", true,
                "captured=" + captured + " serial=" + pointerCapture.serial());
    }

    @Override public boolean onCapturedPointerEvent(MotionEvent event) {
        return inputAllowed && pointerInput.captured(event, pointerCapture.serial());
    }

    @Override protected void onDetachedFromWindow() {
        pointerCapture.eligible(false);
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(android.view.View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        updatePointerCapture();
    }

    void cursor(android.graphics.Bitmap image, int hotspotX, int hotspotY, boolean hidden) {
        cursor.set(image, hotspotX, hotspotY, hidden);
        updateCursor();
    }

    private void updateCursor() {
        setPointerIcon(cursor.icon(getContext(), frameWidth > 0 ? viewport.width() / frameWidth : 0));
    }

    @Override public PointerIcon onResolvePointerIcon(MotionEvent event, int pointerIndex) {
        float x = viewport.contentX(event.getX(pointerIndex)), y = viewport.contentY(event.getY(pointerIndex));
        if (contentDrag || !viewport.available() || x < 0 || y < 0 || x >= 1 || y >= 1) return null;
        return getPointerIcon();
    }

    record Geometry(int contentWidth, int contentHeight, float left, float top, float right, float bottom) { }

    /** On-demand UI-thread observation; coordinates are on the containing Android display. */
    Geometry geometry() {
        int[] location = new int[2];
        locateOnScreen(location);
        float left = location[0] + viewport.left(), top = location[1] + viewport.top();
        return new Geometry(frameWidth, frameHeight, left, top, left + viewport.width(), top + viewport.height());
    }

    /** Embedded View roots have local coordinates; their placement owner supplies the display origin. */
    void screenOrigin(java.util.function.Consumer<int[]> origin) { screenOrigin = origin; }

    void locateOnScreen(int[] location) {
        if (screenOrigin == null) getLocationOnScreen(location);
        else screenOrigin.accept(location);
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        viewport = HostedViewport.fit(width, height, frameWidth, frameHeight);
        pointerInput.viewport(viewport);
        updatePointerCapture();
        updateCursor();
    }

    void release() {
        var previousText = textConnection;
        textConnection = null;
        ResourceCleanup.run(() -> { if (previousText != null) previousText.dispose(); },
                this::releaseInput, () -> pointerCapture.bind(null), () -> pointerInput.bind(null),
                this::releaseOutput, () -> pointerInput.viewport(viewport), () -> cursor(null, 0, 0, false));
    }

    private void releaseOutput() {
        var previous = output;
        var binding = surfaceBinding;
        output = null;
        surfaceBinding = null;
        gamepads = null;
        frameWidth = frameHeight = 0;
        viewport = HostedViewport.EMPTY;
        if (previous == null) return;
        if (ownsOutput) previous.close();
        else if (binding != null) binding.changed(null, 0, 0);
    }

    void allowInput(boolean allowed) {
        if (inputAllowed && !allowed) releaseInput();
        inputAllowed = allowed;
        updatePointerCapture();
        updateGamepadFocus();
    }

    void allowKeyboard(boolean allowed) {
        if (keyboardAllowed == allowed) return;
        keyboardAllowed = allowed;
        updatePointerCapture();
        if (!allowed) {
            releaseKeys();
            if (focusBoundary != null) focusBoundary.run();
            else if (output != null) output.blur();
            clearFocus();
        }
        setFocusable(allowed);
        setFocusableInTouchMode(allowed);
    }

    private void releaseInput() {
        if (heldDrag != null) heldDrag.accept(null);
        ResourceCleanup.run(pointerCapture::cancel, () -> { if (gamepads != null) gamepads.focus(this, false); },
                this::releasePointer, this::releaseKeys);
    }

    private void releasePointer() {
        if (!contentDrag) pointerInput.release();
    }

    private void releaseKeys() {
        if (focusBoundary != null) return;
        releaseHeldKeys();
    }

    private void releaseHeldKeys() {
        keyboardGeneration++;
        releaseHeld(keys);
    }

    private void releaseHeld(SparseIntArray owned) {
        if (owned.size() == 0) return;
        final var recipient = output;
        final var batch = owned.clone();
        owned.clear();
        if (owned != keys) {
            for (int i = 0; i < batch.size(); i++) keys.delete(batch.keyAt(i));
        }
        if (recipient == null) return;
        Throwable failure = null;
        for (int i = 0; i < batch.size(); i++) {
            try { recipient.key(batch.keyAt(i), batch.valueAt(i), false); }
            catch (RuntimeException | Error error) { failure = ResourceCleanup.combine(failure, error); }
        }
        ResourceCleanup.rethrowUnchecked(failure);
    }

    @Override protected void onFocusChanged(boolean gain, int direction, android.graphics.Rect previous) {
        super.onFocusChanged(gain, direction, previous);
        updatePointerCapture();
        updateGamepadFocus();
        if (gain && keyboardAllowed && inputAllowed && output != null && hasWindowFocus()) {
            if (focusBoundary != null) focusBoundary.run(); else output.focus();
        }
        else if (!gain && focusBoundary == null) releaseInput();
        if (!gain && focusBoundary != null) focusBoundary.run();
    }

    @Override public void onWindowFocusChanged(boolean gain) {
        super.onWindowFocusChanged(gain);
        updatePointerCapture();
        updateGamepadFocus();
        if (!gain) {
            // A system drag panel may take keyboard focus while Android
            // still delivers the original pointer stream to this surface.
            if (heldDrag != null) releaseHeldKeys();
            else if (focusBoundary == null) {
                releaseInput();
                if (output != null) output.blur();
            }
        } else if (focusBoundary == null && keyboardAllowed && inputAllowed && output != null && isFocused()) output.focus();
        if (focusBoundary != null) focusBoundary.run();
    }

    void focusBoundary(Runnable callback) { focusBoundary = callback; }

    void shareKeyboard(HostedSurfaceView owner) {
        keys = owner.keys;
        borrowedKeyboard = true;
    }

    void leaveKeyboardFamily() {
        if (borrowedKeyboard) keys = new SparseIntArray();
        borrowedKeyboard = false;
    }

    void releaseFamilyInput() {
        ResourceCleanup.run(pointerCapture::cancel, this::releasePointer, this::releaseHeldKeys);
    }

    android.graphics.PointF contentPoint(float x, float y) {
        return new android.graphics.PointF(viewport.contentX(x), viewport.contentY(y));
    }

    private java.util.function.Consumer<android.graphics.PointF> heldDrag;
    boolean canStartContentDrag() {
        return output != null && heldDrag == null && !contentDrag && pointerInput.dragging();
    }

    boolean holdingDrag() { return heldDrag != null; }

    boolean holdDrag(java.util.function.Consumer<android.graphics.PointF> release) {
        if (!canStartContentDrag() || !inputAllowed) return false;
        heldDrag = release;
        return true;
    }

    void endHeldDrag(java.util.function.Consumer<android.graphics.PointF> release) {
        if (heldDrag != release) return;
        heldDrag = null;
        if (focusBoundary != null) focusBoundary.run();
        else if (!hasWindowFocus() && output != null) {
            releasePointer();
            output.blur();
        }
    }
    void beforeInteraction(Runnable action) { beforeInteraction = action; }
    void beginContentDrag() { contentDrag = true; updatePointerCapture(); pointerInput.handoff(); }
    void endContentDrag() { contentDrag = false; updatePointerCapture(); pointerInput.handoff(); }

    @SuppressLint("ClickableViewAccessibility") // HostedPointerInput calls performClick for completed taps.
    @Override public boolean onTouchEvent(MotionEvent event) {
        return motion(event);
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        return motion(event) || super.onGenericMotionEvent(event);
    }

    private boolean motion(MotionEvent event) {
        if (!inputAllowed) return false;
        if (output != null && gamepads != null && gamepads.motion(this, event)) return true;
        rawX = event.getRawX(); rawY = event.getRawY();
        if (windowMotion != null && windowMotion.test(event)) return true;
        if (contentDrag) return true;
        if (heldDrag != null) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_UP -> heldDrag.accept(contentPoint(event.getX(), event.getY()));
                case MotionEvent.ACTION_BUTTON_RELEASE -> {
                    if (event.getActionButton() == MotionEvent.BUTTON_PRIMARY)
                        heldDrag.accept(contentPoint(event.getX(), event.getY()));
                }
                case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
                        heldDrag.accept(null);
            }
        }
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN || event.getActionMasked() == MotionEvent.ACTION_BUTTON_PRESS) {
            if (beforeInteraction != null) beforeInteraction.run();
            if (keyboardAllowed) requestFocus();
        }
        return pointerInput.event(event);
    }

    @Override public boolean onKeyDown(int key, KeyEvent event) { return key(event, true) || super.onKeyDown(key, event); }
    @Override public boolean onKeyUp(int key, KeyEvent event) { return key(event, false) || super.onKeyUp(key, event); }

    boolean mouseNavigationButton(KeyEvent event) {
        return output != null && inputAllowed && HostedPointerInput.navigationKey(event);
    }

    HostedKeyboardShortcuts.Target keyboardShortcuts() {
        if (!keyboardAllowed || !inputAllowed || output == null || !isAttachedToWindow()
                || !isShown() || !isFocused()) return null;
        final long generation = keyboardGeneration;
        return new HostedKeyboardShortcuts.Target() {
            private final SparseIntArray held = new SparseIntArray();
            private boolean valid() {
                return keyboardGeneration == generation && keyboardAllowed && inputAllowed
                        && output != null && isAttachedToWindow() && isShown() && isFocused();
            }
            @Override public boolean key(KeyEvent event) {
                if (!valid()) return false;
                if (mouseNavigationButton(event)) return true;
                boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
                if (down) held.put(event.getKeyCode(), event.getScanCode());
                else held.delete(event.getKeyCode());
                sendKey(event, down);
                return true;
            }
            @Override public void release() {
                if (keyboardGeneration == generation) releaseHeld(held);
                else held.clear();
            }
        };
    }

    private boolean key(KeyEvent event, boolean down) {
        if (mouseNavigationButton(event)) return true;
        if (inputAllowed && output != null && gamepads != null && gamepads.key(this, event)) return true;
        if (!keyboardAllowed || !inputAllowed || output == null || event.getKeyCode() == KeyEvent.KEYCODE_BACK || event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP
                || event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN) return false;
        sendKey(event, down);
        return true;
    }

    private void sendKey(KeyEvent event, boolean down) {
        int scan = event.getScanCode();
        if (down) keys.put(event.getKeyCode(), scan);
        else keys.delete(event.getKeyCode());
        output.key(event.getKeyCode(), scan, down);
    }

    @Override public boolean onCheckIsTextEditor() { return keyboardAllowed && inputAllowed && output != null && output.supportsText(); }

    void windowMotion(java.util.function.Predicate<MotionEvent> receiver) { windowMotion = receiver; }
    android.graphics.PointF pressedPointer() {
        return pointerInput.dragging() ? new android.graphics.PointF(rawX, rawY) : null;
    }
    void cancelPointer() { pointerInput.release(); }
    void beginWindowGesture() { pointerInput.windowGesture(); }

    void textInputChanged() {
        boolean retained = textConnection != null && textConnection.observeGuest();
        android.view.inputmethod.InputMethodManager manager = getContext().getSystemService(
                android.view.inputmethod.InputMethodManager.class);
        if (manager != null && hasWindowFocus()) {
            if (retained && textConnection.sameEditor()) {
                textConnection.update(manager, this);
                return;
            }
            manager.restartInput(this);
            if (!onCheckIsTextEditor()) manager.hideSoftInputFromWindow(getWindowToken(), 0);
            else if (!RuntimeInputCoordinator.hasPhysicalKeyboard()) {
                manager.showSoftInput(this, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }
        }
    }

    @Override public InputConnection onCreateInputConnection(EditorInfo info) {
        if (!onCheckIsTextEditor()) return null;
        HostedSurfaceOutput target = output;
        textConnection = HostedTextInputConnection.create(this, target,
                () -> keyboardAllowed && inputAllowed && output == target,
                event -> key(event, event.getAction() == KeyEvent.ACTION_DOWN), info, textConnection);
        return textConnection;
    }

    @Override public void surfaceCreated(SurfaceHolder holder) { }
    private void attachSurface(SurfaceHolder holder, int width, int height) {
        if (output == null) return;
        surfaceBinding.changed(holder.getSurface(), width, height);
        updatePointerCapture();
        // Window focus may arrive before the first Surface, or remain held while it is replaced.
        if (keyboardAllowed && inputAllowed && hasWindowFocus() && isFocused()) {
            if (focusBoundary != null) focusBoundary.run(); else output.focus();
        }
    }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        attachSurface(holder, width, height);
    }
    @Override public void surfaceRedrawNeeded(SurfaceHolder holder) {
        surfaceRedrawNeededAsync(holder, () -> {});
    }
    @Override public void surfaceRedrawNeededAsync(SurfaceHolder holder, Runnable finished) {
        if (surfaceBinding == null) finished.run();
        else surfaceBinding.redraw(finished);
    }
    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        pointerCapture.eligible(false);
        releaseInput();
        if (surfaceBinding != null) surfaceBinding.changed(null, 0, 0);
    }
}
