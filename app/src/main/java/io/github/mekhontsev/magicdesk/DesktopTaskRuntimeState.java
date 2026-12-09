package io.github.mekhontsev.magicdesk;

import android.content.pm.ActivityInfo;
import android.graphics.Rect;

/** Transient window-management state owned by one Android task id. */
final class DesktopTaskRuntimeState {
    final class FullscreenTransition {
        private final boolean restoring;
        DesktopDisplayTaskState.Capture workspace;

        private FullscreenTransition(boolean restoring) { this.restoring = restoring; }

        boolean finish(boolean success) {
            synchronized (DesktopTaskRuntimeState.this) {
                if (mFullscreenTransition != this) return false;
                mFullscreenTransition = null;
            }
            if (workspace != null) workspace.finish(success);
            return true;
        }
    }

    static final class BoundsTransition {
        private final Rect mTargetBounds;
        final boolean preservesRestoreBounds;

        BoundsTransition(
                final Rect targetBounds,
                final boolean preservesRestoreBounds) {
            mTargetBounds = copy(targetBounds);
            this.preservesRestoreBounds = preservesRestoreBounds;
        }

        Rect targetBounds() {
            return copy(mTargetBounds);
        }
    }

    static final class BoundsObservation {
        private final int mDisplayId;
        private final Rect mBounds;
        private final Rect mNativeArea;
        private final Rect mWorkArea;
        private final boolean mConfirmed;

        BoundsObservation(final int displayId, final Rect bounds,
                final Rect nativeArea, final Rect workArea) {
            mDisplayId = displayId;
            mBounds = copy(bounds);
            mNativeArea = copy(nativeArea);
            mWorkArea = copy(workArea);
            mConfirmed = true;
        }

        private BoundsObservation(final BoundsObservation source) {
            // Geometry is immutable and can be retained across a command boundary.
            mDisplayId = source.mDisplayId;
            mBounds = source.mBounds;
            mNativeArea = source.mNativeArea;
            mWorkArea = source.mWorkArea;
            mConfirmed = false;
        }

        boolean matches(final int displayId, final Rect bounds,
                final Rect nativeArea, final Rect workArea) {
            return mDisplayId == displayId && mBounds.equals(bounds)
                    && mNativeArea.equals(nativeArea) && mWorkArea.equals(workArea);
        }

        boolean confirms(final int displayId, final Rect bounds,
                final Rect nativeArea, final Rect workArea) {
            return mConfirmed && matches(displayId, bounds, nativeArea, workArea);
        }

        BoundsObservation invalidated() {
            return mConfirmed ? new BoundsObservation(this) : this;
        }
    }

    /**
     * Bounds a window was last observed at and the work area they were laid out for. Unlike a
     * {@link BoundsObservation} it survives minimizing and fullscreen, where the window keeps
     * those bounds while the work area can change.
     */
    static final class WorkAreaPlacement {
        private final int mDisplayId;
        private final Rect mBounds;
        private final Rect mWorkArea;

        WorkAreaPlacement(final int displayId, final Rect bounds, final Rect workArea) {
            mDisplayId = displayId;
            mBounds = copy(bounds);
            mWorkArea = copy(workArea);
        }

        int displayId() {
            return mDisplayId;
        }

        Rect bounds() {
            return copy(mBounds);
        }

        Rect workArea() {
            return copy(mWorkArea);
        }
    }

    private final int mTaskId;
    private final WindowLayoutOwnership mLayoutOwnership = new WindowLayoutOwnership();

    private Rect mLastWindowBounds;
    private Rect mObservedFreeformBounds;
    private BoundsTransition mBoundsTransition;
    private BoundsTransition mBoundsCommand;
    // Placements requested but not yet started. Until one starts, a snapshot
    // read before the request still shows the geometry it was planned from.
    private int mQueuedPlacements;
    private BoundsObservation mBoundsObservation;
    private WorkAreaPlacement mWorkAreaPlacement;
    private Rect mWindowRestoreBounds;
    private Rect mArrangedWindowBounds;
    private Rect mPendingSnapBounds;
    private Rect mPresentationFailureBounds;
    private boolean mPresentationFailureCaptionless;
    private Rect mFullscreenRestoreBounds;
    private Boolean mImmersiveRequested;
    private boolean mImmersiveRequestForeground;
    private int mRequestedOrientation =
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    private boolean mAppRequestedFullscreen;
    private FullscreenTransition mFullscreenTransition;
    private boolean mManualImmersiveOverride;
    private boolean mStartupWindowed;
    private long mStartupWindowedDeadlineUptimeMillis = Long.MAX_VALUE;

    DesktopTaskRuntimeState(final int taskId) {
        mTaskId = taskId;
    }

    int taskId() {
        return mTaskId;
    }

    WindowLayoutOwnership layoutOwnership() { return mLayoutOwnership; }

    synchronized Rect persistentWindowBounds(final Rect observed) {
        final WindowLayoutPolicy.Bounds floating = mLayoutOwnership.floatingBounds();
        if (floating == null) return copy(observed);
        final Rect bounds = new Rect();
        bounds.left = floating.left(); bounds.top = floating.top();
        bounds.right = floating.right(); bounds.bottom = floating.bottom();
        return bounds;
    }

    synchronized Rect lastWindowBounds() {
        return copy(mLastWindowBounds);
    }

    synchronized void setLastWindowBounds(final Rect bounds) {
        mLastWindowBounds = copy(bounds);
    }

    /** The task's latest freeform bounds as observed, which a system fullscreen entry replaces. */
    synchronized Rect observedFreeformBounds() {
        return copy(mObservedFreeformBounds);
    }

    synchronized void observeFreeformBounds(final Rect bounds) {
        mObservedFreeformBounds = copy(bounds);
    }

    synchronized BoundsTransition beginBoundsTransition(
            final Rect targetBounds,
            final boolean preservesRestoreBounds) {
        mBoundsTransition = new BoundsTransition(
                targetBounds, preservesRestoreBounds);
        mBoundsCommand = mBoundsTransition;
        if (mBoundsObservation != null) {
            mBoundsObservation = mBoundsObservation.invalidated();
        }
        return mBoundsTransition;
    }

    /** Marks a placement as queued; running it, or its completion, ends that. */
    synchronized Runnable queuePlacement() {
        mQueuedPlacements++;
        final boolean[] started = {false};
        return () -> {
            synchronized (this) {
                if (started[0]) return;
                started[0] = true;
                mQueuedPlacements--;
            }
        };
    }

    synchronized boolean hasQueuedPlacement() {
        return mQueuedPlacements > 0;
    }

    synchronized BoundsTransition boundsTransition() {
        return mBoundsTransition;
    }

    synchronized boolean clearBoundsTransition(final BoundsTransition transition) {
        if (transition == null || mBoundsTransition != transition) return false;
        mBoundsTransition = null;
        return true;
    }

    synchronized boolean finishBoundsCommand(final BoundsTransition command) {
        if (command == null || mBoundsCommand != command) return false;
        mBoundsCommand = null;
        return true;
    }

    synchronized boolean isBoundsCommand(final BoundsTransition command) {
        return mBoundsCommand == command;
    }

    synchronized boolean isWindowedTransition() {
        // Observed target bounds do not mean the client has finished relayout.
        return mBoundsCommand != null || isFullscreenRestoreTransition();
    }

    synchronized void clearNativeBoundsState() {
        mLastWindowBounds = null;
        mBoundsTransition = null;
        clearBoundsObservation();
    }

    synchronized BoundsObservation observeBounds(final int displayId,
            final Rect bounds, final Rect nativeArea, final Rect workArea) {
        final BoundsObservation previous = mBoundsObservation;
        if (previous == null || !previous.confirms(displayId, bounds, nativeArea, workArea)) {
            mBoundsObservation = new BoundsObservation(displayId, bounds, nativeArea, workArea);
        }
        return previous;
    }

    synchronized void clearBoundsObservation() {
        mBoundsObservation = null;
    }

    /** Records the work area these bounds were observed with and returns the previous record. */
    synchronized WorkAreaPlacement observeWorkAreaPlacement(final int displayId,
            final Rect bounds, final Rect workArea) {
        final WorkAreaPlacement previous = mWorkAreaPlacement;
        mWorkAreaPlacement = new WorkAreaPlacement(displayId, bounds, workArea);
        return previous;
    }

    synchronized Rect windowRestoreBounds() {
        return copy(mWindowRestoreBounds);
    }

    synchronized void setWindowRestoreBounds(final Rect bounds) {
        mWindowRestoreBounds = copy(bounds);
    }

    synchronized void clearWindowRestoreBounds() {
        mWindowRestoreBounds = null;
        mArrangedWindowBounds = null;
    }

    synchronized Rect arrangedWindowBounds() {
        return copy(mArrangedWindowBounds);
    }

    synchronized void setArrangedWindowBounds(final Rect bounds) {
        mArrangedWindowBounds = copy(bounds);
    }

    synchronized void stageArrangement(final BoundsTransition transition) {
        mArrangedWindowBounds = transition.mTargetBounds;
    }

    synchronized void rollbackArrangement(final BoundsTransition transition, final Rect previous) {
        // A native move can replace the staged geometry before the executor replies.
        if (mArrangedWindowBounds == transition.mTargetBounds) setArrangedWindowBounds(previous);
    }

    synchronized Rect pendingSnapBounds() {
        return copy(mPendingSnapBounds);
    }

    synchronized void setPendingSnapBounds(final Rect bounds) {
        mPendingSnapBounds = copy(bounds);
    }

    /** Records a failed change to captionless or freeform presentation from {@code bounds}. */
    synchronized void notePresentationFailure(final Rect bounds, final boolean captionless) {
        mPresentationFailureBounds = copy(bounds);
        mPresentationFailureCaptionless = captionless;
    }

    synchronized boolean presentationFailed(final Rect bounds, final boolean captionless) {
        return mPresentationFailureBounds != null
                && mPresentationFailureBounds.equals(bounds)
                && mPresentationFailureCaptionless == captionless;
    }

    synchronized void clearPresentationFailure() {
        mPresentationFailureBounds = null;
    }

    synchronized Rect fullscreenRestoreBounds() {
        return copy(mFullscreenRestoreBounds);
    }

    synchronized void setFullscreenRestoreBounds(final Rect bounds) {
        mFullscreenRestoreBounds = copy(bounds);
    }

    synchronized void clearFullscreenRestoreBounds() {
        mFullscreenRestoreBounds = null;
    }

    synchronized Boolean updateImmersiveObservation(
            final boolean requesting,
            final boolean foreground) {
        final Boolean previous = mImmersiveRequested;
        mImmersiveRequested = Boolean.valueOf(requesting);
        mImmersiveRequestForeground = foreground;
        return previous;
    }

    synchronized Boolean immersiveRequested() {
        return mImmersiveRequested;
    }

    synchronized void clearImmersiveRequested() {
        mImmersiveRequested = null;
        mImmersiveRequestForeground = false;
    }

    synchronized boolean isImmersiveRequested() {
        return Boolean.TRUE.equals(mImmersiveRequested);
    }

    synchronized boolean isImmersiveRequestForeground() {
        return mImmersiveRequestForeground;
    }

    synchronized void setRequestedOrientation(final int orientation) {
        mRequestedOrientation = orientation;
    }

    synchronized int requestedOrientation() {
        return mRequestedOrientation;
    }

    synchronized boolean isAppRequestedFullscreen() {
        return mAppRequestedFullscreen;
    }

    synchronized void setAppRequestedFullscreen(final boolean requested) {
        mAppRequestedFullscreen = requested;
    }

    synchronized FullscreenTransition beginFullscreenTransition() {
        return beginFullscreenTransition(false);
    }

    synchronized FullscreenTransition beginFullscreenRestoreTransition() {
        return beginFullscreenTransition(true);
    }

    private FullscreenTransition beginFullscreenTransition(boolean restoring) {
        if (mFullscreenTransition != null) return null;
        mFullscreenTransition = new FullscreenTransition(restoring);
        return mFullscreenTransition;
    }

    synchronized boolean isFullscreenTransition() {
        return mFullscreenTransition != null;
    }

    synchronized boolean isFullscreenEntryTransition() {
        return mFullscreenTransition != null && !mFullscreenTransition.restoring;
    }

    synchronized boolean isFullscreenRestoreTransition() {
        return mFullscreenTransition != null && mFullscreenTransition.restoring;
    }

    synchronized FullscreenTransition fullscreenTransition() {
        return mFullscreenTransition;
    }

    synchronized boolean hasManualImmersiveOverride() {
        return mManualImmersiveOverride;
    }

    synchronized void setManualImmersiveOverride(final boolean overridden) {
        mManualImmersiveOverride = overridden;
    }

    synchronized void setStartupWindowed(final boolean startupWindowed) {
        mStartupWindowed = startupWindowed;
        mStartupWindowedDeadlineUptimeMillis = Long.MAX_VALUE;
    }

    synchronized void observeStartupWindowedInitialSample(
            final boolean requestingImmersive,
            final long observedUptimeMillis,
            final long settleMillis) {
        // A task survives its client's restart. Preserve the user's windowed
        // choice while that new client republishes its initial system-bar state.
        if (mManualImmersiveOverride && !mAppRequestedFullscreen) {
            mStartupWindowed = true;
        }
        if (!mStartupWindowed) {
            return;
        }
        if (requestingImmersive) {
            mStartupWindowed = false;
            mStartupWindowedDeadlineUptimeMillis = Long.MAX_VALUE;
            return;
        }
        mStartupWindowedDeadlineUptimeMillis = observedUptimeMillis
                + Math.max(0L, settleMillis);
    }

    synchronized boolean consumeStartupWindowed(
            final long observedUptimeMillis) {
        final boolean startupWindowed = mStartupWindowed
                && observedUptimeMillis
                        <= mStartupWindowedDeadlineUptimeMillis;
        mStartupWindowed = false;
        mStartupWindowedDeadlineUptimeMillis = Long.MAX_VALUE;
        return startupWindowed;
    }

    private static Rect copy(final Rect bounds) {
        if (bounds == null) {
            return null;
        }
        final Rect copy = new Rect();
        copy.left = bounds.left;
        copy.top = bounds.top;
        copy.right = bounds.right;
        copy.bottom = bounds.bottom;
        return copy;
    }
}
