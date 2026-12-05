package io.github.mekhontsev.magicdesk;

/** Owns one controlled display's temporary Android IME placement and restoration. */
final class DisplayImePolicyController implements AutoCloseable {
    private static final int LOCAL = 0;
    private static final int FALLBACK_TO_DEFAULT_DISPLAY = 1;

    interface Api {
        int get(int displayId) throws ReflectiveOperationException;
        void set(int displayId, int policy) throws ReflectiveOperationException;
    }

    private final Api mApi;
    private int mDisplayId = -1;
    private int mPreviousPolicy;
    private int mAppliedPolicy = -1;
    private int mPendingPolicy = -1;

    DisplayImePolicyController() {
        this(new Api() {
            @Override
            public int get(final int displayId) throws ReflectiveOperationException {
                return FrameworkRuntime.current().displayIme().get(displayId);
            }

            @Override
            public void set(final int displayId, final int policy)
                    throws ReflectiveOperationException {
                FrameworkRuntime.current().displayIme().set(displayId, policy);
            }
        });
    }

    DisplayImePolicyController(final Api api) {
        mApi = api;
    }

    synchronized void configure(final int displayId, final boolean onAppDisplay)
            throws ReflectiveOperationException {
        final int target = displayId > 0 ? displayId : -1;
        final int policy = onAppDisplay ? LOCAL : FALLBACK_TO_DEFAULT_DISPLAY;
        if (target == mDisplayId && mAppliedPolicy == policy && mPendingPolicy < 0) {
            return;
        }
        if (target != mDisplayId) {
            restore();
        }
        if (target < 0) {
            return;
        }
        final int current = mApi.get(target);
        if (mDisplayId < 0) {
            mPreviousPolicy = current;
            // Retain the original value even if a write succeeds but its
            // acknowledgement fails. Teardown can still undo our change.
            mDisplayId = target;
        }
        // Keep both possible owned values until the write is acknowledged. A
        // failed live switch must still restore the original, not the last mode.
        if (current == mPendingPolicy) mAppliedPolicy = current;
        mPendingPolicy = policy;
        if (current != policy) {
            setAndConfirm(target, policy);
        }
        mAppliedPolicy = policy;
        mPendingPolicy = -1;
    }

    private void restore() throws ReflectiveOperationException {
        // Do not overwrite a policy changed by another owner during the session.
        if (mDisplayId > 0 && (mPendingPolicy >= 0 || mPreviousPolicy != mAppliedPolicy)) {
            final int current = mApi.get(mDisplayId);
            if (current != mPreviousPolicy
                    && (current == mAppliedPolicy || current == mPendingPolicy)) {
                setAndConfirm(mDisplayId, mPreviousPolicy);
            }
        }
        mDisplayId = -1;
        mAppliedPolicy = -1;
        mPendingPolicy = -1;
    }

    private void setAndConfirm(int displayId, int policy) throws ReflectiveOperationException {
        mApi.set(displayId, policy);
        final int actual = mApi.get(displayId);
        if (actual != policy) {
            throw new IllegalStateException("display IME placement was not applied: display="
                    + displayId + ", requested=" + policy + ", actual=" + actual);
        }
    }

    @Override
    public synchronized void close() {
        try {
            restore();
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot restore display IME policy", error);
        }
    }

}
