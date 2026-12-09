package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Hosts desktop panels as child windows of the persistent desktop chrome task. */
final class DesktopPanelWindowController {
    private static final String TAG = "MagicDeskPanels";
    private static final Object REGISTRY_LOCK = new Object();
    private static final Map<Integer, DesktopPanelWindowController> CONTROLLERS =
            new HashMap<>();
    private static final Map<Integer, HostRegistration> HOSTS =
            new HashMap<>();

    interface ChildInputListener {
        void onSecondaryClick(float x, float y);
    }

    interface PanelVisibilityListener {
        void onPanelVisibilityChanged(View panel, boolean visible);
    }

    private final int mDisplayId;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final PanelVisibilityListener mPanelVisibilityListener;
    private final DesktopPanelFocusGate mFocusGate;
    private final DesktopShellLayout mLayout;
    private final java.util.Set<ShellWindow> mShellWindows = new java.util.LinkedHashSet<>();
    private final Map<View, UiPanelWindow> mDecorations = new java.util.IdentityHashMap<>();
    private ShellWindow mKeyboardShell;
    private DesktopSurfaceParent mSurfaceParent;
    private ShellLayoutScope.Binding mPanelLayout;
    private ShellLayoutScope.Binding mChildLayout;
    private ShellLayoutScope.Binding mTransientLayout;
    private ShellPanelPlacement mPanelPlacement;
    private ShellPanelPlacement mChildPlacement;
    private ShellPanelPlacement mTransientPlacement;
    private final Runnable mLayoutChanged = this::relayout;
    private boolean mRelayout;
    private final Rect mBounds = new Rect();
    private final Rect mChildBounds = new Rect();
    private List<Rect> mInteractionOwnerBounds = List.of();

    private DesktopChromeActivity mHostActivity;
    private WindowManager mWindowManager;
    private IBinder mWindowToken;
    private HostLaunch mPendingHostLaunch;
    private boolean mReleased;
    private boolean mClearingHost;

    private View mVisiblePanel;
    private String mVisibleTitle = "";
    private WindowManager.LayoutParams mVisibleParams;
    private boolean mVisibleRequested;
    private boolean mVisibleAdded;
    private boolean mVisibleFocusable;

    private View mChildPanel;
    private UiPanelWindow mChildDecoration;
    private FrameLayout mChildHost;
    private String mChildTitle = "";
    private WindowManager.LayoutParams mChildParams;
    private boolean mChildRequested;
    private boolean mChildAdded;
    private boolean mChildFocusable;
    private View mOwnerFocusBeforeChild;

    private View mTransientView;
    private WindowManager.LayoutParams mTransientParams;
    private boolean mTransientRequested;
    private boolean mTransientAdded;
    private long mTransientDurationMillis;
    private final Runnable mTransientTimeout = this::hideTransient;

    private DesktopDialogPresenter.Factory mDialogFactory;
    private AlertDialog mDialog;

    DesktopPanelWindowController(
            final Context context,
            final int displayId,
            final DesktopShellLayout layout,
            final PanelVisibilityListener panelVisibilityListener) {
        mDisplayId = displayId;
        mLayout = layout;
        mPanelVisibilityListener = panelVisibilityListener;
        mFocusGate = new DesktopPanelFocusGate(
                (focusable, callback) -> MagicDeskRuntime.setDesktopChromeFocusable(
                        mDisplayId, mHostActivity.getTaskId(), focusable, callback),
                this::attachRequestedWindows,
                this::failHostLaunch);
        final DisplayManager displayManager = context.getSystemService(
                DisplayManager.class);
        final Display display = displayManager == null
                ? null : displayManager.getDisplay(displayId);
        if (display == null) {
            Log.w(TAG, "display not found: " + displayId);
            CompatibilityDiagnostics.record(
                    "PANEL-002", "Cannot create desktop panels",
                    "Display not found: " + displayId);
            mReleased = true;
            return;
        }
        final HostRegistration host;
        synchronized (REGISTRY_LOCK) {
            CONTROLLERS.put(Integer.valueOf(displayId), this);
            host = HOSTS.get(Integer.valueOf(displayId));
        }
        if (host != null) {
            attachHost(host.activity, host.windowManager, host.windowToken);
        }
        mLayout.listen(mLayoutChanged);
    }

    static void registerActivity(
            final int displayId,
            final DesktopChromeActivity activity,
            final WindowManager windowManager,
            final IBinder windowToken) {
        if (displayId == Display.INVALID_DISPLAY || activity == null
                || windowManager == null || windowToken == null) {
            return;
        }
        final DesktopPanelWindowController controller;
        synchronized (REGISTRY_LOCK) {
            HOSTS.put(Integer.valueOf(displayId), new HostRegistration(
                    activity, windowManager, windowToken));
            controller = CONTROLLERS.get(Integer.valueOf(displayId));
        }
        if (controller != null) {
            controller.attachHost(activity, windowManager, windowToken);
        }
    }

    static void unregisterActivity(
            final int displayId,
            final DesktopChromeActivity activity) {
        final DesktopPanelWindowController controller;
        synchronized (REGISTRY_LOCK) {
            final HostRegistration host = HOSTS.get(Integer.valueOf(displayId));
            if (host != null && host.activity == activity) {
                HOSTS.remove(Integer.valueOf(displayId));
            }
            controller = CONTROLLERS.get(Integer.valueOf(displayId));
        }
        if (controller != null) {
            controller.detachHost(activity);
        }
    }

    ShellLayoutScope shellScope() { return mLayout.scope(); }

    static ShellLayout.Snapshot layoutForDisplay(int displayId) {
        final DesktopPanelWindowController controller;
        synchronized (REGISTRY_LOCK) { controller = CONTROLLERS.get(displayId); }
        return controller == null || controller.mReleased ? null : controller.mLayout.snapshot();
    }

    /** Borrows only an existing Desktop host; independent tools never create this container. */
    static DesktopSurfaceParent.Lease borrowSurfaceParent(int displayId) {
        if (android.os.Build.VERSION.SDK_INT < 35)
            throw new UnsupportedOperationException("Desktop surfaces require Android 15");
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Surface parent requires main thread");
        final DesktopPanelWindowController controller;
        synchronized (REGISTRY_LOCK) { controller = CONTROLLERS.get(displayId); }
        if (controller == null || controller.mReleased || controller.mClearingHost
                || controller.mHostActivity == null)
            throw new IllegalStateException("Desktop surface parent is unavailable");
        return controller.acquireSurfaceParent();
    }

    private DesktopSurfaceParent.Lease acquireSurfaceParent() {
        if (mSurfaceParent != null) return mSurfaceParent.borrow();
        final var parent = new DesktopSurfaceParent(released -> {
            if (mSurfaceParent == released) mSurfaceParent = null;
        });
        mSurfaceParent = parent;
        final var lease = parent.borrow();
        prepareTrustedHost(() -> mSurfaceParent == parent, () -> {
            if (mHostActivity == null) throw new IllegalStateException("Desktop host unavailable");
            parent.attach(mHostActivity, mWindowManager, mWindowToken);
        }, parent::fail);
        return lease;
    }

    void releaseShellKeyboard() { if (mKeyboardShell != null) mKeyboardShell.releaseKeyboard(); }

    HostedShellWindows.Host shellHost(final Context context,
            final java.util.function.Function<HostedShellWindows.Surface, HostedShellOutput> outputs) {
        return new HostedShellWindows.Host() {
            @Override public void validate(HostedShellWindows.Surface surface) {
                if (mReleased || mClearingHost) throw new IllegalStateException("Desktop shell host is unavailable");
                if (surface.layer() != ShellSurface.Layer.TOP || surface.keyboard() == ShellSurface.Keyboard.EXCLUSIVE)
                    throw new UnsupportedOperationException("This shell host requires TOP with NONE or ON_DEMAND keyboard");
            }
            @Override public HostedShellWindows.Window open(HostedShellWindows.Surface surface) {
                validate(surface);
                var output = outputs.apply(surface);
                final HostedShellSurfaceView view;
                try {
                    view = new HostedShellSurfaceView(context, output);
                } catch (RuntimeException | Error error) {
                    ResourceCleanup.rollback(error, output::close);
                    throw error;
                }
                final ShellWindow window = borrowShellSurface(view, surface.bounds(), "MagicDesk shell surface " + surface.id());
                try {
                    if (surface.keyboard() == ShellSurface.Keyboard.ON_DEMAND)
                        view.keyboardRequests(window::requestKeyboard, window::releaseKeyboard);
                    return window;
                } catch (RuntimeException | Error error) {
                    window.finish(error);
                    throw error;
                }
            }
        };
    }

    /** Takes ownership of the view on the main thread, including failed admission. */
    ShellWindow borrowShellSurface(final HostedShellSurfaceView view, final ShellBounds bounds, final String title) {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Shell host requires main thread");
        java.util.Objects.requireNonNull(view);
        final ShellWindow window;
        try {
            if (mReleased || mClearingHost) throw new IllegalStateException("Desktop panel host is released");
            window = new ShellWindow(view, bounds, title);
        } catch (RuntimeException | Error error) {
            ResourceCleanup.rollback(error, view::close);
            throw error;
        }
        mShellWindows.add(window);
        prepareTrustedHost(() -> !window.closed, () -> {
            window.trusted = true;
            if (!ensureHostAndAttach()) throw new IllegalStateException("Shell host is unavailable");
        }, window::finish);
        return window;
    }

    private void prepareTrustedHost(java.util.function.BooleanSupplier current, Runnable granted,
            java.util.function.Consumer<Throwable> failed) {
        try {
            MagicDeskRuntime.prepareDesktopChromeHost(mDisplayId, true, result -> {
                if (!current.getAsBoolean()) return;
                if (mReleased || mClearingHost || result == null || !result.success) {
                    failed.accept(new IllegalStateException(result == null || result.success
                            ? "Desktop shell host is unavailable" : result.message));
                    return;
                }
                try { granted.run(); }
                catch (RuntimeException error) { failed.accept(error); }
                catch (Error error) { ResourceCleanup.rollback(error, () -> failed.accept(error)); throw error; }
            });
        } catch (RuntimeException | Error error) {
            if (current.getAsBoolean()) ResourceCleanup.rollback(error, () -> failed.accept(error));
            throw error;
        }
    }

    final class ShellWindow implements HostedShellWindows.Window {
        private final HostedShellSurfaceView view;
        private final WindowManager.LayoutParams params;
        private final java.util.concurrent.CompletableFuture<Void> ready = new java.util.concurrent.CompletableFuture<>();
        private final java.util.concurrent.CompletableFuture<Void> ended = new java.util.concurrent.CompletableFuture<>();
        private boolean trusted, added, closed;
        private boolean keyboardEnabled;

        private ShellWindow(HostedShellSurfaceView view, ShellBounds bounds, String title) {
            this.view = java.util.Objects.requireNonNull(view);
            if (bounds.isEmpty()) throw new IllegalArgumentException("Empty shell window");
            params = createParams(bounds.width(), bounds.height(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                    bounds.left(), bounds.top(), safeTitle(title));
        }

        @Override public java.util.concurrent.CompletableFuture<Void> ready() { return ready.copy(); }
        @Override public java.util.concurrent.CompletableFuture<Void> ended() { return ended.copy(); }

        @Override public java.util.concurrent.CompletableFuture<Void> present(ShellBounds bounds, HostedShellFrame frame) {
            if (closed || !added) throw new IllegalStateException("Shell window is not attached");
            if (bounds.isEmpty()) throw new IllegalArgumentException("Empty shell window");
            final var receipt = view.present(frame);
            params.x = bounds.left(); params.y = bounds.top();
            params.width = bounds.width(); params.height = bounds.height();
            try { mWindowManager.updateViewLayout(view, params); }
            catch (RuntimeException error) { fail(error.toString()); }
            return receipt;
        }

        private void attach() {
            if (closed || added || !trusted) return;
            if (!addView(view, params, params.getTitle().toString(), "shell surface", () -> !closed)) {
                fail("Could not attach shell surface");
                return;
            }
            added = true;
            ready.complete(null);
        }

        private void requestKeyboard() {
            if (closed || !added || nativeKeyboardRequested()) return;
            if (mKeyboardShell != null && mKeyboardShell != this) mKeyboardShell.releaseKeyboard();
            mKeyboardShell = this;
            attachRequestedWindows();
        }

        private void applyKeyboard(boolean enabled) {
            if (keyboardEnabled == enabled || closed || !added) return;
            keyboardEnabled = enabled;
            int inert = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
            if (enabled) params.flags &= ~inert; else params.flags |= inert;
            // Release guest focus before making the Android child inert; acquire only after the gate acknowledgement.
            if (!enabled) view.keyboard(false);
            try { mWindowManager.updateViewLayout(view, params); }
            catch (RuntimeException error) { fail(error.toString()); return; }
            if (enabled) view.keyboard(true);
        }

        private void releaseKeyboard() {
            if (mKeyboardShell != this) return;
            mKeyboardShell = null;
            applyKeyboard(false);
            updateHostFocus();
        }

        private void fail(String message) {
            finish(new IllegalStateException(message));
        }

        @Override public void close() { finish(null); }

        private void finish(Throwable failure) {
            if (closed) return;
            closed = true;
            mShellWindows.remove(this);
            final boolean detach = added, hadKeyboard = mKeyboardShell == this;
            added = false;
            if (hadKeyboard) mKeyboardShell = null;
            ResourceCleanup.finish(ended, failure,
                    () -> { if (keyboardEnabled) view.keyboard(false); },
                    view::close,
                    () -> { if (detach && mWindowManager != null) removeView(view, "shell surface"); },
                    () -> { if (hadKeyboard && !mClearingHost) updateHostFocus(); },
                    () -> { if (!ready.isDone()) ready.completeExceptionally(failure != null ? failure
                            : new java.util.concurrent.CancellationException("Shell window released")); });
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    boolean show(final View panel, final ShellPanelPlacement placement, final boolean focusable,
            final String title) {
        return show(panel, placement, focusable, true, title);
    }

    /**
     * Shows {@code panel} as the Desktop popup panel in place of any other. Showing the panel that
     * is already on screen again, with the same input flags, updates its window in place.
     */
    // The listener observes ACTION_OUTSIDE only and does not implement clicks.
    @SuppressLint("ClickableViewAccessibility")
    boolean show(final View panel, final ShellPanelPlacement placement, final boolean focusable,
            final boolean inputMethodTarget, final String title) {
        if (mReleased || panel == null || placement == null) {
            return false;
        }
        if (showsInPlace(panel, focusable, inputMethodTarget)) {
            return updateVisiblePanel(placement, title);
        }
        final boolean replacingSamePanel = mVisibleRequested
                && mVisiblePanel == panel;
        hideAll(replacingSamePanel);
        if (mReleased || mPanelLayout != null) return false;
        dismissDialog();
        if (mReleased || mPanelLayout != null) return false;
        final var owner = mPanelLayout = mLayout.bind();
        mPanelPlacement = placement;
        final ShellBounds bounds = place(owner, placement, focusable);
        if (bounds == null || mPanelLayout != owner) {
            if (mPanelLayout == owner) clearVisibleRequest(false);
            if (replacingSamePanel && !isRequested(panel)) notifyPanelVisibilityChanged(panel, false);
            return false;
        }
        final int left = bounds.left();
        final int top = bounds.top();
        final int width = bounds.width();
        final int height = bounds.height();

        int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        if (!focusable) {
            flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        }
        if (!inputMethodTarget) {
            flags |= WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
        }
        final WindowManager.LayoutParams params = createParams(
                width, height, flags, left, top, title);
        params.softInputMode =
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;

        panel.setVisibility(View.VISIBLE);
        panel.setOnTouchListener((target, event) -> {
            if (event.getActionMasked() != MotionEvent.ACTION_OUTSIDE || target != mVisiblePanel) return false;
            if (OutsideTouch.hasLocation(event)) {
                final int x = Math.round(event.getRawX()), y = Math.round(event.getRawY());
                if (mChildBounds.contains(x, y) || interactionOwnerContains(x, y)) return false;
            }
            hideAll();
            return false;
        });
        mVisiblePanel = panel;
        mVisibleTitle = safeTitle(title);
        mVisibleParams = params;
        mVisibleRequested = true;
        mVisibleFocusable = focusable;
        mBounds.set(left, top, left + width, top + height);
        if (!replacingSamePanel) {
            notifyPanelVisibilityChanged(panel, true);
        }
        if (mPanelLayout != owner || !ensureHostAndAttach()) {
            if (mPanelLayout == owner) clearVisibleRequest(true);
            return false;
        }
        return mPanelLayout == owner;
    }

    /**
     * A panel shown again while its window is on screen only changes its content, geometry or
     * title. Removing and re-adding the window would flash, replay its reveal and detach its
     * views, and owners that start work on attachment would re-show it again.
     */
    private boolean showsInPlace(final View panel, final boolean focusable,
            final boolean inputMethodTarget) {
        return mVisibleAdded && mVisiblePanel == panel && mVisibleParams != null
                && mPanelLayout != null && mVisibleFocusable == focusable
                && ((mVisibleParams.flags & WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM) == 0)
                        == inputMethodTarget;
    }

    /** Like a replacement, a new presentation closes the previous one's child, transient and dialog. */
    private boolean updateVisiblePanel(final ShellPanelPlacement placement, final String title) {
        hideChild(false);
        hideTransient();
        dismissDialog();
        final var owner = mPanelLayout;
        if (mReleased || owner == null) return false;
        mPanelPlacement = placement;
        final ShellBounds bounds = place(owner, placement, mVisibleFocusable);
        if (owner != mPanelLayout) return false;
        if (bounds == null) { hideAll(); return false; }
        mBounds.set(bounds.left(), bounds.top(), bounds.right(), bounds.bottom());
        final String visibleTitle = safeTitle(title);
        final boolean retitled = !visibleTitle.equals(mVisibleTitle);
        if (retitled) {
            mVisibleTitle = visibleTitle;
            mVisibleParams.setTitle(visibleTitle);
        }
        if (updateGeometry(mVisiblePanel, mVisibleParams, bounds, true, retitled)) {
            recordPanelState(true, mVisibleTitle, mBounds);
        }
        return true;
    }

    /** Shows one modal child while retaining its owning desktop panel. */
    @SuppressLint("ClickableViewAccessibility")
    boolean showChild(final View panel, final ShellPanelPlacement placement, final String title,
            final ChildInputListener inputListener) {
        if (!mVisibleRequested || mVisiblePanel == null) {
            return show(panel, placement, false, title);
        }
        if (mReleased || panel == null || placement == null) {
            return false;
        }
        final var parent = mPanelLayout;
        final View ownerFocus = mChildRequested
                ? mOwnerFocusBeforeChild : mVisiblePanel.findFocus();
        hideChild(false);
        if (mReleased || mChildLayout != null || parent == null || mPanelLayout != parent) return false;
        final var anchor = parent.surface("panel");
        if (anchor == null) return false;
        mOwnerFocusBeforeChild = ownerFocus;
        final var owner = mChildLayout = mLayout.bind();
        mChildPlacement = placement.ownedBy(anchor);
        final ShellBounds bounds = place(owner, mChildPlacement, mVisibleFocusable);
        if (bounds == null || mChildLayout != owner) {
            if (mChildLayout == owner) clearChildRequest();
            return false;
        }
        final int left = bounds.left();
        final int top = bounds.top();
        final int width = bounds.width();
        final int height = bounds.height();

        final Rect hostBounds = new Rect(mBounds);
        hostBounds.union(left, top, left + width, top + height);
        final Rect menuBounds = new Rect(
                left - hostBounds.left,
                top - hostBounds.top,
                left - hostBounds.left + width,
                top - hostBounds.top + height);
        final FrameLayout host = new ChildPanelHost(
                panel.getContext(), menuBounds, inputListener);
        final FrameLayout.LayoutParams panelParams =
                new FrameLayout.LayoutParams(width, height);
        panelParams.leftMargin = menuBounds.left;
        panelParams.topMargin = menuBounds.top;
        mChildDecoration = panel.getBackground() instanceof UiAppearance.Paint ? new UiPanelWindow(panel) : null;
        host.addView(mChildDecoration == null ? panel : mChildDecoration.view(), panelParams);

        int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        if (!mVisibleFocusable) {
            flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        } else {
            flags |= WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
        }
        final WindowManager.LayoutParams params = createParams(
                hostBounds.width(), hostBounds.height(), flags,
                hostBounds.left, hostBounds.top, title);

        panel.setVisibility(View.VISIBLE);
        host.setOnTouchListener((target, event) -> {
            if (event.getActionMasked() != MotionEvent.ACTION_OUTSIDE
                    || target != mChildHost) {
                return false;
            }
            final int x = Math.round(event.getRawX());
            final int y = Math.round(event.getRawY());
            if (OutsideTouch.hasLocation(event) && interactionOwnerContains(x, y)) {
                hideChild();
            } else {
                hideAll();
            }
            return false;
        });
        mChildPanel = panel;
        mChildHost = host;
        mChildTitle = safeTitle(title);
        mChildParams = params;
        mChildRequested = true;
        mChildFocusable = mVisibleFocusable;
        mChildBounds.set(left, top, left + width, top + height);
        if (!ensureHostAndAttach()) {
            if (mChildLayout == owner) clearChildRequest();
            if (mPanelLayout == parent && mChildLayout == null) restoreOwnerFocus(ownerFocus);
            return false;
        }
        return mChildLayout == owner;
    }

    boolean showTransient(final View view, final ShellPanelPlacement placement, final long durationMillis,
            final String title) {
        if (mReleased || view == null || placement == null) {
            return false;
        }
        hideTransient();
        if (mReleased || mTransientLayout != null) return false;
        final var owner = mTransientLayout = mLayout.bind();
        mTransientPlacement = placement;
        final ShellBounds bounds = place(owner, placement, false);
        if (bounds == null || mTransientLayout != owner) {
            if (mTransientLayout == owner) clearTransientRequest();
            return false;
        }
        final int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        mTransientParams = createParams(
                bounds.width(), bounds.height(), flags, bounds.left(), bounds.top(), title);
        mTransientView = view;
        mTransientDurationMillis = durationMillis;
        mTransientRequested = true;
        view.setVisibility(View.VISIBLE);
        if (!ensureHostAndAttach()) {
            if (mTransientLayout == owner) clearTransientRequest();
            return false;
        }
        return mTransientLayout == owner;
    }

    boolean showDialog(final DesktopDialogPresenter.Factory factory) {
        if (mReleased || factory == null) {
            return false;
        }
        hideAll(false);
        dismissDialog();
        mDialogFactory = factory;
        if (!ensureHostAndAttach()) {
            if (mDialogFactory == factory) mDialogFactory = null;
            return false;
        }
        return mDialogFactory == factory;
    }

    View requestedTransient() {
        return mTransientRequested ? mTransientView : null;
    }

    void hideTransient() {
        final var owner = mTransientLayout;
        mMainHandler.removeCallbacks(mTransientTimeout);
        final View view = mTransientView;
        if (mTransientAdded && view != null && mWindowManager != null) {
            mTransientAdded = false;
            removeView(view, "transient panel");
        }
        if (mTransientLayout == owner) clearTransientRequest();
    }

    void hide(final View panel) {
        if (panel != null && panel == mChildPanel) {
            hideChild();
        } else if (panel != null && panel == mVisiblePanel) {
            hideAll();
        }
    }

    void hideTop() {
        if (mDialog != null) {
            mDialog.dismiss();
        } else if (mChildRequested && mChildPanel != null) {
            hideChild();
        } else {
            hideAll();
        }
    }

    void hideAll() {
        hideAll(false);
        dismissDialog();
    }

    private void hideAll(final boolean preservePanelVisibility) {
        final var owner = mPanelLayout;
        final var transientOwner = mTransientLayout;
        hideChild(false);
        if (mTransientLayout == transientOwner) hideTransient();
        if (mPanelLayout != owner) return;
        final View panel = mVisiblePanel;
        if (mVisibleAdded && panel != null && mWindowManager != null) {
            mVisibleAdded = false;
            recordPanelState(false, mVisibleTitle, mBounds);
            removeView(panel, "panel");
        }
        if (mPanelLayout == owner) clearVisibleRequest(!preservePanelVisibility);
    }

    private void hideChild() {
        hideChild(true);
    }

    private void hideChild(final boolean restoreOwnerFocus) {
        final var owner = mChildLayout;
        final var parent = mPanelLayout;
        final FrameLayout host = mChildHost;
        final View ownerFocus = mOwnerFocusBeforeChild;
        final boolean wasFocusable = mChildFocusable;
        if (mChildAdded && host != null && mWindowManager != null) {
            mChildAdded = false;
            recordPanelState(false, mChildTitle, mChildBounds);
            removeView(host, "child panel");
        }
        if (mChildLayout != owner) return;
        clearChildRequest();
        if (restoreOwnerFocus && wasFocusable && mPanelLayout == parent && mChildLayout == null) {
            restoreOwnerFocus(ownerFocus);
        }
    }

    void release() {
        if (mReleased) {
            return;
        }
        mReleased = true;
        mLayout.unlisten(mLayoutChanged);
        synchronized (REGISTRY_LOCK) {
            if (CONTROLLERS.get(Integer.valueOf(mDisplayId)) == this) {
                CONTROLLERS.remove(Integer.valueOf(mDisplayId));
            }
        }
        hideAll(false);
        dismissDialog();
        mInteractionOwnerBounds = List.of();
        clearHost();
    }

    void setInteractionOwnerBounds(final List<Rect> bounds) {
        mInteractionOwnerBounds = bounds == null ? List.of() : bounds.stream().map(Rect::new).toList();
    }

    private boolean interactionOwnerContains(final int x, final int y) {
        for (Rect bounds : mInteractionOwnerBounds) {
            if (bounds.contains(x, y)) return true;
        }
        return false;
    }

    ShellPanelPlacement besideComponent(ShellComposition.Kind component, int width, int height,
            boolean endAligned, int inset, int gap) {
        final ShellLayout.Surface owner = mLayout.panelFor(component);
        if (owner == null) throw new IllegalStateException("Native panel is not mapped");
        return new ShellPanelPlacement.BesideSurface(owner.request().id(), edgeOf(owner),
                width, height, endAligned, inset, gap);
    }

    private static ShellPanel.Edge edgeOf(final ShellLayout.Surface panel) {
        return switch (panel.request().reservations().get(0).edge()) {
            case TOP -> ShellPanel.Edge.TOP;
            case BOTTOM -> ShellPanel.Edge.BOTTOM;
            case LEFT -> ShellPanel.Edge.LEFT;
            case RIGHT -> ShellPanel.Edge.RIGHT;
        };
    }

    /**
     * Opens beside a control of a native panel, such as a tray icon, centered on it. A control
     * that is not laid out on screen falls back to the end of its component, {@code gap} inside.
     */
    ShellPanelPlacement besideControl(ShellComposition.Kind component, View control, int width, int height, int gap) {
        final ShellLayout.Surface owner = mLayout.panelFor(component);
        if (owner == null) throw new IllegalStateException("Native panel is not mapped");
        if (control == null || !control.isAttachedToWindow() || !control.isShown()
                || control.getWidth() <= 0 || control.getHeight() <= 0) {
            return besideComponent(component, width, height, true, gap, gap);
        }
        final int[] location = new int[2];
        control.getLocationOnScreen(location);
        return new ShellPanelPlacement.BesideControl(owner.request().id(), edgeOf(owner), owner.content(),
                new ShellBounds(location[0], location[1], location[0] + control.getWidth(),
                        location[1] + control.getHeight()), width, height, gap);
    }

    boolean hasVisiblePanel() {
        return (mChildAdded && mChildPanel != null)
                || (mVisibleAdded && mVisiblePanel != null);
    }

    View visiblePanel() { return mVisibleAdded ? mVisiblePanel : null; }

    Rect visibleBounds() {
        if (mChildAdded) {
            return new Rect(mChildBounds);
        }
        return mVisibleAdded ? new Rect(mBounds) : new Rect();
    }

    String visibleTitle() {
        if (mChildAdded) {
            return mChildTitle;
        }
        return mVisibleAdded ? mVisibleTitle : "";
    }

    boolean isVisible(final View panel) {
        return panel != null
                && ((panel == mChildPanel && mChildAdded)
                        || (panel == mVisiblePanel && mVisibleAdded));
    }

    boolean isRequested(final View panel) {
        return panel != null
                && ((panel == mChildPanel && mChildRequested)
                        || (panel == mVisiblePanel && mVisibleRequested));
    }


    boolean contains(final float x, final float y) {
        final int roundedX = Math.round(x);
        final int roundedY = Math.round(y);
        return (mChildAdded && mChildBounds.contains(roundedX, roundedY))
                || (mVisibleAdded && mBounds.contains(roundedX, roundedY));
    }

    boolean containsVisiblePanelView(final View view) {
        return isDescendantOf(view, mChildAdded ? mChildPanel : null)
                || isDescendantOf(view,
                        mVisibleAdded ? mVisiblePanel : null);
    }

    boolean requestsKeyboardFor(View panel) {
        if (mChildRequested) return mChildPanel == panel && mChildFocusable;
        return mVisibleRequested && mVisiblePanel == panel && mVisibleFocusable;
    }

    private void attachHost(
            final DesktopChromeActivity activity,
            final WindowManager windowManager,
            final IBinder windowToken) {
        if (mReleased) {
            return;
        }
        final DesktopChromeActivity previous = mHostActivity;
        if (previous != null && previous != activity) {
            Log.w(TAG, "rejecting duplicate desktop chrome host display="
                    + mDisplayId);
            return;
        }
        mHostActivity = activity;
        mWindowManager = windowManager;
        mWindowToken = windowToken;
        mPendingHostLaunch = null;
        attachRequestedWindows();
    }

    private void detachHost(final DesktopChromeActivity activity) {
        if (mHostActivity != activity) {
            return;
        }
        final boolean visibleAdded = mVisibleAdded;
        final boolean childAdded = mChildAdded;
        final AlertDialog dialog = mDialog;
        mVisibleAdded = false;
        mChildAdded = false;
        mTransientAdded = false;
        mFocusGate.require(false);
        if (dialog != null) {
            dialog.setOnDismissListener(null);
            mDialog = null;
        }
        clearHost();
        if (childAdded) {
            recordPanelState(false, mChildTitle, mChildBounds);
        }
        if (visibleAdded) {
            recordPanelState(false, mVisibleTitle, mBounds);
        }
        hideAll(false);
        mDialogFactory = null;
        if (dialog != null) {
            dialog.dismiss();
        }
    }

    private void failHostLaunch(final String detail) {
        if (mReleased) {
            return;
        }
        mPendingHostLaunch = null;
        CompatibilityDiagnostics.record(
                "PANEL-004", "A desktop panel could not be shown", detail);
        hideAll(false);
        dismissDialog();
        clearHost();
    }

    private void clearHost() {
        mPendingHostLaunch = null;
        mClearingHost = true;
        try {
            ResourceCleanup.run(() -> { if (mSurfaceParent != null) mSurfaceParent.close(); },
                    () -> ResourceCleanup.all(java.util.List.copyOf(mShellWindows), ShellWindow::close, null),
                    mFocusGate::reset);
        } finally {
            mHostActivity = null;
            mWindowManager = null;
            mWindowToken = null;
            mClearingHost = false;
        }
    }

    private boolean ensureHostAndAttach() {
        if (mReleased || mClearingHost) {
            return false;
        }
        if (mHostActivity != null && mWindowManager != null
                && mWindowToken != null) {
            attachRequestedWindows();
            return mWindowToken != null;
        }
        if (mPendingHostLaunch != null) return true;
        final HostLaunch request = new HostLaunch();
        mPendingHostLaunch = request;
        try {
            MagicDeskRuntime.prepareDesktopChromeHost(mDisplayId, false, request);
        } catch (RuntimeException | Error error) {
            if (mPendingHostLaunch == request)
                ResourceCleanup.rollback(error, () -> failHostLaunch(error.toString()));
            throw error;
        }
        return !request.rejected;
    }

    private final class HostLaunch implements TaskRepository.ActionCallback {
        private boolean rejected;
        @Override public void onComplete(TaskRepository.ActionResult result) {
            // Registration can attach the waiting windows before the preparation reply arrives.
            if (mPendingHostLaunch != this || mReleased) return;
            mPendingHostLaunch = null;
            rejected = result == null || !result.success;
            if (rejected) failHostLaunch(result == null ? "desktop chrome host returned no result" : result.message);
        }
    }

    private void attachRequestedWindows() {
        if (mWindowManager == null || mWindowToken == null) {
            return;
        }
        for (final var window : java.util.List.copyOf(mShellWindows)) window.attach();
        if (!updateHostFocus()) {
            return;
        }
        if (mKeyboardShell != null) mKeyboardShell.applyKeyboard(true);
        if (mVisibleRequested && !mVisibleAdded) {
            addVisiblePanel();
        }
        if (mChildRequested && !mChildAdded) {
            addChildPanel();
        }
        if (mTransientRequested && !mTransientAdded) {
            addTransientPanel();
        }
        if (mDialogFactory != null && mDialog == null) {
            createDialog();
        }
        updateHostFocus();
    }

    private boolean updateHostFocus() {
        final boolean nativeRequest = nativeKeyboardRequested();
        if (nativeRequest && mKeyboardShell != null) {
            final var previous = mKeyboardShell;
            mKeyboardShell = null;
            previous.applyKeyboard(false);
        }
        return mHostActivity != null && mFocusGate.require(nativeRequest || mKeyboardShell != null);
    }

    private boolean nativeKeyboardRequested() {
        return (mVisibleRequested && mVisibleFocusable) || (mChildRequested && mChildFocusable) || mDialogFactory != null;
    }

    private void addVisiblePanel() {
        final var owner = mPanelLayout;
        final View panel = mVisiblePanel;
        if (!addView(panel, mVisibleParams, mVisibleTitle, "panel", () -> mPanelLayout == owner)) {
            if (mPanelLayout == owner) {
                hideChild(false);
                if (mPanelLayout == owner) clearVisibleRequest(true);
            }
            return;
        }
        mVisibleAdded = true;
        UiMotion.reveal(panel, true, null);
        recordPanelState(true, mVisibleTitle, mBounds);
        requestFrame(panel, mVisibleParams, mVisibleTitle);
    }

    private void addChildPanel() {
        final var owner = mChildLayout;
        final FrameLayout host = mChildHost;
        if (!addView(host, mChildParams, mChildTitle, "child panel", () -> mChildLayout == owner)) {
            if (mChildLayout == owner) clearChildRequest();
            return;
        }
        mChildAdded = true;
        UiMotion.reveal(mChildPanel, true, null);
        recordPanelState(true, mChildTitle, mChildBounds);
        requestFrame(host, mChildParams, mChildTitle);
    }

    private void addTransientPanel() {
        final var owner = mTransientLayout;
        final View view = mTransientView;
        if (!addView(view, mTransientParams, "transient", "transient panel", () -> mTransientLayout == owner)) {
            if (mTransientLayout == owner) clearTransientRequest();
            return;
        }
        mTransientAdded = true;
        if (mTransientDurationMillis > 0) {
            mMainHandler.postDelayed(
                    mTransientTimeout, mTransientDurationMillis);
        }
    }

    private void createDialog() {
        final DesktopDialogPresenter.Factory factory = mDialogFactory;
        final DesktopChromeActivity activity = mHostActivity;
        if (factory == null || activity == null) {
            return;
        }
        try {
            final AlertDialog dialog = factory.create(activity);
            if (mDialogFactory != factory || mHostActivity != activity) return;
            if (dialog == null) {
                mDialogFactory = null;
                return;
            }
            mDialog = dialog;
            dialog.setOnDismissListener(ignored -> {
                if (mDialog == dialog) {
                    mDialog = null;
                    mDialogFactory = null;
                    updateHostFocus();
                }
            });
            dialog.show();
        } catch (RuntimeException error) {
            if (mDialogFactory == factory) {
                mDialog = null;
                mDialogFactory = null;
            }
            Log.w(TAG, "failed to show desktop dialog", error);
            CompatibilityDiagnostics.record(
                    "PANEL-011", "A desktop dialog could not be shown",
                    "display=" + mDisplayId, error);
        }
    }

    private boolean addView(
            final View view,
            final WindowManager.LayoutParams params,
            final String title,
            final String kind, final java.util.function.BooleanSupplier current) {
        final var manager = mWindowManager;
        final var token = mWindowToken;
        if (view == null || params == null || manager == null || token == null) {
            return false;
        }
        params.token = token;
        UiPanelWindow decoration = null;
        try {
            if (view.getBackground() instanceof UiAppearance.Paint) {
                decoration = new UiPanelWindow(view);
                decoration.attributes(params);
            }
            final View window = decoration == null ? view : decoration.view();
            manager.addView(window, params);
            if (!current.getAsBoolean() || manager != mWindowManager || token != mWindowToken) {
                manager.removeViewImmediate(window);
                return false;
            }
            if (decoration != null) {
                mDecorations.put(view, decoration);
                decoration = null;
            }
            return true;
        } catch (RuntimeException error) {
            Log.w(TAG, "failed to show " + kind + " " + title, error);
            CompatibilityDiagnostics.record(
                    "PANEL-004", "A desktop panel could not be shown",
                    "panel=" + title, error);
            return false;
        } finally {
            if (decoration != null) decoration.close();
        }
    }

    private void requestFrame(
            final View view,
            final WindowManager.LayoutParams params,
            final String title) {
        view.postOnAnimation(() -> {
            if ((params != mVisibleParams && params != mChildParams)
                    || !view.isAttachedToWindow() || mWindowManager == null) {
                return;
            }
            view.invalidate();
            try {
                updateWindow(view, params);
            } catch (RuntimeException error) {
                Log.w(TAG, "failed to request panel frame " + title, error);
                CompatibilityDiagnostics.record(
                        "PANEL-003", "A desktop panel could not be redrawn",
                        "panel=" + title, error);
            }
        });
    }

    private WindowManager.LayoutParams createParams(
            final int width,
            final int height,
            final int flags,
            final int left,
            final int top,
            final String title) {
        final WindowManager.LayoutParams params =
                new WindowManager.LayoutParams(
                        width, height,
                        WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                        flags, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = left;
        params.y = top;
        params.setFitInsetsTypes(0);
        params.setTitle(title);
        return params;
    }

    private void removeView(final View view, final String kind) {
        final UiPanelWindow decoration = mDecorations.remove(view);
        try {
            mWindowManager.removeViewImmediate(decoration == null ? view : decoration.view());
        } catch (RuntimeException error) {
            Log.w(TAG, "failed to remove " + kind, error);
        } finally {
            if (decoration != null) decoration.close();
        }
    }

    private View windowView(View view) {
        final UiPanelWindow decoration = mDecorations.get(view);
        return decoration == null ? view : decoration.view();
    }

    private void updateWindow(View view, WindowManager.LayoutParams params) {
        final UiPanelWindow decoration = mDecorations.get(view);
        if (decoration != null) decoration.attributes(params);
        mWindowManager.updateViewLayout(windowView(view), params);
    }

    private void dismissDialog() {
        final AlertDialog dialog = mDialog;
        mDialog = null;
        mDialogFactory = null;
        if (dialog != null) {
            dialog.setOnDismissListener(null);
            dialog.dismiss();
        }
        updateHostFocus();
    }

    private void clearVisibleRequest(final boolean notifyHidden) {
        final var owner = mPanelLayout;
        mPanelLayout = null;
        mPanelPlacement = null;
        final View panel = mVisiblePanel;
        final boolean wasRequested = mVisibleRequested;
        mVisiblePanel = null;
        mVisibleTitle = "";
        mVisibleParams = null;
        mVisibleRequested = false;
        mVisibleAdded = false;
        mVisibleFocusable = false;
        mBounds.setEmpty();
        try {
            if (panel != null) panel.setVisibility(View.GONE);
            updateHostFocus();
            if (notifyHidden && wasRequested && !isRequested(panel)) notifyPanelVisibilityChanged(panel, false);
        } finally {
            // Closing a binding publishes immediately and can open a replacement.
            if (owner != null) owner.close();
        }
    }

    private void clearChildRequest() {
        final var owner = mChildLayout;
        mChildLayout = null;
        mChildPlacement = null;
        final View panel = mChildPanel;
        final FrameLayout host = mChildHost;
        final var decoration = mChildDecoration;
        mChildDecoration = null;
        mChildPanel = null;
        mChildHost = null;
        mChildTitle = "";
        mChildParams = null;
        mChildRequested = false;
        mChildAdded = false;
        mChildFocusable = false;
        mOwnerFocusBeforeChild = null;
        mChildBounds.setEmpty();
        try {
            if (decoration != null) {
                if (host != null) host.removeView(decoration.view());
                decoration.close();
            }
            if (host != null && panel != null && panel.getParent() == host) host.removeView(panel);
            if (panel != null && !isRequested(panel)) panel.setVisibility(View.GONE);
            updateHostFocus();
        }
        finally { if (owner != null) owner.close(); }
    }

    private void clearTransientRequest() {
        final var owner = mTransientLayout;
        mTransientLayout = null;
        mTransientPlacement = null;
        final var view = mTransientView;
        mTransientView = null;
        mTransientParams = null;
        mTransientRequested = false;
        mTransientAdded = false;
        mTransientDurationMillis = 0;
        try { if (view != null) view.setVisibility(View.GONE); }
        finally { if (owner != null) owner.close(); }
    }

    private ShellBounds place(final ShellLayoutScope.Binding binding,
            final ShellPanelPlacement placement, final boolean focusable) {
        final var layout = mLayout.snapshot();
        if (binding.isClosed() || layout == null || !placement.hasMappedOwner(layout)) return null;
        binding.commit(java.util.List.of(new ShellSurface("panel", true, ShellSurface.Layer.OVERLAY,
                focusable ? ShellSurface.Keyboard.ON_DEMAND : ShellSurface.Keyboard.NONE,
                placement.resolve(layout), ShellSurface.Margins.NONE,
                ShellSurface.Input.CONTENT, java.util.List.of())));
        final var surface = binding.surface("panel");
        return surface == null || !placement.hasMappedOwner(mLayout.snapshot()) ? null : surface.content();
    }

    private void relayout() {
        if (mReleased || mRelayout) return;
        mRelayout = true;
        try {
            relayoutPanel();
            relayoutChild();
            relayoutTransient();
        } finally { mRelayout = false; }
    }

    private void relayoutPanel() {
        final var owner = mPanelLayout;
        if (!mVisibleRequested || owner == null) return;
        final var bounds = place(owner, mPanelPlacement, mVisibleFocusable);
        if (owner != mPanelLayout) return;
        if (bounds == null) { hideAll(); return; }
        mBounds.set(bounds.left(), bounds.top(), bounds.right(), bounds.bottom());
        updateGeometry(mVisiblePanel, mVisibleParams, bounds, mVisibleAdded, false);
    }

    private void relayoutChild() {
        final var owner = mChildLayout;
        if (!mChildRequested || owner == null) return;
        final var bounds = place(owner, mChildPlacement, mChildFocusable);
        if (owner != mChildLayout) return;
        if (bounds == null) { hideChild(); return; }
        mChildBounds.set(bounds.left(), bounds.top(), bounds.right(), bounds.bottom());
        final Rect host = new Rect(mBounds);
        host.union(mChildBounds);
        final Rect local = new Rect(mChildBounds);
        local.offset(-host.left, -host.top);
        ((ChildPanelHost) mChildHost).setMenuBounds(local);
        final View menu = mChildDecoration == null ? mChildPanel : mChildDecoration.view();
        final FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) menu.getLayoutParams();
        if (params.width != local.width() || params.height != local.height()
                || params.leftMargin != local.left || params.topMargin != local.top) {
            params.width = local.width(); params.height = local.height();
            params.leftMargin = local.left; params.topMargin = local.top;
            menu.setLayoutParams(params);
        }
        if (owner == mChildLayout) updateGeometry(mChildHost, mChildParams,
                new ShellBounds(host.left, host.top, host.right, host.bottom), mChildAdded, false);
    }

    private void relayoutTransient() {
        final var owner = mTransientLayout;
        if (!mTransientRequested || owner == null) return;
        final var bounds = place(owner, mTransientPlacement, false);
        if (owner != mTransientLayout) return;
        if (bounds == null) { hideTransient(); return; }
        updateGeometry(mTransientView, mTransientParams, bounds, mTransientAdded, false);
    }

    /**
     * Moves or resizes a window in place; {@code force} also applies other changed attributes.
     * Returns whether the attributes changed.
     */
    private boolean updateGeometry(final View view, final WindowManager.LayoutParams params,
            final ShellBounds bounds, final boolean added, final boolean force) {
        if (params == null || (!force && params.x == bounds.left() && params.y == bounds.top()
                && params.width == bounds.width() && params.height == bounds.height())) return false;
        params.x = bounds.left(); params.y = bounds.top();
        params.width = bounds.width(); params.height = bounds.height();
        if (added && mWindowManager != null) {
            try { updateWindow(view, params); }
            catch (RuntimeException error) {
                CompatibilityDiagnostics.record("PANEL-003", "A desktop panel could not be resized",
                        "display=" + mDisplayId, error);
            }
        }
        return true;
    }

    private void restoreOwnerFocus(final View ownerFocus) {
        if (!mVisibleAdded || !mVisibleFocusable || mVisiblePanel == null) {
            return;
        }
        final var owner = mVisibleParams;
        final View target = ownerFocus == null ? mVisiblePanel : ownerFocus;
        target.post(() -> {
            if (mVisibleParams == owner && mVisibleAdded && !mChildRequested
                    && target.isAttachedToWindow()) {
                target.requestFocusFromTouch();
            }
        });
    }

    private View topInputPanel() {
        if (mChildAdded && mChildPanel != null) {
            return mChildPanel;
        }
        return mVisibleAdded ? mVisiblePanel : null;
    }

    private final class ChildPanelHost extends FrameLayout {
        private final Rect mMenuBounds;
        private final ChildInputListener mInputListener;
        private boolean mOutsideSecondaryDown;
        private float mSecondaryX;
        private float mSecondaryY;

        ChildPanelHost(
                final Context context,
                final Rect menuBounds,
                final ChildInputListener inputListener) {
            super(context);
            mMenuBounds = new Rect(menuBounds);
            mInputListener = inputListener;
        }

        void setMenuBounds(final Rect bounds) { mMenuBounds.set(bounds); }

        @Override
        public boolean dispatchTouchEvent(final MotionEvent event) {
            return handleOutsideEvent(event) || super.dispatchTouchEvent(event);
        }

        @Override
        public boolean dispatchGenericMotionEvent(final MotionEvent event) {
            return handleOutsideEvent(event)
                    || super.dispatchGenericMotionEvent(event);
        }

        private boolean handleOutsideEvent(final MotionEvent event) {
            if (mMenuBounds.contains(
                    Math.round(event.getX()), Math.round(event.getY()))) {
                return false;
            }
            final int action = event.getActionMasked();
            final boolean secondary = (event.getButtonState()
                    & MotionEvent.BUTTON_SECONDARY) != 0
                    || event.getActionButton() == MotionEvent.BUTTON_SECONDARY;
            if ((action == MotionEvent.ACTION_DOWN
                    || action == MotionEvent.ACTION_BUTTON_PRESS)
                    && secondary) {
                mOutsideSecondaryDown = true;
                mSecondaryX = event.getRawX();
                mSecondaryY = event.getRawY();
                return true;
            }
            if (mOutsideSecondaryDown
                    && (action == MotionEvent.ACTION_UP
                            || action == MotionEvent.ACTION_BUTTON_RELEASE)) {
                mOutsideSecondaryDown = false;
                final float x = mSecondaryX;
                final float y = mSecondaryY;
                post(() -> {
                    if (mChildHost != this) return;
                    hideChild(false);
                    if (mInputListener != null) {
                        mInputListener.onSecondaryClick(x, y);
                    }
                });
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                mOutsideSecondaryDown = false;
                return true;
            }
            if (action == MotionEvent.ACTION_DOWN) {
                post(() -> { if (mChildHost == this) hideChild(); });
                return true;
            }
            return mOutsideSecondaryDown;
        }
    }

    private static boolean isDescendantOf(
            final View view,
            final View ancestor) {
        View current = view;
        while (current != null && ancestor != null) {
            if (current == ancestor) {
                return true;
            }
            final ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    private void notifyPanelVisibilityChanged(
            final View panel,
            final boolean visible) {
        if (mPanelVisibilityListener != null && panel != null) {
            mPanelVisibilityListener.onPanelVisibilityChanged(panel, visible);
        }
    }

    private static String safeTitle(final String title) {
        return title == null ? "" : title;
    }

    private static final class HostRegistration {
        final DesktopChromeActivity activity;
        final WindowManager windowManager;
        final IBinder windowToken;

        HostRegistration(
                final DesktopChromeActivity activity,
                final WindowManager windowManager,
                final IBinder windowToken) {
            this.activity = activity;
            this.windowManager = windowManager;
            this.windowToken = windowToken;
        }
    }

    private void recordPanelState(
            final boolean visible,
            final String title,
            final Rect bounds) {
        try {
            DesktopAutomationEventJournal.record(
                    "ui", visible ? "popup_shown" : "popup_hidden",
                    true, title,
                    new org.json.JSONObject()
                            .put("visible", visible)
                            .put("title", title)
                            .put("bounds", new org.json.JSONObject()
                                    .put("left", bounds.left)
                                    .put("top", bounds.top)
                                    .put("right", bounds.right)
                                    .put("bottom", bounds.bottom)));
        } catch (org.json.JSONException ignored) {
            DesktopAutomationEventJournal.record(
                    "ui", visible ? "popup_shown" : "popup_hidden",
                    true, title);
        }
    }
}
