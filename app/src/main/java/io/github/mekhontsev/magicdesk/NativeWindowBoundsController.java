package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.view.Display;

import java.util.List;

final class NativeWindowBoundsController {
    interface RuntimeState {
        int displayId();
        Context windowContext();
        DesktopViewport viewport();
        Rect workAreaBounds();
        void scheduleRefresh();
        /** Runs {@code started} when the queued placement reaches the front, before it plans. */
        void placeWindow(int taskId, Rect bounds, boolean preserveRestore, Runnable started,
                TaskRepository.ActionCallback callback);
    }

    private static final int TASKBAR_RESERVE_DP = 64;

    private final Context mApplicationContext;
    private final DesktopTaskRuntimeRegistry mTaskStates;
    private final RuntimeState mRuntimeState;

    NativeWindowBoundsController(
            final Context context,
            final DesktopTaskRuntimeRegistry taskStates,
            final RuntimeState runtimeState) {
        mApplicationContext = context.getApplicationContext();
        mTaskStates = taskStates;
        mRuntimeState = runtimeState;
    }

    void reset() {
        mTaskStates.clearNativeBoundsState();
    }

    void clearForFullscreen(final int taskId) {
        final DesktopTaskRuntimeState state = mTaskStates.find(taskId);
        if (state != null) {
            state.clearNativeBoundsState();
        }
    }

    void rememberRestoreBounds(final TaskRepository.TaskEntry task) {
        rememberRestoreBounds(task.taskId, task.bounds);
    }

    /** Records where a window returns from the arrangement replacing {@code bounds}. */
    void rememberRestoreBounds(final int taskId, final Rect bounds) {
        rememberRestoreBounds(mTaskStates.state(taskId), bounds,
                getNativeCaptionSnapArea(), getTaskbarMaximizedBounds());
    }

    Rect getSnappedBounds(final boolean left, final int row) {
        return snappedBounds(getTaskbarMaximizedBounds(), left, row);
    }

    static Rect snappedBounds(final Rect workArea, final boolean left, final int row) {
        if (row < -1 || row > 1) throw new IllegalArgumentException("invalid snap row");
        final int middleX = workArea.left + (workArea.right - workArea.left) / 2;
        final int middleY = workArea.top + (workArea.bottom - workArea.top) / 2;
        return rect(left ? workArea.left : middleX,
                row > 0 ? middleY : workArea.top,
                left ? middleX : workArea.right,
                row < 0 ? middleY : workArea.bottom);
    }

    boolean isNativeCaptionSnapOutsideWorkArea(final Rect bounds) {
        return correctNativeCaptionSnapBounds(
                bounds,
                getNativeCaptionSnapArea(),
                getTaskbarMaximizedBounds()) != null;
    }

    Rect getFullscreenBounds() {
        final DesktopViewport viewport = mRuntimeState.viewport();
        if (viewport != null) {
            return viewport.displayBounds();
        }
        final int displayId = mRuntimeState.displayId();
        final DisplayManager displayManager =
                mApplicationContext.getSystemService(DisplayManager.class);
        final Display display = displayManager == null
                ? null : displayManager.getDisplay(displayId);
        if (display != null) {
            final Point size = new Point();
            getRealSize(display, size);
            if (size.x > 0 && size.y > 0) {
                return new Rect(0, 0, size.x, size.y);
            }
        }
        final Context windowContext = mRuntimeState.windowContext();
        return new Rect(
                0,
                0,
                windowContext.getResources().getDisplayMetrics().widthPixels,
                windowContext.getResources().getDisplayMetrics().heightPixels);
    }

    Rect getTaskbarMaximizedBounds() {
        final Rect workArea = getShellWorkArea();
        if (workArea != null) {
            return workArea;
        }
        final Rect bounds = getFullscreenBounds();
        bounds.bottom = Math.max(
                1,
                bounds.bottom - dp(
                        mRuntimeState.windowContext(), TASKBAR_RESERVE_DP));
        return bounds;
    }

    /**
     * The work area the Desktop shell reports, or null while none does, such as while its
     * Activity is recreated; the estimate used meanwhile must not move windows.
     */
    Rect shellWorkArea() {
        return getShellWorkArea();
    }

    private Rect getShellWorkArea() {
        final Rect workArea = mRuntimeState.workAreaBounds();
        return workArea == null || workArea.isEmpty() ? null : new Rect(workArea);
    }

    void requestBounds(
            final TaskRepository.TaskEntry task,
            final Rect targetBounds,
            final boolean preservesRestoreBounds) {
        requestBounds(task, targetBounds, preservesRestoreBounds, null);
    }

    void requestBounds(
            final TaskRepository.TaskEntry task,
            final Rect targetBounds,
            final boolean preservesRestoreBounds,
            final TaskRepository.ActionCallback callback) {
        final Runnable started = mTaskStates.state(task.taskId).queuePlacement();
        mRuntimeState.placeWindow(task.taskId, targetBounds, preservesRestoreBounds, started, result -> {
            // A placement cancelled before it ran no longer hides observations.
            started.run();
            if (callback != null) callback.onComplete(result);
        });
    }

    void reconcile(final List<TaskRepository.TaskEntry> tasks) {
        if (mRuntimeState.windowContext() == null) {
            return;
        }
        final int displayId = mRuntimeState.displayId();
        final Rect nativeCaptionSnapArea = getNativeCaptionSnapArea();
        final Rect maximizedBounds = getTaskbarMaximizedBounds();
        final Rect shellWorkArea = getShellWorkArea();
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task == null) {
                continue;
            }
            if (task.displayId != displayId
                    || !DesktopManagedTaskPolicy
                            .isControllableApplicationTask(task)
                    || !task.isBoundedFreeform()) {
                final DesktopTaskRuntimeState state = mTaskStates.find(task.taskId);
                if (state != null) {
                    state.clearBoundsObservation();
                    if (shellWorkArea != null && task.displayId == displayId
                            && task.isCaptionlessWindow()) {
                        // A captionless window follows the work area by changing presentation.
                        // When it returns to freeform, compare with this work area, not an older one.
                        state.observeWorkAreaPlacement(displayId, task.bounds, shellWorkArea);
                    }
                }
                continue;
            }
            final DesktopTaskRuntimeState state =
                    mTaskStates.state(task.taskId);
            if (state.layoutOwnership().isOwned()) {
                state.clearBoundsObservation();
                continue;
            }
            if (state.isFullscreenTransition()
                    || state.fullscreenRestoreBounds() != null) {
                state.clearNativeBoundsState();
                continue;
            }
            if (!task.visible || task.hasCrossPackageTopActivity()) {
                state.clearBoundsObservation();
                continue;
            }
            if (state.hasQueuedPlacement()) {
                // A placement waits behind other workspace operations. A snapshot
                // read before it started still shows the geometry its restore
                // history was taken from; that is not a new move or resize.
                continue;
            }

            final DesktopTaskRuntimeState.BoundsTransition transition =
                    state.boundsTransition();
            if (transition != null) {
                if (!task.bounds.equals(transition.targetBounds())) {
                    continue;
                }
                state.clearBoundsTransition(transition);
                if (!transition.preservesRestoreBounds) {
                    state.clearWindowRestoreBounds();
                }
            }

            final DesktopTaskRuntimeState.BoundsObservation previous =
                    state.observeBounds(displayId, task.bounds,
                            nativeCaptionSnapArea, maximizedBounds);
            final DesktopTaskRuntimeState.WorkAreaPlacement placement = shellWorkArea == null
                    ? null : state.observeWorkAreaPlacement(displayId, task.bounds, shellWorkArea);
            final Rect correctedSnapBounds =
                    correctNativeCaptionSnapBounds(
                            task.bounds,
                            nativeCaptionSnapArea,
                            maximizedBounds);
            if (correctedSnapBounds != null) {
                // Consume geometry changes once, including samples queued before
                // a resize completion. Command completion is not an observation.
                if (previous != null && previous.matches(displayId, task.bounds,
                        nativeCaptionSnapArea, maximizedBounds)) {
                    continue;
                }
                final Rect restore = state.windowRestoreBounds();
                if (restore != null && task.bounds.equals(nativeCaptionSnapArea)
                        && previous != null && previous.confirms(displayId,
                                maximizedBounds, nativeCaptionSnapArea, maximizedBounds)) {
                    // Native captions compare against Android's stable area, not
                    // our work area. Only a confirmed full maximize can toggle;
                    // half snaps and changes of work area remain ordinary resizes.
                    requestBounds(task, restore, false);
                    continue;
                }
                // Some native caption menus divide Android's stable area and
                // ignore the MagicDesk taskbar. Preserve Android's horizontal
                // result, including application minimum width, and reserve
                // only the taskbar-owned vertical area.
                rememberRestoreBounds(state, task.bounds,
                        nativeCaptionSnapArea, maximizedBounds);
                requestBounds(task, correctedSnapBounds, true);
                continue;
            }
            if (shellWorkArea != null
                    && followWorkArea(task, state, placement, displayId, shellWorkArea)) {
                continue;
            }
            observeBounds(state, task.bounds,
                    nativeCaptionSnapArea, maximizedBounds);
        }
    }

    /**
     * Keeps a window's arrangement when the work area changed since its bounds were last
     * observed, as when a theme moves the taskbar to another edge. A minimized or fullscreen
     * window follows when it is next observed with those bounds. Returns whether it requested
     * a placement.
     */
    private boolean followWorkArea(
            final TaskRepository.TaskEntry task,
            final DesktopTaskRuntimeState state,
            final DesktopTaskRuntimeState.WorkAreaPlacement placement,
            final int displayId,
            final Rect workArea) {
        if (placement == null || placement.displayId() != displayId) return false;
        final Rect previousWorkArea = placement.workArea();
        if (sameBounds(previousWorkArea, workArea)) return false;
        final Rect restore = state.windowRestoreBounds();
        final Rect movedRestore = restore == null
                ? null : moveIntoWorkArea(restore, previousWorkArea, workArea);
        if (movedRestore != null) state.setWindowRestoreBounds(movedRestore);
        // Moved or resized together with the change: the new bounds are the user's or the app's.
        if (!sameBounds(placement.bounds(), task.bounds)) return false;
        final Rect followed = followWorkAreaBounds(task.bounds, previousWorkArea, workArea);
        if (followed == null) return false;
        // A maximized or snapped window keeps its restore history; an ordinary one only moves.
        requestBounds(task, followed, restore != null);
        return true;
    }

    /**
     * Where a window laid out for the {@code previous} work area goes in the {@code next} one,
     * or null when it stays: a maximized or snapped window takes the same arrangement there, a
     * window spanning the old area on one axis spans the new one, and a window that fit inside
     * the old area moves into the new one, shrinking only if it must. A window left partly
     * outside the old area stays where it is.
     */
    static Rect followWorkAreaBounds(final Rect bounds, final Rect previous, final Rect next) {
        if (!TaskRepository.hasExplicitBounds(bounds)
                || !TaskRepository.hasExplicitBounds(previous)
                || !TaskRepository.hasExplicitBounds(next)
                || sameBounds(previous, next)) {
            return null;
        }
        Rect followed = null;
        for (final boolean left : new boolean[] {true, false}) {
            for (int row = -1; row <= 1 && followed == null; row++) {
                if (sameBounds(bounds, snappedBounds(previous, left, row))) {
                    followed = snappedBounds(next, left, row);
                }
            }
        }
        if (followed == null) {
            final boolean wide = bounds.left == previous.left && bounds.right == previous.right;
            final boolean tall = bounds.top == previous.top && bounds.bottom == previous.bottom;
            followed = rect(wide ? next.left : bounds.left, tall ? next.top : bounds.top,
                    wide ? next.right : bounds.right, tall ? next.bottom : bounds.bottom);
            if (contains(previous, bounds)) followed = fitInside(followed, next);
        }
        return sameBounds(bounds, followed) ? null : followed;
    }

    /** A rectangle inside {@code previous} but not {@code next} moves into {@code next}; else null. */
    static Rect moveIntoWorkArea(final Rect bounds, final Rect previous, final Rect next) {
        if (!TaskRepository.hasExplicitBounds(bounds)
                || !TaskRepository.hasExplicitBounds(previous)
                || !TaskRepository.hasExplicitBounds(next)
                || !contains(previous, bounds) || contains(next, bounds)) {
            return null;
        }
        return fitInside(bounds, next);
    }

    private static boolean contains(final Rect outer, final Rect inner) {
        return inner.left >= outer.left && inner.top >= outer.top
                && inner.right <= outer.right && inner.bottom <= outer.bottom;
    }

    /** Moves {@code bounds} into {@code area}, shrinking it only where it is larger. */
    private static Rect fitInside(final Rect bounds, final Rect area) {
        final int width = Math.min(bounds.right - bounds.left, area.right - area.left);
        final int height = Math.min(bounds.bottom - bounds.top, area.bottom - area.top);
        final int left = Math.max(area.left, Math.min(bounds.left, area.right - width));
        final int top = Math.max(area.top, Math.min(bounds.top, area.bottom - height));
        return rect(left, top, left + width, top + height);
    }

    static void observeBounds(
            final DesktopTaskRuntimeState state,
            final Rect bounds,
            final Rect nativeSnapArea,
            final Rect workArea) {
        // Explicit arrangements need not occupy the entire work-area height.
        if (bounds.equals(state.arrangedWindowBounds())) return;
        if (occupiesHeight(bounds, nativeSnapArea)
                || occupiesHeight(bounds, workArea)) {
            rememberRestoreBounds(state, bounds, nativeSnapArea, workArea);
        } else {
            // Restore history is not a constraint on subsequent native moves
            // or resizes. The newly observed ordinary geometry is authoritative.
            state.clearWindowRestoreBounds();
            state.setLastWindowBounds(bounds);
        }
    }

    private static void rememberRestoreBounds(
            final DesktopTaskRuntimeState state,
            final Rect bounds,
            final Rect nativeSnapArea,
            final Rect workArea) {
        if (state.windowRestoreBounds() != null) {
            return;
        }
        Rect previous = bounds;
        if (occupiesHeight(previous, nativeSnapArea)
                || occupiesHeight(previous, workArea)) {
            previous = state.lastWindowBounds();
        }
        if (previous == null || previous.isEmpty()
                || occupiesHeight(previous, nativeSnapArea)
                || occupiesHeight(previous, workArea)) {
            previous = getDefaultWindowBounds(workArea);
        }
        state.setWindowRestoreBounds(previous);
    }

    private static boolean occupiesHeight(final Rect bounds, final Rect area) {
        return bounds != null && area != null
                && bounds.top == area.top && bounds.bottom == area.bottom;
    }

    static Rect correctNativeCaptionSnapBounds(
            final Rect taskBounds,
            final Rect nativeSnapArea,
            final Rect workAreaBounds) {
        if (taskBounds == null
                || nativeSnapArea == null
                || workAreaBounds == null
                || !TaskRepository.hasExplicitBounds(taskBounds)
                || !TaskRepository.hasExplicitBounds(nativeSnapArea)
                || !TaskRepository.hasExplicitBounds(workAreaBounds)
                || taskBounds.top != nativeSnapArea.top
                || taskBounds.bottom != nativeSnapArea.bottom) {
            return null;
        }
        final Rect corrected = rect(
                taskBounds.left,
                taskBounds.top,
                taskBounds.right,
                taskBounds.bottom);
        corrected.top = workAreaBounds.top;
        corrected.bottom = workAreaBounds.bottom;
        return sameBounds(taskBounds, corrected) ? null : corrected;
    }

    private Rect getNativeCaptionSnapArea() {
        final DesktopViewport viewport = mRuntimeState.viewport();
        return viewport == null
                ? getFullscreenBounds()
                : viewport.nativeCaptionBounds();
    }

    private static boolean sameBounds(
            final Rect first,
            final Rect second) {
        return first.left == second.left
                && first.top == second.top
                && first.right == second.right
                && first.bottom == second.bottom;
    }

    private static Rect rect(
            final int left,
            final int top,
            final int right,
            final int bottom) {
        final Rect bounds = new Rect();
        bounds.left = left;
        bounds.top = top;
        bounds.right = right;
        bounds.bottom = bottom;
        return bounds;
    }

    private static Rect getDefaultWindowBounds(final Rect workArea) {
        final int width = Math.min(
                1200,
                Math.max(
                        Math.min(640, workArea.width()),
                        Math.round(workArea.width() * 0.625f)));
        final int height = Math.min(
                760,
                Math.max(
                        Math.min(420, workArea.height()),
                        Math.round(workArea.height() * 0.72f)));
        final int left =
                workArea.left + Math.max(0, (workArea.width() - width) / 2);
        final int top =
                workArea.top + Math.max(0, (workArea.height() - height) / 2);
        return new Rect(left, top, left + width, top + height);
    }

    @SuppressWarnings("deprecation")
    private static void getRealSize(final Display display, final Point size) {
        display.getRealSize(size);
    }

    private static int dp(final Context context, final int value) {
        return Math.round(
                value * context.getResources().getDisplayMetrics().density);
    }
}
