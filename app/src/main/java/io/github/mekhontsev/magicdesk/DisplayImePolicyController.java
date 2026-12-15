package io.github.mekhontsev.magicdesk;

/** Owns one controlled display's temporary Android IME placement and restoration. */
final class DisplayImePolicyController implements AutoCloseable {
    interface Api {
        boolean isCurrent(int displayId) throws ReflectiveOperationException;
        int get(int displayId) throws ReflectiveOperationException;
        void set(int displayId, int policy) throws ReflectiveOperationException;
    }

    private final Api mApi;
    private int mDisplayId = -1;
    private int mRequestedPolicy = -1;
    private int mObservedPolicy = -1;
    private SettingChange<Integer> mChange;

    DisplayImePolicyController(FrameworkInputRoutingApi routing, String uniqueId) {
        this(new Api() {
            @Override
            public boolean isCurrent(int displayId) throws ReflectiveOperationException {
                return uniqueId.equals(routing.findDisplayUniqueId(displayId));
            }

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

    synchronized int configure(final int displayId, final boolean onAppDisplay)
            throws ReflectiveOperationException {
        final int target = displayId > 0 ? displayId : -1;
        final int policy = KeyboardPlacement.Policy.request(onAppDisplay).code;
        if (target == mDisplayId && mRequestedPolicy == policy) {
            return mObservedPolicy;
        }
        if (target != mDisplayId) {
            restore();
        }
        if (target < 0) {
            return KeyboardPlacement.Policy.UNKNOWN.code;
        }
        mRequestedPolicy = -1;
        int observed = mApi.get(target);
        mDisplayId = target;
        if (observed != policy) {
            mChange = SettingChange.begin(mChange, observed, policy);
            observed = writeAndRead(target, policy);
        }
        // A failed read leaves both possible writes owned. A completed read
        // narrows ownership to the value actually observed, even on mismatch.
        if (mChange != null) {
            mChange = mChange.owns(observed) ? new SettingChange<>(mChange.previous(), observed) : null;
        }
        mRequestedPolicy = policy;
        mObservedPolicy = observed;
        return observed;
    }

    private void restore() throws ReflectiveOperationException {
        // The numeric ID can outlive the display that received the override.
        if (mChange != null && mApi.isCurrent(mDisplayId) && mChange.owns(mApi.get(mDisplayId))) {
            final int previous = mChange.previous();
            final int actual = writeAndRead(mDisplayId, previous);
            if (actual != previous) {
                throw new IllegalStateException("display IME placement was not restored: display="
                        + mDisplayId + ", requested=" + previous + ", actual=" + actual);
            }
        }
        mChange = null;
        mDisplayId = -1;
        mRequestedPolicy = -1;
        mObservedPolicy = -1;
    }

    private int writeAndRead(int displayId, int policy) throws ReflectiveOperationException {
        mApi.set(displayId, policy);
        return mApi.get(displayId);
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
