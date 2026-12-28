package io.github.mekhontsev.magicdesk;

/** Temporary layout residency, independent of native snap and fullscreen restore history. */
final class WindowLayoutOwnership {
    private WindowLayoutPolicy.Bounds mFloatingBounds;
    private WindowLayoutPolicy.Bounds mTarget;
    private boolean mManual;

    record Saved(WindowLayoutPolicy.Bounds floatingBounds, WindowLayoutPolicy.Bounds target, boolean manual) { }

    synchronized Saved save() { return new Saved(mFloatingBounds, mTarget, mManual); }

    synchronized void restore(Saved saved) {
        mFloatingBounds = saved.floatingBounds;
        mTarget = saved.target;
        mManual = saved.manual;
    }

    synchronized void acquire(WindowLayoutPolicy.Bounds observed, WindowLayoutPolicy.Bounds target) {
        if (mFloatingBounds == null) mFloatingBounds = observed;
        mTarget = target;
        mManual = false;
    }

    synchronized void release() {
        mFloatingBounds = null;
        mTarget = null;
        mManual = false;
    }

    // A manual placement may be completed by a fullscreen exit, not a layout command.
    synchronized void placedManually() {
        release();
        mManual = true;
    }

    synchronized boolean isManual() { return mManual; }
    synchronized boolean isOwned() { return mFloatingBounds != null; }
    synchronized WindowLayoutPolicy.Bounds floatingBounds() { return mFloatingBounds; }
    synchronized WindowLayoutPolicy.Bounds target() { return mTarget; }
}
