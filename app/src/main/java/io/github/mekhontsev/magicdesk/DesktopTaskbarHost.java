package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.view.Display;
import android.view.MotionEvent;
import android.view.View;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One workspace owner binds every native panel to the existing chrome token. */
final class DesktopTaskbarHost {
    record Panel(String id, View view, ShellPanel.Edge edge, Rect content, Rect paint, Rect output, int overflow) {
        Panel {
            java.util.Objects.requireNonNull(id); java.util.Objects.requireNonNull(view); java.util.Objects.requireNonNull(edge);
            content = new Rect(content); paint = new Rect(paint); output = new Rect(output);
            if (content.isEmpty() || !paint.contains(content)) throw new IllegalArgumentException("Invalid native panel bounds");
        }
        Rect frame() {
            var expanded = PanelGeometry.expanded(bounds(paint), bounds(output), overflow);
            return new Rect(expanded.left(), expanded.top(), expanded.right(), expanded.bottom());
        }
    }
    interface BoundsListener { void onBoundsChanged(List<Rect> bounds); }
    interface EdgeInputListener { void onEdgeInput(String id, ShellPanel.Edge edge, boolean inside, MotionEvent event); }
    private static final Object REGISTRY_LOCK = new Object();
    private static final Map<Integer, DesktopTaskbarHost> HOSTS = new HashMap<>();
    private static final Map<Integer, DesktopChromePanels> ACTIVITIES = new HashMap<>();
    private final int mDisplayId;
    private final BoundsListener mBoundsListener;
    private List<Panel> mPanels = List.of();
    private boolean mPresented = true, mEdgeHidden, mReleased;
    private boolean mLayoutPending, mPresentationPending, mBoundsPending;
    private int mEdgeHeight = 1;
    private String mPointerPanel;
    private EdgeInputListener mEdgeInputListener;

    DesktopTaskbarHost(int displayId, BoundsListener boundsListener) {
        if (displayId == Display.INVALID_DISPLAY) throw new IllegalArgumentException("Native panels require a display");
        mDisplayId = displayId; mBoundsListener = boundsListener;
    }
    private DesktopChromePanels mLocal;

    void bindLocal(DesktopChromePanels local) {
        mLocal = java.util.Objects.requireNonNull(local);
    }

    void edgeInput(Panel panel, boolean inside, MotionEvent event) {
        if (!mReleased && mEdgeInputListener != null)
            mEdgeInputListener.onEdgeInput(panel.id(), panel.edge(), inside, event);
    }

    boolean attachPanels(List<Panel> panels) {
        if (mReleased || panels.isEmpty()) return false;
        if (mLocal == null) synchronized (REGISTRY_LOCK) { HOSTS.put(mDisplayId, this); }
        if (mPanels.equals(panels)) apply(currentActivity());
        else updatePanels(panels);
        return true;
    }
    void updatePanels(List<Panel> panels) {
        if (mReleased) return;
        if (!mPanels.equals(panels)) {
            mPanels = List.copyOf(panels);
            mLayoutPending = true;
            mBoundsPending = mBoundsListener != null;
        }
        flush();
    }
    List<Rect> boundsList() { return mPanels.stream().map(p -> new Rect(p.content())).toList(); }
    List<Panel> panels() { return mPanels; }
    Rect appliedBounds() { return mPanels.isEmpty() ? new Rect() : new Rect(mPanels.get(0).content()); }
    boolean contains(float x, float y) {
        var activity = currentActivity();
        return activity != null && activity.containsInput(x, y);
    }
    private static ShellBounds bounds(Rect r) { return new ShellBounds(r.left, r.top, r.right, r.bottom); }
    void setPresented(boolean presented) {
        if (mReleased) return;
        if (mPresented != presented) { mPresented = presented; mPresentationPending = true; }
        flush();
    }
    void setReveal(boolean hidden, int edgeHeight, String pointerPanel) {
        if (mReleased) return;
        int height = Math.max(1, edgeHeight);
        if (mEdgeHidden != hidden || mEdgeHeight != height || !java.util.Objects.equals(mPointerPanel, pointerPanel)) {
            mEdgeHidden = hidden; mEdgeHeight = height; mPointerPanel = pointerPanel;
            mPresentationPending = true;
        }
        flush();
    }
    void setEdgeInputListener(EdgeInputListener listener) { if (!mReleased) mEdgeInputListener = listener; }
    void release() {
        if (mReleased) return;
        mReleased = true;
        DesktopChromePanels activity = mLocal;
        mLocal = null;
        synchronized (REGISTRY_LOCK) {
            if (HOSTS.get(mDisplayId) == this) { HOSTS.remove(mDisplayId); activity = ACTIVITIES.get(mDisplayId); }
        }
        mPanels = List.of(); mEdgeInputListener = null;
        if (activity != null) activity.detachPanels();
    }
    static void registerActivity(int displayId, DesktopChromePanels activity) {
        if (displayId == Display.INVALID_DISPLAY || activity == null) return;
        final DesktopTaskbarHost host;
        final DesktopChromePanels previous;
        synchronized (REGISTRY_LOCK) { previous = ACTIVITIES.put(displayId, activity); host = HOSTS.get(displayId); }
        if (previous != null && previous != activity) {
            ResourceCleanup.run(previous::retireChromeHost, () -> { if (host != null) host.apply(activity); });
        } else if (host != null) host.apply(activity);
    }
    static void unregisterActivity(int displayId, DesktopChromePanels activity) {
        synchronized (REGISTRY_LOCK) { if (ACTIVITIES.get(displayId) == activity) ACTIVITIES.remove(displayId); }
    }
    static void dispatchEdgeInput(int displayId, Panel panel, boolean inside, MotionEvent event) {
        final DesktopTaskbarHost host;
        synchronized (REGISTRY_LOCK) { host = HOSTS.get(displayId); }
        if (host != null && event != null) host.edgeInput(panel, inside, event);
    }
    private DesktopChromePanels currentActivity() {
        if (mLocal != null) return mLocal;
        synchronized (REGISTRY_LOCK) { return HOSTS.get(mDisplayId) == this ? ACTIVITIES.get(mDisplayId) : null; }
    }
    private void apply(DesktopChromePanels activity) {
        if (activity == null || activity != currentActivity() || mReleased) return;
        mLayoutPending = true;
        flush(activity);
    }
    private void flush() {
        if (mLayoutPending || mPresentationPending || mBoundsPending) flush(currentActivity());
    }
    private void flush(DesktopChromePanels activity) {
        if (activity == null) return;
        if (mLayoutPending) {
            mLayoutPending = false;
            try { activity.attachPanels(mPanels); }
            catch (RuntimeException | Error error) { mLayoutPending = true; throw error; }
            mPresentationPending = true;
            if (activity != currentActivity()) return;
        }
        if (mPresentationPending) {
            mPresentationPending = false;
            try { activity.setPresentation(mPresented, mEdgeHidden, mEdgeHeight, mPointerPanel); }
            catch (RuntimeException | Error error) { mPresentationPending = true; throw error; }
        }
        if (mBoundsPending && activity == currentActivity()) {
            mBoundsPending = false;
            try { mBoundsListener.onBoundsChanged(boundsList()); }
            catch (RuntimeException | Error error) { mBoundsPending = true; throw error; }
        }
    }
}
