package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.graphics.Matrix;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;

/** The same source binding, geometry and input path for an Activity or a Presentation. */
final class DisplayViewerContent implements SurfaceHolder.Callback, DisplayManager.DisplayListener {
    private final FrameLayout mFrame;
    private final DisplayManager mDisplays;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final DisplayViewerConnection mConnection = new DisplayViewerConnection(this::connectionFailed);
    private final KeyboardShortcutStateMachine mDisplayKeys = new KeyboardShortcutStateMachine();
    private DisplayPresentations.Session mSession;
    private SurfaceView mSurface;
    private long mRenderedBinding = -1;
    private DisplayViewport mViewport;
    private final Matrix mPointerTransform = new Matrix();
    private boolean mAttached;
    private boolean mTouching;
    private Object mGeometryRead;

    DisplayViewerContent(FrameLayout frame) {
        mFrame = frame;
        mDisplays = frame.getContext().getSystemService(DisplayManager.class);
        mDisplays.registerDisplayListener(this, mMain);
        mFrame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fit());
    }

    void bind(DisplayPresentations.Session session) {
        if (session != mSession || session != null && session.bindingGeneration != mRenderedBinding) {
            mSession = session;
            mRenderedBinding = session == null ? -1 : session.bindingGeneration;
            mGeometryRead = null;
            mAttached = false;
            mTouching = false;
            mConnection.close();
            removeSurface();
            if (session != null) {
                createSurface();
                fit();
                attachWhenSized();
            }
        }
        refreshSourceGeometry();
    }

    void resetKeys() { mDisplayKeys.reset(); }

    void close() {
        mDisplays.unregisterDisplayListener(this);
        bind(null);
    }

    private void connectionFailed(Throwable error) {
        mAttached = false;
        mTouching = false;
        if (mSession != null) DisplayPresentations.failed(mSession, error);
    }

    private void createSurface() {
        // setSurface schedules compositor work. Its return does not mean the
        // previous producer disconnected, so a different source gets its own
        // BufferQueue rather than racing to reconnect the previous consumer.
        mSurface = new SurfaceView(mFrame.getContext());
        mSurface.setSecure(mSession.source.protectedContent());
        mSurface.setFocusableInTouchMode(true);
        mSurface.setContentDescription(mFrame.getContext().getString(R.string.display_viewer));
        mSurface.getHolder().setFixedSize(mSession.source.width, mSession.source.height);
        mSurface.getHolder().addCallback(this);
        mSurface.setOnTouchListener((v, event) -> forwardMotion(event));
        mSurface.setOnGenericMotionListener((v, event) -> forwardMotion(event));
        mFrame.addView(mSurface, 0, new FrameLayout.LayoutParams(1, 1));
    }

    private void removeSurface() {
        if (mSurface == null) return;
        mSurface.getHolder().removeCallback(this);
        mFrame.removeView(mSurface);
        mSurface = null;
    }

    void detach(BuiltInWindowLauncher.Callback completion) {
        mAttached = false;
        mTouching = false;
        mConnection.close(completion);
    }

    private void fit() {
        if (mSession == null || mSurface == null || mFrame.getWidth() <= 0 || mFrame.getHeight() <= 0) return;
        final DisplayViewport viewport = DisplayViewport.fit(mSession.source.width,
                mSession.source.height, mFrame.getWidth(), mFrame.getHeight());
        mViewport = viewport;
        mPointerTransform.setScale(viewport.sourceScaleX(), viewport.sourceScaleY());
        final FrameLayout.LayoutParams old = (FrameLayout.LayoutParams) mSurface.getLayoutParams();
        if (old.width == viewport.width && old.height == viewport.height
                && old.leftMargin == viewport.left && old.topMargin == viewport.top) return;
        final FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(viewport.width, viewport.height);
        params.leftMargin = viewport.left;
        params.topMargin = viewport.top;
        mSurface.setLayoutParams(params);
    }

    private void attachWhenSized() {
        if (mSession == null || mSurface == null || mAttached || mSession.closed
                || !mSurface.getHolder().getSurface().isValid()) return;
        final android.graphics.Rect size = mSurface.getHolder().getSurfaceFrame();
        final DesktopDisplayInfo source = mSession.source;
        if (size.width() != source.width || size.height() != source.height) return;
        mAttached = true;
        final DisplayPresentations.Session session = mSession;
        final DisplayPresentationMode mode = session.outputAttachment
                ? DisplayPresentationMode.forSource(source) : DisplayPresentationMode.MIRROR;
        mConnection.attach(source, session.output, mode,
                mSurface.getHolder().getSurface(), mSurface.getSurfaceControl(), error -> {
            if (session != mSession || session.closed
                    || !source.uniqueId.equals(session.source.uniqueId)) return;
            if (error == null) {
                DisplayPresentations.attached(mSession);
            } else { mAttached = false; DisplayPresentations.failed(mSession, error); }
        });
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        if (mSurface != null && holder == mSurface.getHolder()) attachWhenSized();
    }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (mSurface != null && holder == mSurface.getHolder()) attachWhenSized();
    }
    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        if (mSurface == null || holder != mSurface.getHolder()) return;
        mAttached = false;
        if (mSession != null) DisplayPresentations.detached(mSession);
        mTouching = false;
        mConnection.close();
    }

    private boolean forwardMotion(MotionEvent event) {
        if (mSession == null || mSurface == null || !mAttached || !mSession.ready || mViewport == null
                || mSurface.getWidth() <= 0 || mSurface.getHeight() <= 0) return false;
        final int action = event.getActionMasked();
        final boolean inside = mViewport.contains(event.getX() + mViewport.left, event.getY() + mViewport.top);
        if (!mTouching && !inside) return false;
        if (action == MotionEvent.ACTION_DOWN) { mTouching = true; mSurface.requestFocus(); }
        mConnection.motion(event, mPointerTransform);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) mTouching = false;
        return true;
    }

    boolean key(KeyEvent event, Activity activity) {
        if (mSession != null && mSession.ready && !mSession.closed && mSurface != null
                && HostedPointerInput.navigationKey(event)) {
            if (mAttached) mConnection.key(event);
            return true;
        }
        final var shortcut = mDisplayKeys.accept(event.getKeyCode(), event.getAction() == KeyEvent.ACTION_DOWN,
                event.getRepeatCount(), event.isCtrlPressed(), event.isAltPressed(),
                event.isShiftPressed(), event.isMetaPressed(), false);
        switch (shortcut.action) {
            case DISPLAY_FORWARD, DISPLAY_REVERSE -> DisplaySwitchController.advance(mFrame.getDisplay().getDisplayId(),
                    activity, shortcut.action == KeyboardShortcutStateMachine.Action.DISPLAY_REVERSE);
            case DISPLAY_COMMIT -> DisplaySwitchController.commit();
            case DISPLAY_CANCEL -> DisplaySwitchController.cancel();
            default -> { }
        }
        if (shortcut.consumed) return true;
        if (mSession != null && mSession.ready && mSurface != null && mSurface.hasFocus()
                && event.getKeyCode() != KeyEvent.KEYCODE_BACK
                && event.getKeyCode() != KeyEvent.KEYCODE_VOLUME_UP
                && event.getKeyCode() != KeyEvent.KEYCODE_VOLUME_DOWN) {
            mConnection.key(event);
            return true;
        }
        return false;
    }

    @Override public void onDisplayAdded(int displayId) { }
    @Override public void onDisplayChanged(int displayId) {
        if (mSession != null && displayId == mSession.source.id) refreshSourceGeometry();
    }

    private void refreshSourceGeometry() {
        if (mSession == null || mSession.closed || mSession.change != null || mGeometryRead != null) return;
        final android.view.Display display = mDisplays.getDisplay(mSession.source.id);
        if (display == null) return;
        final android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        mFrame.getContext().createDisplayContext(display).getDisplay().getRealMetrics(metrics);
        if (metrics.widthPixels == mSession.source.width && metrics.heightPixels == mSession.source.height
                && metrics.densityDpi == mSession.source.densityDpi) return;
        // Refresh only after an actual geometry change, not for frame/rate or
        // power notifications. Source identity and dimensions come from the
        // shared privileged catalog; no task observer or periodic query.
        final Object read = new Object();
        mGeometryRead = read;
        final DisplayPresentations.Session session = mSession;
        DisplayOperations.readDisplays((displays, error) -> mMain.post(() -> {
            if (mGeometryRead != read) return;
            try {
                if (session.closed || session.change != null) return;
                if (error != null) {
                    DisplayPresentations.failed(session, new IllegalStateException(error));
                    return;
                }
                for (DesktopDisplayInfo source : displays) {
                    if (source.id == session.source.id && source.uniqueId.equals(session.source.uniqueId)) {
                        DisplayPresentations.updateGeometry(session, source);
                        return;
                    }
                }
                DisplayPresentations.detach(session);
            } finally {
                if (mGeometryRead == read) mGeometryRead = null;
            }
        }));
    }
    @Override public void onDisplayRemoved(int displayId) {
        if (mSession != null && (displayId == mSession.source.id || displayId == mSession.output.id)) {
            DisplayPresentations.detach(mSession);
        }
    }
}
