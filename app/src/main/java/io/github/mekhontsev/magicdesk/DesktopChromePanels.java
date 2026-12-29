package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

/** Application-panel renderer. Its token comes from either the chrome task or the workspace itself. */
final class DesktopChromePanels {
    private final FrameLayout mRoot;
    private final WindowManager mWindowManager;
    private final int mDisplayId;
    private final Runnable mRetire;
    private final DesktopTaskbarHost mLocal;
    private final java.util.Map<String, NativePanel> mPanels = new java.util.LinkedHashMap<>();
    private long mPanelGeneration;
    private boolean mPresented = true;
    private boolean mConcealPanels;
    private boolean mPublishedVisibility;
    private String mPointerPanel;
    private int mEdgeHeight = 1;


    DesktopChromePanels(FrameLayout root, WindowManager manager, int displayId, Runnable retire, DesktopTaskbarHost local) {
        mRoot = root;
        mWindowManager = manager;
        mDisplayId = displayId;
        mRetire = retire;
        mLocal = local;
    }

    void retireChromeHost() { mRetire.run(); }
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
            var panel = new NativePanel(definition);
            if (generation != mPanelGeneration) { panel.release(); return; }
            mPanels.put(definition.id(), panel);
        }
    }

    void detachPanels() {
        ++mPanelGeneration;
        var owned = java.util.List.copyOf(mPanels.values());
        mPanels.clear();
        publishPanelVisibility(false);
        ResourceCleanup.all(owned, NativePanel::release, null);
    }

    void setPresentation(boolean presented, boolean edgeHidden, int edgeHeight, String pointerPanel) {
        mPresented = presented; mConcealPanels = edgeHidden; mEdgeHeight = Math.max(1, edgeHeight);
        mPointerPanel = pointerPanel;
        applyPresentation();
    }

    boolean containsInput(float x, float y) {
        for (var panel : mPanels.values()) {
            if (panel.added && panel.containsLocal(x - panel.applied.left, y - panel.applied.top)) return true;
        }
        return false;
    }

    void applyPresentation() {
        boolean visible = false;
        for (var panel : mPanels.values()) {
            panel.apply();
            visible |= panel.added && panel.contentPresented;
        }
        publishPanelVisibility(visible);
    }

    private void publishPanelVisibility(boolean visible) {
        if (mPublishedVisibility == visible) return;
        mPublishedVisibility = visible;
        DesktopAutomationEventJournal.record("ui", visible ? "taskbar_shown" : "taskbar_hidden",
                true, "display=" + mDisplayId,
                new org.json.JSONObject(java.util.Map.of("displayId", mDisplayId, "visible", visible)));
    }

    void removePanelWindows() {
        ResourceCleanup.all(java.util.List.copyOf(mPanels.values()), NativePanel::removeWindow, null);
        publishPanelVisibility(false);
    }
    private static ShellBounds bounds(Rect r) { return new ShellBounds(r.left, r.top, r.right, r.bottom); }

    private final class NativePanel extends FrameLayout {
        DesktopTaskbarHost.Panel definition;
        final UiPanelWindow decoration;
        final Rect applied = new Rect();
        final Rect panelInput = new Rect();
        final android.graphics.Region inputRegion = new android.graphics.Region();
        final android.graphics.Region lastInputRegion = new android.graphics.Region();
        final UiDockEffects dock = new UiDockEffects(this, this::updateInputRegion);
        boolean inputRegionApplied;
        boolean added, hiddenTouch, contentPresented, presentationApplied;
        boolean mEdgeHidden;

        NativePanel(DesktopTaskbarHost.Panel value) {
            super(value.view().getContext());
            definition = value;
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

        void apply() {
            var view = definition.view();
            var content = definition.content();
            boolean pointerReveal = mConcealPanels && definition.id().equals(mPointerPanel);
            mEdgeHidden = mConcealPanels && !pointerReveal;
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
            if (rect.isEmpty()) { removeWindow(); return; }
            updateInputRegion();
            if (mWindowManager == null || mRoot == null || mRoot.getWindowToken() == null
                    || (added && applied.equals(rect))) return;
            WindowManager.LayoutParams window = DesktopPanelWindowController.createParams(
                    rect.width(), rect.height(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                    rect.left, rect.top, "MagicDesk panel " + definition.id());
            window.token = mRoot.getWindowToken();
            window.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING;
            decoration.attributes(window);
            if (added) mWindowManager.updateViewLayout(decoration.view(), window);
            else { mWindowManager.addView(decoration.view(), window); added = true; }
            applied.set(rect);
        }
        void removeWindow() {
            if (added && mWindowManager != null) mWindowManager.removeViewImmediate(decoration.view());
            added = false; applied.setEmpty();
        }
        void updateInputRegion() {
            if (mEdgeHidden) inputRegion.set(0, 0, getWidth(), getHeight());
            else { inputRegion.set(panelInput); dock.input(inputRegion); }
            if (inputRegionApplied && lastInputRegion.equals(inputRegion)) return;
            if (android.os.Build.VERSION.SDK_INT < 33) return;
            var surface = getRootSurfaceControl();
            if (surface == null) return;
            surface.setTouchableRegion(inputRegion);
            lastInputRegion.set(inputRegion);
            inputRegionApplied = true;
        }
        boolean containsLocal(float x, float y) {
            return inputRegion.contains((int) Math.floor(x), (int) Math.floor(y));
        }
        void dispatchEdgeInput(MotionEvent event) {
            if (mPanels.get(definition.id()) != this) return;
            boolean inside = containsLocal(event.getX(), event.getY());
            if (mLocal != null) mLocal.edgeInput(definition, inside, event);
            else DesktopTaskbarHost.dispatchEdgeInput(mDisplayId, definition, inside, event);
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
