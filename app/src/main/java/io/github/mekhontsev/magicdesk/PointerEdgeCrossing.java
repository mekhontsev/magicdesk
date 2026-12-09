package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Moves the pointer between arranged displays at their shared edges.
 *
 * <p>Android draws and clamps the cursor; MagicDesk never reads the device streams. One-pixel
 * accessibility overlay strips along each shared edge receive hover when the cursor reaches
 * that edge. The input owner then moves the existing route to the neighbor in place, and
 * {@link PointerLanding} positions the shared cursor at the matching point using the phone
 * pointer. Crossing exists only while the Desktop shortcut service (the overlay owner) runs
 * and input is routed; a pressed button delivers no hover, so drags never cross. A window
 * follows only when a frame drag released it on the edge ({@link WindowEdgeDrag}), and only
 * after the route has moved.
 */
final class PointerEdgeCrossing implements DisplayManager.DisplayListener {
    interface Input {
        int readyDisplay();
        boolean crossTo(int displayId, Runnable ready);
        boolean nudge(float dx, float dy);
        void setActive(boolean active);
    }

    private static final String TAG = "MagicDeskEdgeCrossing";
    private static final long LANDING_STEP_TIMEOUT_MS = 250L;
    private static final long ROUTE_MOVE_TIMEOUT_MS = 2_000L;
    // Android estimates pointer speed from the interval since the previous motion; a correction
    // sent right after a report is strongly accelerated, so each correction waits briefly.
    private static final long CORRECTION_PACING_MS = 40L;
    // The landing catcher spans this fraction of the display measured inward from the edge.
    private static final int CATCHER_FRACTION = 3;

    private final Context mContext;
    private final Handler mHandler;
    private final Input mInput;
    private final ExecutorService mCatalog = Executors.newSingleThreadExecutor(r -> {
        final Thread thread = new Thread(r, "MagicDeskEdgeCatalog");
        thread.setDaemon(true);
        return thread;
    });
    /** One edge window; it is one pixel thick except while it catches a landing. */
    private record Strip(int displayId, View view, WindowManager.LayoutParams params,
            DisplayArrangement.Edge edge, int displayWidth, int displayHeight) { }

    private final Map<Integer, List<Strip>> mStrips = new HashMap<>();
    private final Map<Integer, WindowManager> mWindowManagers = new HashMap<>();
    private final Map<Integer, Context> mOverlayContexts = new HashMap<>();
    private boolean mEnabled = true;
    private boolean mStarted;
    private final Runnable mOverlayAvailability = this::onOverlayAvailabilityChanged;
    private boolean mActive;
    private long mCatalogGeneration;
    private DisplayArrangementSet mSet;
    private DisplayArrangement mArrangement;
    private PointerLanding mLanding;
    private int mLandingDisplay = -1;
    private Strip mCatcher;
    private boolean mAwaitingReport;

    private Runnable mPendingCorrection = () -> { };
    private final Runnable mLandingTimeout = () -> applyLanding(mLanding == null ? null : mLanding.onTimeout());
    private final Runnable mRouteMoveTimeout = () -> {
        Log.w(TAG, "input route did not move in time; crossing abandoned");
        cancelLanding();
        reconcile();
    };

    PointerEdgeCrossing(final Context context, final Handler handler, final Input input) {
        mContext = context;
        mHandler = handler;
        mInput = input;
    }

    static boolean supported() {
        // Android 14 routes every pointer to one global display; a route cannot follow an edge.
        return !FrameworkInputRoutingApi.usesGlobalPointerRouting(Build.VERSION.SDK_INT);
    }

    void start() {
        if (mStarted) return;
        mStarted = true;
        final DisplayManager displays = mContext.getSystemService(DisplayManager.class);
        if (displays != null) displays.registerDisplayListener(this, mHandler);
        DesktopShortcutService.addAvailabilityListener(mOverlayAvailability);
        reconcile();
    }

    void stop() {
        if (!mStarted) return;
        mStarted = false;
        final DisplayManager displays = mContext.getSystemService(DisplayManager.class);
        if (displays != null) displays.unregisterDisplayListener(this);
        DesktopShortcutService.removeAvailabilityListener(mOverlayAvailability);
        deactivate();
        mCatalog.shutdownNow();
    }

    private void onOverlayAvailabilityChanged() {
        mHandler.post(this::reconcile);
    }

    /** Applies the crossing setting and re-reads the saved arrangement. */
    void refreshSettings(final boolean enabled) {
        mEnabled = enabled;
        reconcile();
    }

    /** Re-evaluates activity after input, display, setting or overlay-owner changes. */
    void reconcile() {
        // A crossing in flight owns the transient unrouted state; it reconciles when done.
        if (!mStarted || mLanding != null) return;
        if (!mEnabled || !supported() || !DesktopShortcutService.isOverlayAvailable()
                || mInput.readyDisplay() < 0) {
            deactivate();
            return;
        }
        final long generation = ++mCatalogGeneration;
        mCatalog.execute(() -> {
            DesktopDisplayInfo[] displays;
            try {
                displays = DesktopDisplayCatalog.read();
            } catch (java.io.IOException error) {
                Log.w(TAG, "display inventory unavailable", error);
                displays = new DesktopDisplayInfo[0];
            }
            final DisplayArrangementSet set = DisplayArrangementSet.of(displays);
            final DisplayArrangement arrangement = set.resolve();
            mHandler.post(() -> {
                if (generation == mCatalogGeneration && mStarted) apply(set, arrangement);
            });
        });
    }

    private void apply(final DisplayArrangementSet set, final DisplayArrangement arrangement) {
        final DisplayArrangementSet.Member current = set.byDisplay(mInput.readyDisplay());
        if (current == null || arrangement.spans(current.key()).isEmpty()) {
            deactivate();
            return;
        }
        if (mArrangement != null && mSet != null && arrangement.screens().equals(mArrangement.screens())
                && set.members().equals(mSet.members()) && !mStrips.isEmpty()) {
            return;
        }
        mSet = set;
        mArrangement = arrangement;
        final Map<Integer, WindowEdgeDrag.Display> displays = new HashMap<>();
        for (final DisplayArrangementSet.Member member : set.members()) {
            displays.put(member.displayId(), new WindowEdgeDrag.Display(member.key(), member.width(), member.height()));
        }
        WindowEdgeDrag.arrange(arrangement, displays);
        removeStrips();
        for (final DisplayArrangementSet.Member member : set.members()) {
            final List<DisplayArrangement.Span> spans = arrangement.spans(member.key());
            final java.util.EnumSet<DisplayArrangement.Edge> edges =
                    java.util.EnumSet.noneOf(DisplayArrangement.Edge.class);
            for (final DisplayArrangement.Span span : spans) edges.add(span.edge());
            for (final DisplayArrangement.Edge edge : edges) addStrip(member, edge);
        }
        if (!mActive) {
            mActive = true;
            mInput.setActive(true);
        }
    }

    private void deactivate() {
        cancelLanding();
        removeStrips();
        mSet = null;
        mArrangement = null;
        WindowEdgeDrag.arrange(null, null);
        if (mActive) {
            mActive = false;
            mInput.setActive(false);
        }
    }

    private void addStrip(final DisplayArrangementSet.Member member, final DisplayArrangement.Edge edge) {
        WindowManager windows = mWindowManagers.get(member.displayId());
        if (windows == null) {
            final Context overlay = DesktopShortcutService.switcherContext(member.displayId());
            if (overlay == null) return;
            windows = overlay.getSystemService(WindowManager.class);
            if (windows == null) return;
            mWindowManagers.put(member.displayId(), windows);
            mOverlayContexts.put(member.displayId(), overlay);
        }
        final boolean vertical = edge == DisplayArrangement.Edge.LEFT || edge == DisplayArrangement.Edge.RIGHT;
        final WindowManager.LayoutParams params = new WindowManager.LayoutParams(0, 0,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSPARENT);
        params.gravity = Gravity.TOP | Gravity.START;
        layout(params, edge, member.width(), member.height(), 1);
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        params.setFitInsetsTypes(0);
        params.setTitle("MagicDesk edge " + edge.name().toLowerCase(java.util.Locale.ROOT));
        final int displayId = member.displayId();
        final View strip = new View(mOverlayContexts.get(displayId));
        strip.setOnHoverListener((view, event) -> {
            onHover(displayId, edge, event, vertical ? event.getY() : event.getX(),
                    atEdge(edge, event, member.width(), member.height()));
            return true;
        });
        try {
            windows.addView(strip, params);
            mStrips.computeIfAbsent(displayId, ignored -> new ArrayList<>())
                    .add(new Strip(displayId, strip, params, edge, member.width(), member.height()));
        } catch (RuntimeException error) {
            Log.w(TAG, "cannot add edge strip on display " + displayId, error);
        }
    }

    /** Sizes a strip to {@code thickness} pixels measured inward from its edge. */
    private static void layout(final WindowManager.LayoutParams params, final DisplayArrangement.Edge edge,
            final int width, final int height, final int thickness) {
        final boolean vertical = edge == DisplayArrangement.Edge.LEFT || edge == DisplayArrangement.Edge.RIGHT;
        params.width = vertical ? thickness : width;
        params.height = vertical ? height : thickness;
        params.x = edge == DisplayArrangement.Edge.RIGHT ? width - thickness : 0;
        params.y = edge == DisplayArrangement.Edge.BOTTOM ? height - thickness : 0;
    }

    private static void layout(final Strip strip, final int thickness) {
        layout(strip.params(), strip.edge(), strip.displayWidth(), strip.displayHeight(), thickness);
    }

    /**
     * Widens the arrival strip while a landing runs. Users keep moving inward after crossing,
     * which would carry the cursor off a one-pixel strip before its position is corrected.
     * Hover over the band is consumed for the few hundred milliseconds of a landing.
     */
    private void setCatcher(final int displayId, final DisplayArrangement.Edge edge) {
        if (mCatcher != null) {
            layout(mCatcher, 1);
            update(mCatcher);
            mCatcher = null;
        }
        if (edge == null) return;
        for (final Strip strip : mStrips.getOrDefault(displayId, List.of())) {
            if (strip.edge() != edge) continue;
            final boolean vertical = edge == DisplayArrangement.Edge.LEFT || edge == DisplayArrangement.Edge.RIGHT;
            layout(strip, Math.max(1, (vertical ? strip.displayWidth() : strip.displayHeight()) / CATCHER_FRACTION));
            update(strip);
            mCatcher = strip;
            return;
        }
    }

    private void update(final Strip strip) {
        final WindowManager windows = mWindowManagers.get(strip.displayId());
        try {
            if (windows != null && strip.view().isAttachedToWindow()) windows.updateViewLayout(strip.view(), strip.params());
        } catch (RuntimeException error) {
            Log.w(TAG, "cannot resize edge strip", error);
        }
    }

    private void removeStrips() {
        mCatcher = null;
        for (final Map.Entry<Integer, List<Strip>> entry : mStrips.entrySet()) {
            final WindowManager windows = mWindowManagers.get(entry.getKey());
            for (final Strip strip : entry.getValue()) {
                try {
                    if (windows != null) windows.removeViewImmediate(strip.view());
                } catch (RuntimeException ignored) {
                    // The display or the overlay owner already went away.
                }
            }
        }
        mStrips.clear();
        mWindowManagers.clear();
        mOverlayContexts.clear();
    }

    /**
     * Whether the event lies on the outermost pixel row or column. The strip may still be
     * catcher-sized when an event arrives after a landing, so its bounds do not prove that.
     */
    private static boolean atEdge(final DisplayArrangement.Edge edge, final MotionEvent event,
            final int width, final int height) {
        return switch (edge) {
            case LEFT -> event.getRawX() < 1f;
            case RIGHT -> event.getRawX() >= width - 1;
            case TOP -> event.getRawY() < 1f;
            case BOTTOM -> event.getRawY() >= height - 1;
        };
    }

    private void onHover(final int displayId, final DisplayArrangement.Edge edge, final MotionEvent event,
            final float along, final boolean atEdge) {
        final int action = event.getActionMasked();
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "hover display=" + displayId + " edge=" + edge + " action=" + action
                    + " device=" + event.getDeviceId()
                    + " raw=" + event.getRawX() + "," + event.getRawY() + " atEdge=" + atEdge
                    + " along=" + Math.round(along) + " landing=" + (mLanding != null)
                    + " ready=" + mInput.readyDisplay());
        }
        if (action != MotionEvent.ACTION_HOVER_ENTER && action != MotionEvent.ACTION_HOVER_MOVE) return;
        if (mLanding != null) {
            // Only the first report after each sent move measures that move.
            if (displayId == mLandingDisplay && edge == mLanding.edge() && mAwaitingReport) {
                mAwaitingReport = false;
                mHandler.removeCallbacks(mLandingTimeout);
                Log.d(TAG, "landing report along=" + Math.round(along));
                final PointerLanding.Move move = mLanding.onPosition(Math.round(along));
                if (move == null) return;
                final PointerLanding landing = mLanding;
                mHandler.removeCallbacks(mPendingCorrection);
                mPendingCorrection = () -> { if (mLanding == landing) applyLanding(move); };
                RuntimeDelays.schedule(mHandler, mPendingCorrection, RuntimeDelays.Reason.INPUT_GESTURE,
                        CORRECTION_PACING_MS);
            }
            return;
        }
        // Every strip hover consumes a released frame drag, so only this crossing can carry it.
        final WindowEdgeDrag.Released carried = WindowEdgeDrag.claim(displayId, edge);
        if (!atEdge || mArrangement == null || mSet == null || displayId != mInput.readyDisplay()) return;
        final DisplayArrangementSet set = mSet;
        final DisplayArrangement arrangement = mArrangement;
        final DisplayArrangementSet.Member source = mSet.byDisplay(displayId);
        if (source == null) return;
        final DisplayArrangement.Crossing crossing = mArrangement.cross(source.key(), edge, Math.round(along));
        final DisplayArrangementSet.Member target = crossing == null ? null : mSet.byKey(crossing.key());
        if (target == null) return;
        final boolean vertical = crossing.arrivalEdge() == DisplayArrangement.Edge.LEFT
                || crossing.arrivalEdge() == DisplayArrangement.Edge.RIGHT;
        final PointerLanding landing = new PointerLanding(crossing.arrivalEdge(),
                vertical ? crossing.y() : crossing.x(), vertical ? target.height() : target.width());
        mLanding = landing;
        mLandingDisplay = target.displayId();
        setCatcher(target.displayId(), crossing.arrivalEdge());
        Log.i(TAG, "cross display=" + displayId + " edge=" + edge + " along=" + Math.round(along)
                + " -> display=" + target.displayId() + " arrival=" + crossing.arrivalEdge()
                + " at=" + crossing.x() + "," + crossing.y());
        // EVENT_WAIT: the input owner's route-moved callback; timeout abandons this crossing.
        mHandler.postDelayed(mRouteMoveTimeout, ROUTE_MOVE_TIMEOUT_MS);
        if (!mInput.crossTo(target.displayId(), () -> {
            mHandler.removeCallbacks(mRouteMoveTimeout);
            if (mLanding != landing) return;
            // The pointer is on the neighbor; only now does a released frame drag follow it.
            if (carried != null) WindowPointerHandoff.carry(set, arrangement, source, carried, Math.round(along));
            applyLanding(landing.start());
        })) {
            mHandler.removeCallbacks(mRouteMoveTimeout);
            cancelLanding();
        }
    }

    private void applyLanding(final PointerLanding.Move move) {
        if (move == null || mLanding == null) return;
        if (!mInput.nudge(move.dx(), move.dy())) {
            // The phone pointer is not ready: leave the cursor where Android put it.
            finishLanding();
            return;
        }
        if (move.done()) {
            finishLanding();
            return;
        }
        mAwaitingReport = true;
        // EVENT_WAIT: hover report from the arrival strip; timeout finishes the landing in place.
        mHandler.postDelayed(mLandingTimeout, LANDING_STEP_TIMEOUT_MS);
    }

    private void finishLanding() {
        mHandler.removeCallbacks(mLandingTimeout);
        Log.i(TAG, "landing finished display=" + mLandingDisplay);
        // The final move stepped inward, off the one-pixel strip, so it cannot cross back.
        cancelLanding();
        reconcile();
    }

    private void cancelLanding() {
        mHandler.removeCallbacks(mPendingCorrection);
        mHandler.removeCallbacks(mLandingTimeout);
        mHandler.removeCallbacks(mRouteMoveTimeout);
        mLanding = null;
        mLandingDisplay = -1;
        mAwaitingReport = false;
        setCatcher(-1, null);
    }

    @Override public void onDisplayAdded(final int displayId) { reconcile(); }
    @Override public void onDisplayRemoved(final int displayId) { reconcile(); }
    @Override public void onDisplayChanged(final int displayId) {
        // Rotation and mode changes move edges; content-only changes are filtered by the catalog.
        if (mSet == null || mSet.byDisplay(displayId) != null) reconcile();
    }
}
