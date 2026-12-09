package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

/** Supplies one standard application token for all persistent desktop chrome. */
public final class DesktopChromeActivity extends Activity {
    private static final String EXTRA_DISPLAY_ID =
            "magicdesk_chrome_display_id";
    private static final String CLASS_NAME =
            DesktopChromeActivity.class.getName();
    static final ComponentName COMPONENT = new ComponentName(
            BuildConfig.APPLICATION_ID, CLASS_NAME);

    private FrameLayout mRoot;
    private WindowManager mWindowManager;
    private final java.util.Map<String, NativePanel> mPanels = new java.util.LinkedHashMap<>();
    private long mPanelGeneration;
    private NativePanel mStrip;
    private boolean mStripShown;
    private int mDisplayId = Display.INVALID_DISPLAY;
    private boolean mPresented = true;
    private boolean mConcealPanels;
    private boolean mBandsHidden;
    private boolean mRetired;
    private String mPointerPanel;
    private int mEdgeHeight = 1;
    private boolean mStarted;
    private boolean mShadeShown;
    private WindowManager mOverlayWindows;
    private boolean mOverlayFailed;
    private final Runnable mOverlayAvailability = this::onOverlayAvailabilityChanged;

    static Intent createIntent(final int displayId) {
        return new Intent()
                .setComponent(COMPONENT)
                .setData(Uri.parse("magicdesk-desktop-chrome:" + displayId))
                .putExtra(EXTRA_DISPLAY_ID, displayId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                        | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION);
    }

    static boolean isChromeComponent(final ComponentName component) {
        return COMPONENT.equals(component);
    }

    IBinder activityToken() {
        return FrameworkActivityInputApi.requireActivityToken(this);
    }

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final int requestedDisplayId = getIntent().getIntExtra(
                EXTRA_DISPLAY_ID, Display.INVALID_DISPLAY);
        final Display display = getDisplay();
        mDisplayId = display == null
                ? Display.INVALID_DISPLAY : display.getDisplayId();
        if (requestedDisplayId == Display.INVALID_DISPLAY
                || requestedDisplayId != mDisplayId) {
            finishAndRemoveTask();
            overridePendingTransition(0, 0);
            return;
        }
        // Child application windows own all chrome input and geometry. The
        // transparent fullscreen base must not become an input sink.
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setNavigationBarContrastEnforced(false);
        getWindow().addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        // Transparent pixels do not exempt a window from touch occlusion.
        // Only this empty base is transparent to InputDispatcher; the child
        // panel windows retain their own alpha and receive normal input.
        final WindowManager.LayoutParams baseParams = getWindow().getAttributes();
        baseParams.alpha = 0f;
        getWindow().setAttributes(baseParams);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);

        mRoot = new FrameLayout(this);
        mRoot.setBackgroundColor(Color.TRANSPARENT);
        mRoot.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        setContentView(mRoot);
        mWindowManager = getWindowManager();
        mRoot.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(final View view) {
                        if (mRetired) return;
                        registerChromeHost(view.getWindowToken());
                        applyPresentation();
                    }

                    @Override
                    public void onViewDetachedFromWindow(final View view) {
                        DesktopPanelWindowController.unregisterActivity(
                                mDisplayId, DesktopChromeActivity.this);
                        removePanelWindows();
                    }
                });
        mShadeShown = DesktopTaskbarHost.systemShadeShown(mDisplayId);
        DesktopShortcutService.addAvailabilityListener(mOverlayAvailability);
        DesktopTaskbarHost.registerActivity(mDisplayId, this);
    }

    @Override
    protected void onStart() {
        super.onStart();
        mStarted = true;
        applyPresentation();
    }

    @Override
    protected void onStop() {
        // Activity-owned panels hide with this activity; status-band overlays do not.
        mStarted = false;
        applyPresentation();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        ResourceCleanup.run(this::retireChromeHost, super::onDestroy);
    }

    void retireChromeHost() {
        if (mRetired) return;
        mRetired = true;
        try {
            ResourceCleanup.run(() -> DesktopShortcutService.removeAvailabilityListener(mOverlayAvailability),
                    () -> DesktopPanelWindowController.unregisterActivity(mDisplayId, this),
                    () -> DesktopTaskbarHost.unregisterActivity(mDisplayId, this), this::detachPanels);
        } finally {
            mWindowManager = null;
            mOverlayWindows = null;
            mRoot = null;
        }
    }

    private void registerChromeHost(final IBinder windowToken) {
        if (mDisplayId == Display.INVALID_DISPLAY || windowToken == null) {
            return;
        }
        DesktopPanelWindowController.registerActivity(
                mDisplayId, this, mWindowManager, windowToken);
        MagicDeskRuntime.configureDesktopActivityInput(
                mDisplayId, activityToken());
    }

    void attachPanels(java.util.List<DesktopTaskbarHost.Panel> definitions) {
        long generation = ++mPanelGeneration;
        boolean retained = mPanels.size() == definitions.size();
        for (var definition : definitions) {
            var panel = mPanels.get(definition.id());
            if (panel != null && panel.definition.view() == definition.view()) panel.definition = definition;
            else retained = false;
        }
        if (retained) return;
        var obsolete = new java.util.LinkedHashMap<>(mPanels);
        for (var definition : definitions) {
            var panel = obsolete.get(definition.id());
            if (panel != null && panel.definition.view() == definition.view()) obsolete.remove(definition.id());
        }
        // Revoke every obsolete input owner before releasing any view (detach can call back).
        for (var id : obsolete.keySet()) mPanels.remove(id);
        ResourceCleanup.all(obsolete.values(), NativePanel::release, null);
        if (generation != mPanelGeneration) return;
        for (var definition : definitions) {
            if (mPanels.containsKey(definition.id())) continue;
            var panel = new NativePanel(definition, "MagicDesk panel " + definition.id());
            if (generation != mPanelGeneration) { panel.release(); return; }
            mPanels.put(definition.id(), panel);
        }
    }

    void detachPanels() {
        ++mPanelGeneration;
        var owned = new java.util.ArrayList<>(mPanels.values());
        mPanels.clear();
        if (mStrip != null) owned.add(mStrip);
        mStrip = null;
        mStripShown = false;
        ResourceCleanup.all(owned, NativePanel::release, null);
    }

    /** Hosts a status-band surface outside the theme's panels; null hides it and keeps its window decor. */
    void attachStatusStrip(DesktopTaskbarHost.Panel definition) {
        mStripShown = definition != null;
        if (definition == null) {
            if (mStrip != null) mStrip.removeWindow();
            return;
        }
        if (mStrip != null && mStrip.definition.view() != definition.view()) {
            var obsolete = mStrip;
            mStrip = null;
            obsolete.release();
        }
        if (mStrip == null) mStrip = new NativePanel(definition, "MagicDesk title band");
        else mStrip.definition = definition;
    }

    void setPresentation(boolean presented, boolean edgeHidden, boolean bandsHidden, int edgeHeight,
            String pointerPanel) {
        mPresented = presented; mConcealPanels = edgeHidden; mBandsHidden = bandsHidden;
        mEdgeHeight = Math.max(1, edgeHeight);
        mPointerPanel = pointerPanel;
        applyPresentation();
    }

    /** The keyguard and an opened notification shade lie below accessibility overlays. */
    void setSystemShadeShown(boolean shown) {
        if (mShadeShown == shown) return;
        mShadeShown = shown;
        applyPresentation();
    }

    private void onOverlayAvailabilityChanged() {
        // Windows of a departed overlay owner are gone; a new owner needs a new context.
        mOverlayWindows = null;
        mOverlayFailed = false;
        applyPresentation();
    }

    /** The accessibility-overlay host for status-band panels, or null while it is unavailable. */
    private WindowManager overlayWindows() {
        if (mOverlayWindows == null && !mOverlayFailed && DesktopShortcutService.isOverlayAvailable()) {
            final Context overlay = DesktopShortcutService.switcherContext(mDisplayId);
            mOverlayWindows = overlay == null ? null : overlay.getSystemService(WindowManager.class);
        }
        return mOverlayFailed ? null : mOverlayWindows;
    }

    boolean containsInput(float x, float y) {
        for (var panel : mPanels.values()) {
            if (panel.added && panel.containsLocal(x - panel.applied.left, y - panel.applied.top)) return true;
        }
        return false;
    }

    private void applyPresentation() {
        for (var panel : mPanels.values()) panel.apply();
        if (mStrip != null && mStripShown) mStrip.apply();
    }
    private void removePanelWindows() {
        var windows = new java.util.ArrayList<>(mPanels.values());
        if (mStrip != null) windows.add(mStrip);
        ResourceCleanup.all(windows, NativePanel::removeWindow, null);
    }
    private static ShellBounds bounds(Rect r) { return new ShellBounds(r.left, r.top, r.right, r.bottom); }

    private final class NativePanel extends FrameLayout {
        DesktopTaskbarHost.Panel definition;
        final String title;
        final UiPanelWindow decoration;
        final Rect applied = new Rect();
        final Rect panelInput = new Rect();
        final android.graphics.Region inputRegion = new android.graphics.Region();
        final android.graphics.Region lastInputRegion = new android.graphics.Region();
        final UiDockEffects dock = new UiDockEffects(this, this::updateInputRegion);
        boolean inputRegionApplied;
        boolean added, hiddenTouch, contentPresented, presentationApplied;
        boolean mEdgeHidden;
        WindowManager host;

        NativePanel(DesktopTaskbarHost.Panel value, String windowTitle) {
            super(value.view().getContext());
            definition = value;
            title = windowTitle;
            setBackground(UiAppearance.panelPaint(value.view().getContext(), value.id()));
            decoration = new UiPanelWindow(this);
            try {
                setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                if (value.view().getParent() instanceof ViewGroup parent) parent.removeView(value.view());
                addView(value.view(), new FrameLayout.LayoutParams(value.content().width(), value.content().height()));
            } catch (RuntimeException | Error error) {
                ResourceCleanup.rollback(error, this::release);
                throw error;
            }
        }

        /** Auto-hide leaves a status band shown: windows cannot use the strip it covers. */
        boolean concealed() { return mConcealPanels && (mBandsHidden || !definition.statusBand()); }

        void apply() {
            var view = definition.view();
            var content = definition.content();
            boolean concealed = concealed();
            boolean pointerReveal = concealed && definition.id().equals(mPointerPanel);
            mEdgeHidden = concealed && !pointerReveal;
            var surface = mEdgeHidden ? definition.paint() : definition.frame();
            var paint = definition.paint();
            var input = bounds(paint);
            if (pointerReveal) {
                var output = bounds(definition.output());
                var connected = PanelGeometry.toEdge(output, bounds(surface), definition.edge());
                surface = new Rect(connected.left(), connected.top(), connected.right(), connected.bottom());
                input = PanelGeometry.toEdge(output, input, definition.edge());
            }
            decoration.backdropInsets(paint.left - surface.left, paint.top - surface.top,
                    surface.right - paint.right, surface.bottom - paint.bottom);
            panelInput.set(input.left() - surface.left, input.top() - surface.top,
                    input.right() - surface.left, input.bottom() - surface.top);
            var theme = AppearanceStore.current(view.getContext());
            var style = theme.composition().panel(definition.id());
            dock.configure(definition.overflow() == 0 || style == null || mEdgeHidden || !mPresented ? ShellDockEffect.NONE
                    : style.style().hover(), definition.edge(), theme.motion());
            var params = (FrameLayout.LayoutParams) view.getLayoutParams();
            int left = content.left - surface.left, top = content.top - surface.top;
            if (params.width != content.width() || params.height != content.height()
                    || params.leftMargin != left || params.topMargin != top) {
                params.width = content.width(); params.height = content.height();
                params.leftMargin = left; params.topMargin = top; view.setLayoutParams(params);
            }
            boolean visible = mPresented && !mEdgeHidden;
            decoration.presented(visible);
            if (!presentationApplied || visible != contentPresented) {
                presentationApplied = true;
                UiMotion.cancel(view);
                view.setAlpha(visible ? 1 : 0);
                contentPresented = visible;
                if (visible) UiMotion.reveal(view, false, definition.edge());
            }
            view.setVisibility(mPresented ? View.VISIBLE : View.INVISIBLE);
            var target = PanelGeometry.presented(bounds(definition.output()), bounds(surface),
                    definition.edge(), mPresented, mEdgeHidden, mEdgeHeight);
            Rect rect = new Rect(target.left(), target.top(), target.right(), target.bottom());
            WindowManager overlay = definition.statusBand() ? overlayWindows() : null;
            // Overlays stay above the keyguard and shade, unlike panels owned by this activity.
            if (rect.isEmpty() || (overlay != null && (!mStarted || mShadeShown))) { removeWindow(); return; }
            updateInputRegion();
            WindowManager windows = overlay != null ? overlay : mWindowManager;
            if (windows == null || mRoot == null || mRoot.getWindowToken() == null) return;
            if (added && host != windows) removeWindow();
            if (added && applied.equals(rect)) return;
            WindowManager.LayoutParams window = new WindowManager.LayoutParams(rect.width(), rect.height(),
                    overlay != null ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                            : WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                            | (overlay != null ? WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS : 0),
                    PixelFormat.TRANSLUCENT);
            window.gravity = Gravity.LEFT | Gravity.TOP; window.x = rect.left; window.y = rect.top;
            if (overlay != null) {
                window.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            } else {
                window.token = mRoot.getWindowToken();
            }
            // Shared shell layout already resolved stable system insets and panel reservations.
            window.setFitInsetsTypes(0); window.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING;
            window.setTitle(title);
            decoration.attributes(window);
            try {
                if (added) windows.updateViewLayout(decoration.view(), window);
                else { windows.addView(decoration.view(), window); added = true; host = windows; }
            } catch (RuntimeException error) {
                if (overlay == null) throw error;
                // A departing overlay owner rejects its token; keep the panel as ordinary chrome.
                Log.w("MagicDeskPanels", "status band overlay unavailable", error);
                removeWindow();
                mOverlayFailed = true;
                apply();
                return;
            }
            applied.set(rect);
        }
        void removeWindow() {
            if (added && host != null) host.removeViewImmediate(decoration.view());
            added = false; host = null; applied.setEmpty();
        }
        void updateInputRegion() {
            var surface = getRootSurfaceControl();
            if (surface == null) return;
            if (mEdgeHidden) inputRegion.set(0, 0, getWidth(), getHeight());
            else { inputRegion.set(panelInput); dock.input(inputRegion); }
            if (inputRegionApplied && lastInputRegion.equals(inputRegion)) return;
            surface.setTouchableRegion(inputRegion);
            lastInputRegion.set(inputRegion);
            inputRegionApplied = true;
        }
        boolean containsLocal(float x, float y) {
            return inputRegion.contains((int) Math.floor(x), (int) Math.floor(y));
        }
        void dispatchEdgeInput(MotionEvent event) {
            if (mPanels.get(definition.id()) != this) return;
            DesktopTaskbarHost.dispatchEdgeInput(mDisplayId, definition, containsLocal(event.getX(), event.getY()), event);
        }
        void release() {
            ResourceCleanup.run(() -> { if (definition.view().getParent() == this) UiMotion.cancel(definition.view()); },
                    dock::clear, this::removeWindow, decoration::close, this::removeAllViews);
        }
        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            dock.layout(definition.view(), changed);
            updateInputRegion();
        }
        @Override protected void onDetachedFromWindow() {
            dock.reset(); inputRegionApplied = false; super.onDetachedFromWindow();
        }
        @Override public boolean dispatchHoverEvent(MotionEvent event) {
            return dock.hover(event) || super.dispatchHoverEvent(event);
        }
        @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
            dispatchEdgeInput(event);
            return dock.generic(event) || super.dispatchGenericMotionEvent(event);
        }
        @Override public boolean dispatchDragEvent(android.view.DragEvent event) {
            if (event.getAction() == android.view.DragEvent.ACTION_DRAG_STARTED) dock.reset();
            return super.dispatchDragEvent(event);
        }
        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            boolean consume = hiddenTouch;
            if (action == MotionEvent.ACTION_DOWN && mEdgeHidden) { hiddenTouch = true; consume = true; }
            // Deliver UP before reveal dismissal can detach the clicked control.
            boolean handled = consume || dock.touch(event) || super.dispatchTouchEvent(event);
            dispatchEdgeInput(event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) hiddenTouch = false;
            return handled;
        }
    }
}
