package io.github.mekhontsev.magicdesk;

import android.app.ActivityOptions;
import android.content.Intent;
import android.graphics.Rect;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Window roots that frame Desktop windows with MagicDesk's own title bar and border.
 *
 * <p>A window root is a MULTI_WINDOW root task created through a TaskOrganizer that never
 * registers, so WMShell keeps presenting every surface and draws no caption for it. It holds two
 * tasks: the frame task, a non-focusable {@link WindowFrameActivity}, fills the window's bounds,
 * and above it a content root, created the same way, holds the application task at the content
 * area inside them. Android may reset the bounds of a task that an Activity starts in, as ColorOS
 * does, and a task inside a root that an organizer created then fills its parent: the application
 * fills its content root, never the whole window. WM raises, orders and hides the root as one
 * window; a tap in the application raises its frame with it. The application task remains the
 * window's identity; the roots and the frame are infrastructure.
 *
 * <p>Every change that shows is one CHANGE transition, which WMShell adopts. A window's roots and
 * frame start hidden at the bottom of the default task area, and its application enters the
 * content root in the transition that shows the window, so no window shows without its frame: a
 * window leaving a fullscreen plane enters its new content root directly. A window entering a
 * fullscreen plane lets go of its frame and roots at once. An application that
 * moves itself to the back, as on Back in its root Activity, leaves the roots: Android moves a
 * task out of a root that an organizer created to behind HOME and leaves the root to its
 * organizer. Its window then minimizes as a whole. A window whose application leaves its roots
 * otherwise loses them. A frame task is excluded from recents, and Android
 * trims such a task once it is behind HOME, as a minimized window's is, so frames are exempted
 * where Android allows it. A window whose frame ends anyway gets a new one in its root, which
 * stays where it is; where that is not possible, the frame and root go, and the application
 * returns to the default task area as a freeform window at the window's bounds and at the root's
 * side of HOME. Task samples only prompt that repair; it acts on the live hierarchy.
 *
 * <p>Android keeps a window root when the privileged service that framed it ends. The next
 * service takes such windows on as a session first configures their display, recognizing each
 * root by its frame, whose intent names the application it frames.
 */
final class ShellWindowFrames implements AutoCloseable {
    interface Listener {
        void onError(String error);
    }

    private static final String TAG = "MagicDeskFrames";
    private static final long TIMEOUT_MILLIS = 5_000L;
    private static final long INTERVAL_MILLIS = 50L;
    private static final int WINDOWING_MODE_UNDEFINED = 0;
    private static final int WINDOWING_MODE_FREEFORM = 5;
    /**
     * New frames a window may get in a row for frames that end as they start, so a failing frame
     * cannot loop. A frame that lasted {@link #STABLE_FRAME_MILLIS}, such as one Android trims
     * after a long session, did not fail; its window may get new frames again.
     */
    private static final int FRAME_RELAUNCHES = 3;
    private static final long STABLE_FRAME_MILLIS = 10_000L;

    /** A framed window, identified by its application task. */
    private static final class Frame {
        final int displayId;
        final int appTaskId;
        final FrameworkRootTaskApi.Root root;
        /** The root in the window root that holds the application, at the content bounds. */
        final FrameworkRootTaskApi.Root content;
        int frameTaskId;
        /** When its frame started, and the new frames it got since a frame last lasted. */
        long startedAt = SystemClock.elapsedRealtime();
        int relaunches;
        Rect window;
        /** The frame it has now, and the title bar and border it has when it is not maximized. */
        WindowFrameGeometry geometry;
        WindowFrameGeometry style;

        Frame(final int displayId, final int appTaskId, final FrameworkRootTaskApi.Root root,
                final FrameworkRootTaskApi.Root content, final int frameTaskId, final Rect window,
                final WindowFrameGeometry style, final WindowFrameGeometry geometry) {
            this.displayId = displayId;
            this.appTaskId = appTaskId;
            this.root = root;
            this.content = content;
            this.frameTaskId = frameTaskId;
            this.window = new Rect(window);
            this.style = style;
            this.geometry = geometry;
        }
    }

    private final Object mService;
    private final Listener mListener;
    private final ExecutorService mRepairs = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "MagicDeskWindowFrames");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<Integer, Frame> mFrames = new LinkedHashMap<>();
    /** Roots prepared for a window that has not entered them yet, which are no orphans. */
    private final Set<Integer> mPreparedRoots = new HashSet<>();
    private final Set<Integer> mPendingRepairs = new HashSet<>();
    private WindowFrameGeometry mStyle;
    private Rect mWorkArea;
    private boolean mClosed;

    ShellWindowFrames(final Object service, final Listener listener) {
        mService = service;
        mListener = listener;
    }

    /**
     * Sets the work area of the Desktop display and the title bar and border of its framed
     * windows, or none while Desktop does not frame windows. Framed windows take a new title bar
     * and border at once; a maximized window without them stays so.
     */
    synchronized void configure(final Rect workArea, final WindowFrameGeometry style) {
        mWorkArea = workArea == null || workArea.isEmpty() ? null : new Rect(workArea);
        mStyle = style;
        if (style == null || mClosed) return;
        for (final Frame frame : new ArrayList<>(mFrames.values())) {
            if (frame.style.equals(style)) continue;
            frame.style = style;
            if (frame.geometry.equals(WindowFrameGeometry.NONE)) continue;
            try {
                place(frame, frame.window, styled(style, frame.window));
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "could not restyle window frame task=" + frame.appTaskId, error);
                mListener.onError("could not restyle window frame " + frame.appTaskId + ": " + error);
            }
        }
    }

    /** The title bar and border of framed windows, or null while Desktop does not frame windows. */
    synchronized WindowFrameGeometry style() {
        return mStyle;
    }

    /**
     * The frame a window framed at {@code window} with {@code geometry} has: that geometry, or
     * when null its title bar and border, without the border while it fills the work area.
     */
    synchronized WindowFrameGeometry geometryAt(final Rect window, final WindowFrameGeometry geometry) {
        if (geometry != null) return geometry;
        if (mStyle == null) throw new IllegalStateException("Desktop does not frame windows");
        return styled(mStyle, window);
    }

    /** The applications of the framed windows, each of them a Desktop window. */
    synchronized Set<Integer> framedTaskIds() {
        return new HashSet<>(mFrames.keySet());
    }

    synchronized boolean isFramed(final int appTaskId) {
        return mFrames.containsKey(appTaskId);
    }

    /** The root that holds a framed window, which hierarchy operations on the window move. */
    synchronized Object windowToken(final int appTaskId) {
        final Frame frame = mFrames.get(appTaskId);
        return frame == null ? null : frame.root.token;
    }

    /** A window root, content root or frame task, which is no window itself. */
    synchronized boolean isInfrastructure(final int taskId) {
        for (final Frame frame : mFrames.values()) {
            if (frame.root.taskId == taskId || frame.content.taskId == taskId
                    || frame.frameTaskId == taskId) {
                return true;
            }
        }
        return false;
    }

    /**
     * Frames a Desktop window, a root of the display's default task area, at {@code window} and
     * raises it in one {@code transition}: OPEN shows a window launched hidden. It has
     * {@code geometry}, such as none for a maximized window whose controls the title strip
     * carries, or its title bar and border when null. Its application takes {@code densityDpi}.
     * A framed window is placed there instead, unless it is there already.
     */
    synchronized void frame(final int displayId, final int appTaskId, final Rect window,
            final WindowFrameGeometry geometry, final int densityDpi,
            final ShellWindowTransitionExecutor.SystemTransition transition)
            throws ReflectiveOperationException {
        if (mClosed) throw new IllegalStateException("window frames are closed");
        final WindowFrameGeometry style = mStyle;
        if (style == null) throw new IllegalStateException("Desktop does not frame windows");
        final Frame existing = mFrames.get(appTaskId);
        if (existing != null) {
            if (existing.displayId != displayId) {
                throw new IllegalStateException("window is framed on display " + existing.displayId);
            }
            existing.style = style;
            final WindowFrameGeometry shown = geometry == null ? styled(style, window) : geometry;
            // A window that a transfer framed where it is wanted needs no further transition.
            if (!window.equals(existing.window) || !shown.equals(existing.geometry)) {
                place(existing, window, shown);
            }
            return;
        }
        final Object app = HiddenTaskApi.requireTask(mService, displayId, appTaskId);
        if (!isDefaultAreaRoot(displayId, appTaskId)) {
            throw new IllegalStateException("task is not a window of the default task area: " + appTaskId);
        }
        final Object appToken = HiddenTaskApi.getTaskToken(app);
        final Prepared prepared = prepare(displayId, appTaskId, window, geometry);
        try {
            final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
            final Object transaction = windowing.newTransaction();
            windowing.reparent(transaction, appToken, prepared.parentToken(), true);
            // Multi-window in its own right, not by inheritance: an application that Android
            // moves out of its root keeps its mode, so it never shows as a fullscreen task.
            windowing.setWindowingMode(transaction, appToken,
                    FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW);
            windowing.setBounds(transaction, appToken, prepared.content());
            DesktopTaskDensity.apply(windowing, transaction, appToken, densityDpi);
            windowing.setForceTranslucent(transaction, appToken, false);
            // Android draws no caption in a window root; the application reserves none.
            TaskCaptionInsetsCommand.addCaptionInsetOperation(transaction, appToken, true);
            if (transition == ShellWindowTransitionExecutor.SystemTransition.OPEN) {
                // A launched window takes the focus that Android's reveal gives it: its display
                // rises with it. A window framed where it is keeps the display's place.
                windowing.reorder(transaction, prepared.root.token, true, true);
            } else {
                windowing.reorder(transaction, prepared.root.token, true);
            }
            submit(displayId, windowing, transaction, transition, "frame-desktop-window");
        } catch (ReflectiveOperationException | RuntimeException error) {
            try {
                discard(prepared);
            } catch (ReflectiveOperationException | RuntimeException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
        attach(prepared);
    }

    /**
     * Frames a running task of display {@code sourceDisplayId} as a Desktop window of
     * {@code displayId} at {@code window}, with {@code geometry} or its title bar and border when
     * null: the window's roots and frame start hidden, and the task's prepared transfer moves it
     * into the content root in the CHANGE that shows the window, so it never shows there without
     * its frame or with Android's caption. A failed transfer returns the task to its source and
     * removes the roots. Returns the transfer's surface observation, when {@code reference} asks
     * for one. As for a task leaving a fullscreen plane, only preparing, attaching and discarding
     * the window hold the frames: the observer keeps sampling during the cross-display transition,
     * and the prepared roots are no orphans to it.
     */
    DesktopTransitionSurfaceProbe.Result transfer(final int displayId,
            final int appTaskId, final int sourceDisplayId, final Rect window,
            final WindowFrameGeometry geometry, final int densityDpi,
            final DesktopTransitionSurfaceProbe.Reference reference)
            throws ReflectiveOperationException {
        if (sourceDisplayId == displayId) {
            throw new IllegalArgumentException("task is already on display " + displayId);
        }
        final Prepared prepared = prepare(displayId, appTaskId, window, geometry);
        final DesktopTransitionSurfaceProbe.Result observation;
        try {
            observation = TaskDisplayAreaLaunchCommand.moveExistingTaskIntoWindow(mService,
                    appTaskId, sourceDisplayId, displayId, prepared.content(),
                    prepared.parentToken(), prepared.root.token, reference, densityDpi);
        } catch (ReflectiveOperationException | RuntimeException error) {
            try {
                discard(prepared);
            } catch (ReflectiveOperationException | RuntimeException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
        attach(prepared);
        return observation;
    }

    /**
     * The roots and frame of a window, started hidden for an application that enters its content
     * root in the transition that shows the window. {@link #attach} then takes the window on, or
     * {@link #discard} removes them.
     */
    static final class Prepared {
        final int displayId;
        final int appTaskId;
        final FrameworkRootTaskApi.Root root;
        final FrameworkRootTaskApi.Root content;
        final int frameTaskId;
        final Rect window;
        final WindowFrameGeometry style;
        final WindowFrameGeometry geometry;

        private Prepared(final int displayId, final int appTaskId,
                final FrameworkRootTaskApi.Root root, final FrameworkRootTaskApi.Root content,
                final int frameTaskId, final Rect window, final WindowFrameGeometry style,
                final WindowFrameGeometry geometry) {
            this.displayId = displayId;
            this.appTaskId = appTaskId;
            this.root = root;
            this.content = content;
            this.frameTaskId = frameTaskId;
            this.window = new Rect(window);
            this.style = style;
            this.geometry = geometry;
        }

        /**
         * The root the application enters: the window's content root. The transition that moves
         * the application in raises it with its parents, which raises the whole window.
         */
        Object parentToken() {
            return content.token;
        }

        /** The application's bounds in the window. */
        Rect content() {
            return ShellWindowFrames.content(window, geometry);
        }
    }

    /**
     * Starts the roots and frame of a window at {@code window} hidden at the bottom of the default
     * task area, with {@code geometry}, or its title bar and border when null. A frame that the
     * application already left, as for a fullscreen plane, goes first.
     */
    synchronized Prepared prepare(final int displayId, final int appTaskId, final Rect window,
            final WindowFrameGeometry geometry) throws ReflectiveOperationException {
        if (mClosed) throw new IllegalStateException("window frames are closed");
        final WindowFrameGeometry style = mStyle;
        if (style == null) throw new IllegalStateException("Desktop does not frame windows");
        if (mFrames.containsKey(appTaskId) && !release(appTaskId)) {
            throw new IllegalStateException("window is framed: " + appTaskId);
        }
        final WindowFrameGeometry shown = geometry == null ? styled(style, window) : geometry;
        final Rect contentBounds = content(window, shown);
        final FrameworkRootTaskApi.Root root = FrameworkRootTaskApi.create(
                mService, displayId, FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW);
        FrameworkRootTaskApi.Root content = null;
        int frameTaskId = -1;
        try {
            final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
            // A new root is the empty bottom task of its area, behind the Desktop host, so
            // nothing here shows until the application enters it. The frame starts at the
            // window's bounds.
            final Object bounds = windowing.newTransaction();
            windowing.setBounds(bounds, root.token, window);
            ShellWindowTransitionExecutor.applyAtomic(mService, windowing.transactionClass(), bounds);
            frameTaskId = launchFrame(displayId, appTaskId, root, shown);
            final Object frameToken = HiddenTaskApi.requireTaskToken(mService, displayId, frameTaskId);
            // The content root enters the window root above the frame, at the content bounds.
            content = FrameworkRootTaskApi.create(
                    mService, displayId, FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW)
                    .nestedIn(root);
            final Object frame = windowing.newTransaction();
            windowing.setWindowingMode(frame, frameToken, WINDOWING_MODE_UNDEFINED);
            windowing.setBounds(frame, frameToken, window);
            windowing.setFocusable(frame, frameToken, false);
            windowing.reparent(frame, content.token, root.token, true);
            windowing.setBounds(frame, content.token, contentBounds);
            ShellWindowTransitionExecutor.applyAtomic(mService, windowing.transactionClass(), frame);
            if (!contains(root.childTaskIds(), content.taskId)) {
                throw new IllegalStateException("window content root did not enter its window root");
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            try {
                dismantle(displayId, root, content, frameTaskId, -1, window);
            } catch (ReflectiveOperationException | RuntimeException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
        mPreparedRoots.add(root.taskId);
        return new Prepared(displayId, appTaskId, root, content, frameTaskId, window, style, shown);
    }

    /**
     * Takes on a prepared window once its application entered the content root. Roots it did not
     * enter go, and attaching fails.
     */
    synchronized void attach(final Prepared prepared) throws ReflectiveOperationException {
        mPreparedRoots.remove(prepared.root.taskId);
        if (!mClosed && contains(prepared.content.childTaskIds(), prepared.appTaskId)) {
            mFrames.put(prepared.appTaskId, new Frame(prepared.displayId, prepared.appTaskId,
                    prepared.root, prepared.content, prepared.frameTaskId, prepared.window,
                    prepared.style, prepared.geometry));
            Log.i(TAG, "framed window task=" + prepared.appTaskId + " root=" + prepared.root.taskId
                    + " content=" + prepared.content.taskId + " frame=" + prepared.frameTaskId
                    + " bounds=" + prepared.window.toShortString());
            return;
        }
        discard(prepared);
        throw new IllegalStateException(mClosed ? "window frames are closed"
                : "window did not enter its frame: " + prepared.appTaskId);
    }

    /**
     * Removes prepared roots and their frame. An application inside returns to the default task
     * area as a freeform window at the window's bounds; one elsewhere is left alone.
     */
    synchronized void discard(final Prepared prepared) throws ReflectiveOperationException {
        mPreparedRoots.remove(prepared.root.taskId);
        final boolean inside = contains(prepared.root.leafTaskIds(mService), prepared.appTaskId);
        dismantle(prepared.displayId, prepared.root, prepared.content, prepared.frameTaskId,
                inside ? prepared.appTaskId : -1, prepared.window);
    }

    /**
     * Moves or resizes a framed window with {@code geometry}, such as none for a maximized window
     * whose controls the title strip carries, or with its own title bar and border when null.
     * False when it has no frame.
     */
    synchronized boolean place(final int displayId, final int appTaskId, final Rect window,
            final WindowFrameGeometry geometry) throws ReflectiveOperationException {
        final Frame frame = mFrames.get(appTaskId);
        if (frame == null || frame.displayId != displayId) return false;
        place(frame, window, geometry == null ? styled(frame.style, window) : geometry);
        return true;
    }

    /** A framed window's move that a caller's transaction carries; see {@link #addPlacement}. */
    static final class Placement {
        private final Frame frame;
        private final Rect window;
        private final WindowFrameGeometry geometry;

        private Placement(final Frame frame, final Rect window, final WindowFrameGeometry geometry) {
            this.frame = frame;
            this.window = new Rect(window);
            this.geometry = geometry;
        }
    }

    /**
     * Adds the move of a framed window to {@code window} to {@code transaction}, which moves its
     * root, frame and application together; null when it has no frame. The window takes its
     * frame's own title bar and border; with {@code keepUnmoved}, a window that stays where it is
     * keeps its frame instead, such as a maximized window without a title bar. {@link #placed}
     * records the placement once the transaction commits.
     */
    synchronized Placement addPlacement(final int displayId, final int appTaskId, final Rect window,
            final boolean keepUnmoved, final FrameworkWindowingApi windowing,
            final Object transaction) throws ReflectiveOperationException {
        final Frame frame = mFrames.get(appTaskId);
        if (frame == null || frame.displayId != displayId) return null;
        final WindowFrameGeometry geometry = keepUnmoved && window.equals(frame.window)
                ? frame.geometry : styled(frame.style, window);
        addBounds(frame, window, geometry, windowing, transaction);
        return new Placement(frame, window, geometry);
    }

    /** Records placements whose transaction committed; a frame that went meanwhile stays gone. */
    synchronized void placed(final List<Placement> placements) {
        for (final Placement placement : placements) {
            final Frame frame = placement.frame;
            if (mFrames.get(frame.appTaskId) != frame) continue;
            frame.window = new Rect(placement.window);
            frame.geometry = placement.geometry;
        }
    }

    /**
     * The frame of a window with {@code style} at {@code window}: a window that fills the work
     * area is maximized and keeps its title bar without the border that would resize it.
     */
    private WindowFrameGeometry styled(final WindowFrameGeometry style, final Rect window) {
        return window != null && window.equals(mWorkArea)
                ? new WindowFrameGeometry(style.title(), 0) : style;
    }

    /** The window bounds of a framed window, or null when it has no frame. */
    synchronized Rect windowBounds(final int appTaskId) {
        final Frame frame = mFrames.get(appTaskId);
        return frame == null ? null : new Rect(frame.window);
    }

    /**
     * Returns a framed window to the default task area as a freeform window at its window bounds,
     * and removes its frame and root. False when it has no frame.
     */
    synchronized boolean unframe(final int appTaskId) throws ReflectiveOperationException {
        final Frame frame = mFrames.remove(appTaskId);
        if (frame == null) return false;
        dismantle(frame.displayId, frame.root, frame.content, frame.frameTaskId, appTaskId,
                frame.window);
        Log.i(TAG, "unframed window task=" + appTaskId + " root=" + frame.root.taskId);
        return true;
    }

    /**
     * Lets go of a framed window whose application left its root for another owner, such as a
     * fullscreen plane: its frame and root go, and the application stays where it is. False when
     * it has no frame or its application is still in the root.
     */
    synchronized boolean release(final int appTaskId) throws ReflectiveOperationException {
        final Frame frame = mFrames.get(appTaskId);
        if (frame == null || contains(frame.root.leafTaskIds(mService), appTaskId)) return false;
        mFrames.remove(appTaskId);
        dismantle(frame.displayId, frame.root, frame.content, frame.frameTaskId, appTaskId,
                frame.window);
        Log.i(TAG, "released window frame task=" + appTaskId + " root=" + frame.root.taskId);
        return true;
    }

    /** Returns every framed window of a display to freeform, as its session ends. */
    synchronized void releaseDisplay(final int displayId) {
        for (final Frame frame : new ArrayList<>(mFrames.values())) {
            if (frame.displayId != displayId) continue;
            try {
                unframe(frame.appTaskId);
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "could not unframe window task=" + frame.appTaskId, error);
                mListener.onError("could not unframe window " + frame.appTaskId + ": " + error);
            }
        }
    }

    /**
     * A window root of a display that no frame here records: its frame, its content root or -1,
     * and the application that the frame was started for while the content root still holds it,
     * or -1.
     */
    record Orphan(int rootTaskId, int frameTaskId, int contentTaskId, int appTaskId) { }

    /**
     * The window that a root holds, from its leaf tasks, the content root among its children or
     * -1, and the applications that frames among the leaves were started for: a frame with its
     * application in the content root, or a frame left without it. An empty content root is a
     * leaf of its own. Null for any other root, such as one with other tasks or with an
     * application outside a content root, which is no window root of MagicDesk's.
     */
    static Orphan orphan(final int rootTaskId, final int[] leaves, final int contentTaskId,
            final Map<Integer, Integer> framed) {
        if (leaves == null || contains(leaves, rootTaskId)) return null;
        final boolean emptyContent = contains(leaves, contentTaskId);
        final int count = leaves.length - (emptyContent ? 1 : 0);
        if (count == 0 || count > 2) return null;
        int frameTaskId = -1;
        int other = -1;
        for (final int leaf : leaves) {
            if (leaf == contentTaskId) continue;
            if (!framed.containsKey(leaf)) {
                other = leaf;
            } else if (frameTaskId >= 0) {
                return null;
            } else {
                frameTaskId = leaf;
            }
        }
        if (frameTaskId < 0) return null;
        if (count == 1) return new Orphan(rootTaskId, frameTaskId, contentTaskId, -1);
        // The application sits in the content root, which is then no leaf of its own.
        if (contentTaskId < 0 || emptyContent || other != framed.get(frameTaskId)) return null;
        return new Orphan(rootTaskId, frameTaskId, contentTaskId, other);
    }

    /**
     * Takes on the window roots of a display that no frame here records, as a privileged service
     * that ended leaves them; Android keeps a root whose organizer never registered. A root of
     * the default task area that holds a frame and, in its content root, the application the
     * frame was started for is a framed window again, at the root's bounds and with the frame it
     * has; a window with a title bar takes Desktop's own as {@link #configure} gives framed
     * windows. While Desktop does not frame windows, or where the application does not sit in its
     * frame, the window returns to freeform, as at a session's end. A root left without its
     * application goes. Returns the applications of the windows taken on or returned to freeform.
     */
    synchronized int[] adopt(final int displayId) throws ReflectiveOperationException {
        if (mClosed) return new int[0];
        final Map<Integer, Object> tasks = new HashMap<>();
        final Map<Integer, Integer> framed = new HashMap<>();
        // Every task, so minimized windows are taken on too.
        for (final Object task : HiddenTaskApi.getTasks(mService, displayId, Integer.MAX_VALUE)) {
            final int taskId = HiddenTaskApi.getTaskId(task);
            tasks.put(taskId, task);
            final Intent intent = HiddenTaskApi.getTaskBaseIntent(task);
            final int appTaskId = intent == null || intent.getComponent() == null
                    || !WindowFrameActivity.isFrameComponentName(
                            intent.getComponent().flattenToString())
                    ? -1 : WindowFrameActivity.framedTaskId(intent.getDataString(), displayId);
            if (appTaskId >= 0) framed.put(taskId, appTaskId);
        }
        if (framed.isEmpty()) return new int[0];
        final List<Integer> windows = new ArrayList<>();
        for (final Object info : HiddenTaskApi.getRootTaskInfos(mService, displayId)) {
            final int rootTaskId = HiddenTaskApi.getTaskId(info);
            final int[] leaves = HiddenTaskApi.getRootTaskChildTaskIds(info);
            if (mPreparedRoots.contains(rootTaskId) || isInfrastructure(rootTaskId)
                    || HiddenTaskApi.getTaskWindowingMode(info)
                            != FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW
                    || HiddenTaskApi.getTaskDisplayAreaFeatureId(info)
                            != TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId()
                    || !holdsFrame(leaves, framed)) {
                continue;
            }
            try {
                final FrameworkRootTaskApi.Root root =
                        FrameworkRootTaskApi.existing(mService, displayId, rootTaskId);
                if (root == null) continue;
                final List<FrameworkRootTaskApi.Root> nested = root.nestedRoots();
                if (nested.size() > 1) continue;
                final FrameworkRootTaskApi.Root content = nested.isEmpty() ? null : nested.get(0);
                final Orphan orphan = orphan(rootTaskId, leaves,
                        content == null ? -1 : content.taskId, framed);
                if (orphan == null) continue;
                if (adoptOrphan(displayId, orphan, root, content, HiddenTaskApi.readBounds(info),
                        orphan.appTaskId() < 0 ? null : tasks.get(orphan.appTaskId()))) {
                    windows.add(orphan.appTaskId());
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "could not take on window root " + rootTaskId, error);
                mListener.onError("could not take on window root " + rootTaskId + ": " + error);
            }
        }
        return windows.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Whether a root's leaves hold a frame, which only a window root of MagicDesk's does. */
    private static boolean holdsFrame(final int[] leaves, final Map<Integer, Integer> framed) {
        if (leaves == null) return false;
        for (final int leaf : leaves) {
            if (framed.containsKey(leaf)) return true;
        }
        return false;
    }

    /**
     * Takes on one orphan root, or dismantles it: true when its application is a window of the
     * display again, framed or freeform.
     */
    private boolean adoptOrphan(final int displayId, final Orphan orphan,
            final FrameworkRootTaskApi.Root root, final FrameworkRootTaskApi.Root content,
            final Rect window, final Object app) throws ReflectiveOperationException {
        if (orphan.appTaskId() < 0) {
            dismantle(displayId, root, content, orphan.frameTaskId(), -1, window);
            Log.i(TAG, "removed window root " + orphan.rootTaskId() + " left with frame "
                    + orphan.frameTaskId());
            return false;
        }
        // An application without a running activity stays where it is, as do its roots.
        if (app == null) return false;
        if (window == null || window.isEmpty()) {
            throw new IllegalStateException("window root has no bounds: " + orphan.rootTaskId());
        }
        final WindowFrameGeometry geometry = frameBetween(window, HiddenTaskApi.readBounds(app));
        if (mStyle == null || geometry == null) {
            dismantle(displayId, root, content, orphan.frameTaskId(), orphan.appTaskId(), window);
            Log.i(TAG, "returned window task=" + orphan.appTaskId() + " of root "
                    + orphan.rootTaskId() + " to freeform");
            return true;
        }
        final Frame frame = new Frame(displayId, orphan.appTaskId(), root, content,
                orphan.frameTaskId(), window, mStyle, geometry);
        mFrames.put(orphan.appTaskId(), frame);
        Log.i(TAG, "took on window task=" + orphan.appTaskId() + " root=" + orphan.rootTaskId()
                + " content=" + orphan.contentTaskId() + " frame=" + orphan.frameTaskId()
                + " bounds=" + window.toShortString());
        final WindowFrameGeometry styled = styled(mStyle, window);
        if (!geometry.equals(WindowFrameGeometry.NONE) && !geometry.equals(styled)) {
            try {
                place(frame, window, styled);
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "could not restyle window frame task=" + frame.appTaskId, error);
                mListener.onError("could not restyle window frame " + frame.appTaskId + ": " + error);
            }
        }
        return true;
    }

    /** The frame of a window at {@code window} around its application at {@code content}, or null. */
    private static WindowFrameGeometry frameBetween(final Rect window, final Rect content) {
        return content == null ? null : WindowFrameGeometry.between(
                new ShellBounds(window.left, window.top, window.right, window.bottom),
                new ShellBounds(content.left, content.top, content.right, content.bottom));
    }

    /**
     * Notices framed windows whose application or frame left the root in a task sample of a
     * display, and repairs them away from the sampling thread.
     */
    void observe(final int displayId, final List<FrameworkTaskSnapshot> tasks) {
        final List<Integer> suspects = new ArrayList<>();
        synchronized (this) {
            if (mClosed || tasks == null) return;
            for (final Frame frame : mFrames.values()) {
                if (frame.displayId != displayId || mPendingRepairs.contains(frame.appTaskId)) continue;
                if (!heldBy(tasks, frame.appTaskId, frame.root.taskId)
                        || !heldBy(tasks, frame.frameTaskId, frame.root.taskId)) {
                    mPendingRepairs.add(frame.appTaskId);
                    suspects.add(frame.appTaskId);
                }
            }
        }
        for (final Integer appTaskId : suspects) {
            try {
                mRepairs.execute(() -> repair(appTaskId));
            } catch (RejectedExecutionException closed) {
                return;
            }
        }
    }

    @Override public void close() {
        synchronized (this) {
            if (mClosed) return;
            mClosed = true;
            for (final Frame frame : new ArrayList<>(mFrames.values())) {
                try {
                    unframe(frame.appTaskId);
                } catch (ReflectiveOperationException | RuntimeException error) {
                    Log.w(TAG, "could not unframe window task=" + frame.appTaskId, error);
                }
            }
            mPendingRepairs.clear();
            mPreparedRoots.clear();
        }
        mRepairs.shutdownNow();
    }

    private void repair(final int appTaskId) {
        synchronized (this) {
            mPendingRepairs.remove(appTaskId);
            final Frame frame = mFrames.get(appTaskId);
            if (mClosed || frame == null) return;
            try {
                final int[] leaves = frame.root.leafTaskIds(mService);
                final boolean application = contains(leaves, appTaskId);
                final boolean framed = contains(leaves, frame.frameTaskId);
                // A sample taken before the window entered its frame is stale.
                if (application && framed) return;
                if (!application && framed && isBehindHome(frame.displayId, appTaskId)) {
                    try {
                        minimizeMovedToBack(frame);
                        Log.i(TAG, "minimized window task=" + appTaskId + " root="
                                + frame.root.taskId + " that moved itself to the back");
                        return;
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        Log.w(TAG, "could not minimize window task=" + appTaskId, error);
                    }
                }
                if (application && canRelaunchFrame(frame)) {
                    final int ended = frame.frameTaskId;
                    try {
                        relaunchFrame(frame);
                        Log.i(TAG, "replaced window frame task=" + appTaskId + " root="
                                + frame.root.taskId + " frame=" + ended + "->" + frame.frameTaskId);
                        return;
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        Log.w(TAG, "could not replace window frame task=" + appTaskId, error);
                    }
                }
                mFrames.remove(appTaskId);
                dismantle(frame.displayId, frame.root, frame.content, frame.frameTaskId, appTaskId,
                        frame.window);
                Log.i(TAG, "removed window frame task=" + appTaskId + " root=" + frame.root.taskId
                        + " application=" + application + " frame=" + framed);
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "could not repair window frame task=" + appTaskId, error);
                mListener.onError("could not repair window frame " + appTaskId + ": " + error);
            }
        }
    }

    /**
     * Minimizes a window whose application moved itself behind HOME, out of its roots: the
     * application returns to its content root at its content bounds, and the window root, with
     * its frame, goes behind HOME, where Desktop minimizes windows. Focus already left the window.
     */
    private void minimizeMovedToBack(final Frame frame) throws ReflectiveOperationException {
        final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
        final Object appToken = HiddenTaskApi.requireTaskToken(
                mService, frame.displayId, frame.appTaskId);
        // The application's own TO_BACK transition is ready once another root of the display
        // can take its focus. The window root keeps the task area's focus preference with only
        // its non-focusable frame left, so Android would wait out the transition's timeout and
        // hold every later transition, this one included. Moving the root behind HOME at once,
        // outside a transition, passes that focus on; the transition below then returns the
        // application to its frame and gives the root's surface its place.
        final Object release = windowing.newTransaction();
        windowing.reorder(release, frame.root.token, false);
        ShellWindowTransitionExecutor.applyAtomic(mService, windowing.transactionClass(), release);
        final Object transaction = windowing.newTransaction();
        windowing.reparent(transaction, appToken, frame.content.token, true);
        windowing.setWindowingMode(transaction, appToken,
                FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW);
        windowing.setBounds(transaction, appToken, content(frame.window, frame.geometry));
        windowing.reorder(transaction, frame.root.token, false);
        submit(frame.displayId, windowing, transaction,
                ShellWindowTransitionExecutor.SystemTransition.CHANGE, "minimize-moved-to-back");
        if (!contains(frame.root.leafTaskIds(mService), frame.appTaskId)) {
            throw new IllegalStateException("window did not return to its frame: "
                    + frame.appTaskId);
        }
    }

    /**
     * Whether a window whose frame ended can get a new one: not after frames that keep ending as
     * they start, and not behind HOME where Android cannot exempt the frame from recents
     * trimming, which would trim it again when the next task starts.
     */
    private boolean canRelaunchFrame(final Frame frame) throws ReflectiveOperationException {
        if (SystemClock.elapsedRealtime() - frame.startedAt >= STABLE_FRAME_MILLIS) {
            frame.relaunches = 0;
        }
        return frame.relaunches < FRAME_RELAUNCHES
                && (FrameworkRuntime.current().windowing().supportsRecentsTrimExemption()
                        || !isBehindHome(frame.displayId, frame.root.taskId));
    }

    /**
     * Gives a window whose frame ended a new frame at the bottom of its root, which stays where
     * it is. Started straight into a shown root, a frame waits out WM's transition timeout, so it
     * starts hidden in a staging root of its own, as a new window's frame does, and moves over in
     * one transition; the empty staging root goes.
     */
    private void relaunchFrame(final Frame frame) throws ReflectiveOperationException {
        frame.relaunches++;
        final FrameworkRootTaskApi.Root staging = FrameworkRootTaskApi.create(
                mService, frame.displayId, FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW);
        int frameTaskId = -1;
        try {
            final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
            final Object bounds = windowing.newTransaction();
            windowing.setBounds(bounds, staging.token, frame.window);
            ShellWindowTransitionExecutor.applyAtomic(mService, windowing.transactionClass(), bounds);
            frameTaskId = launchFrame(frame.displayId, frame.appTaskId, staging, frame.geometry);
            final Object frameToken = HiddenTaskApi.requireTaskToken(
                    mService, frame.displayId, frameTaskId);
            final Object transaction = windowing.newTransaction();
            windowing.setWindowingMode(transaction, frameToken, WINDOWING_MODE_UNDEFINED);
            windowing.setBounds(transaction, frameToken, frame.window);
            windowing.setFocusable(transaction, frameToken, false);
            windowing.reparent(transaction, frameToken, frame.root.token, false);
            submit(frame.displayId, windowing, transaction,
                    ShellWindowTransitionExecutor.SystemTransition.CHANGE, "replace-window-frame");
            if (!contains(frame.root.leafTaskIds(mService), frameTaskId)) {
                throw new IllegalStateException("window frame did not enter its root: "
                        + frame.appTaskId);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            try {
                // A frame that entered the root before its transition failed goes with the root.
                if (frameTaskId >= 0 && contains(frame.root.leafTaskIds(mService), frameTaskId)) {
                    frame.frameTaskId = frameTaskId;
                }
                dismantle(frame.displayId, staging, null, frameTaskId, frame.appTaskId, frame.window);
            } catch (ReflectiveOperationException | RuntimeException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
        frame.frameTaskId = frameTaskId;
        frame.startedAt = SystemClock.elapsedRealtime();
        try {
            dismantle(frame.displayId, staging, null, -1, frame.appTaskId, frame.window);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not delete staging root " + staging.taskId, error);
            mListener.onError("could not delete window frame staging root " + staging.taskId
                    + ": " + error);
        }
    }

    /**
     * Whether a root is behind the HOME root of its task area, where minimized windows are and
     * where Android trims tasks excluded from recents.
     */
    private boolean isBehindHome(final int displayId, final int rootTaskId)
            throws ReflectiveOperationException {
        final List<FrameworkTaskSnapshotSource.RootEntry> entries =
                FrameworkTaskSnapshotSource.readRoots(mService, displayId);
        final List<RootOrder> roots = new ArrayList<>(entries.size());
        for (final FrameworkTaskSnapshotSource.RootEntry entry : entries) {
            roots.add(new RootOrder(entry.taskId(), entry.areaId(),
                    HiddenTaskApi.getTaskActivityType(entry.task())
                            == FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME));
        }
        return behindHome(roots, rootTaskId);
    }

    /** A root in top-to-bottom order: its task area, and whether it is a HOME root. */
    record RootOrder(int taskId, int areaId, boolean home) { }

    /** {@link #isBehindHome(int, int)} in a root order from top to bottom. */
    static boolean behindHome(final List<RootOrder> roots, final int rootTaskId) {
        int area = 0;
        boolean found = false;
        for (final RootOrder root : roots) {
            if (root.taskId() == rootTaskId) {
                area = root.areaId();
                found = true;
                break;
            }
        }
        if (!found) return false;
        for (final RootOrder root : roots) {
            if (root.taskId() == rootTaskId) return false;
            if (root.areaId() == area && root.home()) return true;
        }
        return false;
    }

    private void place(final Frame frame, final Rect window, final WindowFrameGeometry geometry)
            throws ReflectiveOperationException {
        final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
        final Object transaction = windowing.newTransaction();
        addBounds(frame, window, geometry, windowing, transaction);
        submit(frame.displayId, windowing, transaction,
                ShellWindowTransitionExecutor.SystemTransition.CHANGE, "place-framed-window");
        frame.window = new Rect(window);
        frame.geometry = geometry;
    }

    /**
     * Moves a framed window's root and frame to {@code window}, and its content root and
     * application inside.
     */
    private void addBounds(final Frame frame, final Rect window, final WindowFrameGeometry geometry,
            final FrameworkWindowingApi windowing, final Object transaction)
            throws ReflectiveOperationException {
        final Rect content = content(window, geometry);
        windowing.setBounds(transaction, frame.root.token, window);
        windowing.setBounds(transaction,
                HiddenTaskApi.requireTaskToken(mService, frame.displayId, frame.frameTaskId), window);
        windowing.setBounds(transaction, frame.content.token, content);
        windowing.setBounds(transaction,
                HiddenTaskApi.requireTaskToken(mService, frame.displayId, frame.appTaskId), content);
    }

    /**
     * Returns an application still inside {@code root} to the default task area as a freeform
     * window at {@code window}, removes the frame task, and deletes the content root, when there
     * is one, and the root once each is empty. A window behind HOME, such as a minimized one,
     * stays behind it, as does an application that Android moved behind HOME out of its root; it
     * becomes a freeform window there too. A root without a window, {@code appTaskId} -1, only
     * loses its frame.
     */
    private void dismantle(final int displayId, final FrameworkRootTaskApi.Root root,
            final FrameworkRootTaskApi.Root content, final int frameTaskId, final int appTaskId,
            final Rect window) throws ReflectiveOperationException {
        final int[] leaves = root.leafTaskIds(mService);
        final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
        final Object transaction = windowing.newTransaction();
        boolean changed = false;
        final boolean inside = contains(leaves, appTaskId);
        if (inside || appTaskId >= 0 && isBehindHome(displayId, appTaskId)) {
            final Object app = HiddenTaskApi.findTask(mService, displayId, appTaskId);
            if (app != null) {
                final Object appToken = HiddenTaskApi.getTaskToken(app);
                if (inside) {
                    windowing.reparent(transaction, appToken, null,
                            !isBehindHome(displayId, root.taskId));
                }
                windowing.setWindowingMode(transaction, appToken, WINDOWING_MODE_FREEFORM);
                windowing.setBounds(transaction, appToken, window);
                // Android's caption returns with freeform; the application reserves it again.
                TaskCaptionInsetsCommand.addCaptionInsetOperation(transaction, appToken, false);
                changed = true;
            }
        }
        if (frameTaskId >= 0 && contains(leaves, frameTaskId)) {
            final Object frame = HiddenTaskApi.findTask(mService, displayId, frameTaskId);
            if (frame != null) {
                windowing.removeTask(transaction, HiddenTaskApi.getTaskToken(frame));
                changed = true;
            }
        }
        if (changed) {
            submit(displayId, windowing, transaction,
                    ShellWindowTransitionExecutor.SystemTransition.CHANGE, "unframe-desktop-window");
        }
        // Android deletes only an empty root: the content root goes before the root holding it.
        if (content != null) delete(content);
        delete(root);
    }

    /** Deletes a root once it is empty. */
    private void delete(final FrameworkRootTaskApi.Root root) throws ReflectiveOperationException {
        final boolean empty = BoundedStateAwaiter.awaitFramework(
                BoundedStateAwaiter.Reason.TASK_REMOVAL, TIMEOUT_MILLIS, INTERVAL_MILLIS,
                () -> root.isEmpty(mService), value -> value);
        if (!empty) throw new IllegalStateException("window root did not empty: " + root.taskId);
        if (!root.close(mService)) throw new IllegalStateException("window root was not deleted: " + root.taskId);
    }

    private int launchFrame(final int displayId, final int appTaskId,
            final FrameworkRootTaskApi.Root root, final WindowFrameGeometry geometry)
            throws ReflectiveOperationException {
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(displayId);
        FrameworkActivityLaunchApi.setRootTask(options, root.token);
        // The frame starts inside its hidden root; the framing transition raises both.
        FrameworkActivityLaunchApi.avoidMoveToFront(options);
        final int result = FrameworkActivityLaunchApi.startActivity(mService,
                WindowFrameActivity.createIntent(displayId, appTaskId, geometry), options);
        if (result < 0) throw new IllegalStateException("window frame launch returned " + result);
        final int[] leaves = BoundedStateAwaiter.awaitFramework(
                BoundedStateAwaiter.Reason.TASK_APPEARANCE, TIMEOUT_MILLIS, INTERVAL_MILLIS,
                () -> root.leafTaskIds(mService), ids -> childOf(ids, root.taskId, appTaskId) >= 0);
        final int frameTaskId = childOf(leaves, root.taskId, appTaskId);
        if (frameTaskId < 0) throw new IllegalStateException("window frame did not start");
        exemptFromRecentsTrimming(displayId, frameTaskId);
        return frameTaskId;
    }

    /**
     * Keeps a frame task, which is excluded from recents, from recents trimming: Android trims
     * such a task behind HOME at its next idle, so a minimized window would lose its frame. Applied
     * at once, while the new frame is still hidden; Android before 15 QPR1 cannot exempt it.
     */
    private void exemptFromRecentsTrimming(final int displayId, final int frameTaskId)
            throws ReflectiveOperationException {
        final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
        if (!windowing.supportsRecentsTrimExemption()) return;
        final Object transaction = windowing.newTransaction();
        windowing.setTaskTrimmableFromRecents(transaction,
                HiddenTaskApi.requireTaskToken(mService, displayId, frameTaskId), false);
        ShellWindowTransitionExecutor.applyAtomic(mService, windowing.transactionClass(), transaction);
    }

    private boolean isDefaultAreaRoot(final int displayId, final int taskId)
            throws ReflectiveOperationException {
        for (final Object root : HiddenTaskApi.getRootTaskInfos(mService, displayId)) {
            if (HiddenTaskApi.getTaskId(root) == taskId) {
                return HiddenTaskApi.getTaskDisplayAreaFeatureId(root)
                        == TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId();
            }
        }
        return false;
    }

    private static void submit(final int displayId, final FrameworkWindowingApi windowing,
            final Object transaction, final ShellWindowTransitionExecutor.SystemTransition transition,
            final String reason) throws ReflectiveOperationException {
        // Task surfaces belong to WMShell; only its adopted transition moves them with their input.
        ShellWindowTransitionExecutor.startForShellAdoption(displayId, transition,
                windowing.transactionClass(), transaction, reason);
        // EVENT_WAIT: WM transition and input commit; a timeout throws and fails the operation.
        FrameworkWindowCommitBarrier.awaitSystemTransitions();
    }

    /** The application's bounds in a window at {@code window} with {@code geometry}. */
    static Rect content(final Rect window, final WindowFrameGeometry geometry) {
        if (window == null || window.isEmpty() || geometry == null) {
            throw new IllegalArgumentException("invalid window frame");
        }
        final ShellBounds content = geometry.content(
                new ShellBounds(window.left, window.top, window.right, window.bottom));
        if (content == null) throw new IllegalArgumentException("window frame leaves no content");
        return new Rect(content.left(), content.top(), content.right(), content.bottom());
    }

    private static boolean heldBy(final List<FrameworkTaskSnapshot> tasks, final int taskId,
            final int rootTaskId) {
        for (final FrameworkTaskSnapshot task : tasks) {
            if (task != null && task.taskId == taskId) return task.rootTaskId == rootTaskId;
        }
        return false;
    }

    /** The leaf of a root that is neither the root nor its application: its frame. */
    private static int childOf(final int[] leaves, final int rootTaskId, final int appTaskId) {
        if (leaves == null) return -1;
        for (final int leaf : leaves) {
            if (leaf != rootTaskId && leaf != appTaskId) return leaf;
        }
        return -1;
    }

    private static boolean contains(final int[] values, final int value) {
        if (values == null || value < 0) return false;
        for (final int candidate : values) {
            if (candidate == value) return true;
        }
        return false;
    }
}
