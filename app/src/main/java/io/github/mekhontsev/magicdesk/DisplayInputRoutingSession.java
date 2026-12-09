package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Set;

/** Shell-owned direct routes for physical input and the phone's virtual mouse. */
public final class DisplayInputRoutingSession implements AutoCloseable {
    static final String VIRTUAL_MOUSE_LOCATION = DesktopMouseDevice.MAGICDESK_PORT;
    private final FrameworkInputRoutingApi mApi;
    private final InputRoutingLease mLease;
    private final DesktopShortcutFilterLease mShortcuts;
    private final DisplayImePolicyController mImePolicy;
    private int mDisplayId;
    private String mDisplayUniqueId;
    private boolean mClosed;

    private final boolean mRetainShortcuts;

    private DisplayInputRoutingSession(final int displayId, final boolean desktop,
            final boolean retainShortcuts) throws Exception {
        mApi = FrameworkRuntime.current().inputRouting();
        mDisplayId = displayId;
        mDisplayUniqueId = mApi.displayUniqueId(displayId);
        mLease = new InputRoutingLease(mApi, new DesktopInputRoutingOwnership());
        mShortcuts = desktop ? new DesktopShortcutFilterLease() : null;
        mRetainShortcuts = retainShortcuts;
        // One owner for both ordinary and Desktop input, including promotion
        // on the same display: no overlapping saved IME policies.
        mImePolicy = new DisplayImePolicyController();
    }

    static DisplayInputRoutingSession open(final int displayId, final boolean desktop,
            final boolean retainShortcuts) throws Exception {
        final DisplayInputRoutingSession session = new DisplayInputRoutingSession(displayId, desktop,
                retainShortcuts);
        try {
            session.mLease.recover();
            session.refresh();
            if (session.mShortcuts != null) { session.mShortcuts.acquire(session.mRetainShortcuts); }
            return session;
        } catch (Exception error) {
            try {
                session.close();
            } catch (IOException cleanup) {
                ResourceCleanup.combine(error, cleanup);
            }
            throw error;
        }
    }

    synchronized int displayId() {
        return mDisplayId;
    }

    /**
     * Moves the routed devices to another display in place, for pointer edge crossing.
     * Shortcut ownership and the routing owner stay; only associations and the IME policy
     * target change. Android 14 has one global pointer display and cannot follow a route.
     */
    synchronized void retarget(final int displayId) throws IOException {
        if (mClosed) {
            throw new IOException("input routing is closed");
        }
        if (FrameworkInputRoutingApi.usesGlobalPointerRouting(android.os.Build.VERSION.SDK_INT)) {
            throw new IOException("pointer edge crossing requires per-device display routing");
        }
        if (displayId == mDisplayId) {
            refresh();
            return;
        }
        final String uniqueId = mApi.displayUniqueId(displayId);
        if (uniqueId == null || uniqueId.isEmpty()) {
            throw new IOException("display has no input identity: " + displayId);
        }
        final String dump;
        try {
            dump = FrameworkInputSnapshotSource.readLocal();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("input inventory interrupted", error);
        }
        mLease.retarget(uniqueId, selectPorts(dump));
        mDisplayId = displayId;
        mDisplayUniqueId = uniqueId;
    }

    synchronized int associationCount() {
        return mLease.ports().size();
    }

    synchronized void setKeyboardPlacement(final boolean onAppDisplay) throws IOException {
        requireOwnedDisplay();
        try {
            mImePolicy.configure(mDisplayId, onAppDisplay);
        } catch (ReflectiveOperationException | RuntimeException error) {
            final Throwable cause = error instanceof java.lang.reflect.InvocationTargetException
                    && error.getCause() != null ? error.getCause() : error;
            throw new IOException("cannot change display IME placement: "
                    + ShellAccess.usefulMessage(cause), error);
        }
    }

    void requestKeyboard() throws Exception {
        synchronized (this) { requireOwnedDisplay(); }
        // Observation can wait for a Binder publication; do not hold routing/cleanup locks.
        final var window = FrameworkInputWindowObservationSource.focusedWindowForInputMethod(mDisplayId);
        synchronized (this) {
            requireOwnedDisplay();
            FrameworkRuntime.current().inputMethod().requestShow(window);
        }
    }

    private void requireOwnedDisplay() throws IOException {
        if (mClosed || !mDisplayUniqueId.equals(mApi.displayUniqueId(mDisplayId)))
            throw new IOException("input routing display is no longer owned");
    }

    synchronized void refresh() throws IOException {
        if (mClosed) {
            return;
        }
        if (!mDisplayUniqueId.equals(mApi.displayUniqueId(mDisplayId))) {
            throw new IOException("input routing display identity changed");
        }
        final String dump;
        try {
            dump = FrameworkInputSnapshotSource.readLocal();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("input inventory interrupted", error);
        }
        // The phone pointer follows every target, including display 0: edge crossing uses it
        // to place the shared cursor on the arrival edge.
        final Set<String> ports = selectPorts(dump);
        if (FrameworkInputRoutingApi.usesGlobalPointerRouting(android.os.Build.VERSION.SDK_INT)) {
            FrameworkInputRoutingApi.requirePointerTarget(android.os.Build.VERSION.SDK_INT, mDisplayId,
                    FrameworkInputRoutingSnapshot.parse(dump));
        }
        mLease.reconcile(mDisplayUniqueId, ports);
    }

    static Set<String> selectPorts(final String inputDump) throws IOException {
        final Set<String> ports = new LinkedHashSet<>();
        // Preassociate the phone pointer before its device is registered.
        ports.add(VIRTUAL_MOUSE_LOCATION);
        final var devices = DesktopInputDeviceDiscovery.read(inputDump);
        for (final DesktopKeyboardDevice keyboard : devices.keyboards) {
            ports.add(keyboard.location);
        }
        for (final DesktopMouseDevice mouse : devices.physicalMice) {
            ports.add(mouse.location);
        }
        for (final DesktopTouchscreenDevice touchscreen : devices.touchscreens()) {
            ports.add(touchscreen.location);
        }
        return ports;
    }

    static int cleanupStaleAssociations() throws Exception {
        Exception failure = null;
        try {
            new DesktopShortcutFilterLease().release();
        } catch (Exception error) {
            failure = error;
        }
        final InputRoutingLease.Storage storage = new DesktopInputRoutingOwnership();
        int count = 0;
        try {
            count = storage.read().size();
            if (count != 0) {
                new InputRoutingLease(FrameworkRuntime.current().inputRouting(), storage).recover();
            }
        } catch (Exception error) {
            failure = ResourceCleanup.combine(failure, error);
        }
        if (failure != null) throw failure;
        return count;
    }

    @Override
    public synchronized void close() throws IOException {
        mClosed = true;
        // Release remains retryable when a Binder or journal write failed.
        IOException failure = null;
        try {
            if (mShortcuts != null) { mShortcuts.release(); }
        } catch (IOException error) {
            failure = error;
        }
        try {
            mImePolicy.close();
        } catch (RuntimeException error) {
            if (failure == null) { failure = new IOException("cannot restore display IME policy", error); }
            else { failure.addSuppressed(error); }
        }
        try {
            mLease.release();
        } catch (IOException error) {
            failure = ResourceCleanup.combine(failure, error);
        }
        if (failure != null) throw failure;
    }
}
