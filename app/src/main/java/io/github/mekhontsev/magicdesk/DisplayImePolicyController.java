package io.github.mekhontsev.magicdesk;

/** Owns one controlled display's temporary Android IME placement and restoration. */
final class DisplayImePolicyController implements AutoCloseable {
    private static final int LOCAL = 0;
    private static final int FALLBACK_TO_DEFAULT_DISPLAY = 1;

    interface Api {
        boolean isCurrent(int displayId) throws ReflectiveOperationException;
        int get(int displayId) throws ReflectiveOperationException;
        void set(int displayId, int policy) throws ReflectiveOperationException;
    }

    private final Api mApi;
    private int mDisplayId = -1;
    private int mAppliedPolicy = -1;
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

    synchronized void configure(final int displayId, final boolean onAppDisplay)
            throws ReflectiveOperationException {
        final int target = displayId > 0 ? displayId : -1;
        final int policy = onAppDisplay ? LOCAL : FALLBACK_TO_DEFAULT_DISPLAY;
        if (target == mDisplayId && mAppliedPolicy == policy) {
            return;
        }
        if (target != mDisplayId) {
            restore();
        }
        if (target < 0) {
            return;
        }
        final int current = mApi.get(target);
        mDisplayId = target;
        mAppliedPolicy = -1;
        if (current != policy) {
            mChange = SettingChange.begin(mChange, current, policy);
            setAndConfirm(target, policy);
            mChange = mChange.confirmed();
        } else if (mChange != null) {
            mChange = mChange.owns(current) ? new SettingChange<>(mChange.previous(), current) : null;
        }
        mAppliedPolicy = policy;
    }

    private void restore() throws ReflectiveOperationException {
        // The numeric ID can outlive the display that received the override.
        if (mChange != null && mApi.isCurrent(mDisplayId) && mChange.owns(mApi.get(mDisplayId))) {
            setAndConfirm(mDisplayId, mChange.previous());
        }
        mChange = null;
        mDisplayId = -1;
        mAppliedPolicy = -1;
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
