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
    /**
     * A {@code statusBand} panel covers the system status bar strip, which Android keeps
     * visible while freeform windows are shown; only an accessibility overlay can be placed there.
     */
    record Panel(String id, View view, ShellPanel.Edge edge, Rect content, Rect paint, Rect output, int overflow,
            boolean statusBand) {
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
    private static final Map<Integer, DesktopChromeActivity> ACTIVITIES = new HashMap<>();
    private static final java.util.Set<Integer> SHADE_DISPLAYS = new java.util.HashSet<>();
    private final int mDisplayId;
    private final BoundsListener mBoundsListener;
    private List<Panel> mPanels = List.of();
    private Panel mStrip;
    private boolean mPresented = true, mEdgeHidden, mBandsHidden, mReleased;
    private boolean mLayoutPending, mStripPending, mPresentationPending, mBoundsPending;
    private int mEdgeHeight = 1;
    private String mPointerPanel;
    private EdgeInputListener mEdgeInputListener;

    DesktopTaskbarHost(int displayId, BoundsListener boundsListener) {
        if (displayId == Display.INVALID_DISPLAY) throw new IllegalArgumentException("Native panels require a display");
        mDisplayId = displayId; mBoundsListener = boundsListener;
    }
    boolean attachPanels(List<Panel> panels) {
        if (mReleased || panels.isEmpty()) return false;
        synchronized (REGISTRY_LOCK) { HOSTS.put(mDisplayId, this); }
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
    /**
     * Conceals the panels to their reveal edges, except the pointer's revealed panel. Status bands
     * stay unless {@code bands} conceals them too: auto-hide cannot give windows the status bar
     * strip they cover, whereas fullscreen policy gives an application the whole display.
     */
    void setReveal(boolean hidden, boolean bands, int edgeHeight, String pointerPanel) {
        if (mReleased) return;
        int height = Math.max(1, edgeHeight);
        boolean bandsHidden = hidden && bands;
        if (mEdgeHidden != hidden || mBandsHidden != bandsHidden || mEdgeHeight != height
                || !java.util.Objects.equals(mPointerPanel, pointerPanel)) {
            mEdgeHidden = hidden; mBandsHidden = bandsHidden; mEdgeHeight = height; mPointerPanel = pointerPanel;
            mPresentationPending = true;
        }
        flush();
    }
    /** Shows {@code strip}, a status-band surface outside the theme's panels, or hides it when null. */
    void setStatusStrip(Panel strip) {
        if (mReleased) return;
        if (strip != null && !strip.statusBand()) throw new IllegalArgumentException("A status strip covers the status band");
        if (!java.util.Objects.equals(mStrip, strip)) { mStrip = strip; mStripPending = true; }
        flush();
    }
    void setEdgeInputListener(EdgeInputListener listener) { if (!mReleased) mEdgeInputListener = listener; }
    void release() {
        if (mReleased) return;
        mReleased = true;
        DesktopChromeActivity activity = null;
        synchronized (REGISTRY_LOCK) {
            if (HOSTS.get(mDisplayId) == this) { HOSTS.remove(mDisplayId); activity = ACTIVITIES.get(mDisplayId); }
        }
        mPanels = List.of(); mStrip = null; mEdgeInputListener = null;
        if (activity != null) activity.detachPanels();
    }
    static void registerActivity(int displayId, DesktopChromeActivity activity) {
        if (displayId == Display.INVALID_DISPLAY || activity == null) return;
        final DesktopTaskbarHost host;
        final DesktopChromeActivity previous;
        synchronized (REGISTRY_LOCK) { previous = ACTIVITIES.put(displayId, activity); host = HOSTS.get(displayId); }
        if (previous != null && previous != activity) {
            ResourceCleanup.run(previous::retireChromeHost, () -> { if (host != null) host.apply(activity); });
        } else if (host != null) host.apply(activity);
    }
    static void unregisterActivity(int displayId, DesktopChromeActivity activity) {
        synchronized (REGISTRY_LOCK) { if (ACTIVITIES.get(displayId) == activity) ACTIVITIES.remove(displayId); }
    }
    /** Records whether the keyguard or notification shade covers the display; main thread. */
    static void setSystemShadeShown(int displayId, boolean shown) {
        if (displayId == Display.INVALID_DISPLAY) return;
        final DesktopChromeActivity activity;
        synchronized (REGISTRY_LOCK) {
            if (shown ? !SHADE_DISPLAYS.add(displayId) : !SHADE_DISPLAYS.remove(displayId)) return;
            activity = ACTIVITIES.get(displayId);
        }
        if (activity != null) activity.setSystemShadeShown(shown);
    }
    static boolean systemShadeShown(int displayId) {
        synchronized (REGISTRY_LOCK) { return SHADE_DISPLAYS.contains(displayId); }
    }
    static void dispatchEdgeInput(int displayId, Panel panel, boolean inside, MotionEvent event) {
        final DesktopTaskbarHost host;
        synchronized (REGISTRY_LOCK) { host = HOSTS.get(displayId); }
        if (host != null && !host.mReleased && host.mEdgeInputListener != null && event != null)
            host.mEdgeInputListener.onEdgeInput(panel.id(), panel.edge(), inside, event);
    }
    private DesktopChromeActivity currentActivity() {
        synchronized (REGISTRY_LOCK) { return HOSTS.get(mDisplayId) == this ? ACTIVITIES.get(mDisplayId) : null; }
    }
    private void apply(DesktopChromeActivity activity) {
        if (activity == null || activity != currentActivity() || mReleased) return;
        mLayoutPending = true;
        flush(activity);
    }
    private void flush() {
        if (mLayoutPending || mStripPending || mPresentationPending || mBoundsPending) flush(currentActivity());
    }
    private void flush(DesktopChromeActivity activity) {
        if (activity == null) return;
        if (mLayoutPending) {
            mLayoutPending = false;
            try { activity.attachPanels(mPanels); }
            catch (RuntimeException | Error error) { mLayoutPending = true; throw error; }
            mStripPending = true;
            mPresentationPending = true;
            if (activity != currentActivity()) return;
        }
        if (mStripPending) {
            mStripPending = false;
            try { activity.attachStatusStrip(mStrip); }
            catch (RuntimeException | Error error) { mStripPending = true; throw error; }
            mPresentationPending = true;
            if (activity != currentActivity()) return;
        }
        if (mPresentationPending) {
            mPresentationPending = false;
            try { activity.setPresentation(mPresented, mEdgeHidden, mBandsHidden, mEdgeHeight, mPointerPanel); }
            catch (RuntimeException | Error error) { mPresentationPending = true; throw error; }
        }
        if (mBoundsPending && activity == currentActivity()) {
            mBoundsPending = false;
            try { mBoundsListener.onBoundsChanged(boundsList()); }
            catch (RuntimeException | Error error) { mBoundsPending = true; throw error; }
        }
    }
}
