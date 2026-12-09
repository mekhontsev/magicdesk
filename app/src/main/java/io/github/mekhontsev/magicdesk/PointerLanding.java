package io.github.mekhontsev.magicdesk;

/**
 * Places the shared cursor at a crossing's arrival point using only relative motion.
 * Android exposes no cursor position API to the shell; the arrival edge's strip reports
 * hover positions, which close the loop against Android's pointer acceleration.
 *
 * <p>The first move pushes the cursor against the arrival edge, where it clamps exactly.
 * Each strip report then corrects the coordinate along that edge, estimating the gain from
 * the previous step. The final move steps inward so the arrival strip releases the pointer.
 */
final class PointerLanding {
    static final float SLAM = 100_000f;
    static final int TOLERANCE = 8;
    static final int INSET = 6;
    static final int MAX_STEPS = 8;
    // Android applies a new association asynchronously; an early push can still land on the
    // previous display, so an unanswered push is repeated before giving up.
    static final int MAX_PUSHES = 3;
    // Large single moves are accelerated unpredictably and overshoot; correct in bounded steps.
    static final float MAX_CORRECTION = 150f;
    // Corrections are spaced tens of milliseconds apart, a speed Android accelerates; start
    // from a typical gain and refine it from each observed step.
    static final float INITIAL_GAIN = 3f;
    // System bars can cover the ends of an edge; land slightly inside so the strip keeps
    // reporting the pointer.
    static final int MAX_EDGE_MARGIN = 120;

    record Move(float dx, float dy, boolean done) { }

    private final DisplayArrangement.Edge mEdge;
    private final int mTarget;
    private int mSteps;
    private float mGain = INITIAL_GAIN;
    private float mLastRequest;
    private Integer mLastAlong;
    private boolean mDone;
    private boolean mReported;
    private int mPushes;

    PointerLanding(final DisplayArrangement.Edge arrivalEdge, final int targetAlong, final int edgeLength) {
        mEdge = arrivalEdge;
        final int margin = Math.min(MAX_EDGE_MARGIN, edgeLength / 20);
        mTarget = Math.max(margin, Math.min(edgeLength - 1 - margin, targetAlong));
    }

    int target() { return mTarget; }

    DisplayArrangement.Edge edge() { return mEdge; }
    boolean done() { return mDone; }
    boolean reported() { return mReported; }

    Move start() {
        mPushes++;
        return switch (mEdge) {
            case LEFT -> new Move(-SLAM, 0, false);
            case RIGHT -> new Move(SLAM, 0, false);
            case TOP -> new Move(0, -SLAM, false);
            case BOTTOM -> new Move(0, SLAM, false);
        };
    }

    /** A hover report from the arrival strip at {@code along}. */
    Move onPosition(final int along) {
        if (mDone) return null;
        mReported = true;
        if (mLastAlong != null && mLastRequest != 0) {
            final float observed = along - mLastAlong;
            if (observed != 0 && Math.signum(observed) == Math.signum(mLastRequest)) {
                mGain = Math.max(0.2f, Math.min(5f, observed / mLastRequest));
            }
        }
        final int error = mTarget - along;
        if (Math.abs(error) <= TOLERANCE || mSteps >= MAX_STEPS) return finish();
        mSteps++;
        mLastAlong = along;
        mLastRequest = Math.max(-MAX_CORRECTION, Math.min(MAX_CORRECTION, error / mGain));
        return alongMove(mLastRequest);
    }

    /** No report arrived in time: stop correcting where the pointer is. */
    Move onTimeout() {
        if (mDone) return null;
        if (!mReported && mPushes < MAX_PUSHES) return start();
        return finish();
    }

    private Move finish() {
        mDone = true;
        return switch (mEdge) {
            case LEFT -> new Move(INSET, 0, true);
            case RIGHT -> new Move(-INSET, 0, true);
            case TOP -> new Move(0, INSET, true);
            case BOTTOM -> new Move(0, -INSET, true);
        };
    }

    private Move alongMove(final float amount) {
        return mEdge == DisplayArrangement.Edge.LEFT || mEdge == DisplayArrangement.Edge.RIGHT
                ? new Move(0, amount, false) : new Move(amount, 0, false);
    }
}
