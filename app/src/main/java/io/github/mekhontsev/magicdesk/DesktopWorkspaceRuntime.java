package io.github.mekhontsev.magicdesk;

import java.lang.ref.WeakReference;

/** One workspace residency, retained across host recreation but never across Close. */
final class DesktopWorkspaceRuntime {
    final String id = java.util.UUID.randomUUID().toString();
    final int displayId;
    final DesktopSessionPolicy policy;
    private volatile DesktopWorkspaceSnapshot mSnapshot;
    private WeakReference<DesktopShellActivity> mHost = new WeakReference<>(null);
    private volatile boolean mClosed;

    DesktopWorkspaceRuntime(final DesktopDisplayTarget target) {
        this(target, DesktopSessionPolicy.USER);
    }

    DesktopWorkspaceRuntime(final DesktopDisplayTarget target, final DesktopSessionPolicy policy) {
        displayId = target.workspaceDisplayId;
        this.policy = java.util.Objects.requireNonNull(policy);
        mSnapshot = DesktopWorkspaceSnapshot.admitted(id, target);
    }

    DesktopWorkspaceSnapshot snapshot() {
        return mSnapshot;
    }

    void update(final DesktopWorkspaceSnapshot snapshot) {
        if (mClosed || (snapshot.target != null && !snapshot.target.ownsWorkspace(displayId))
                || (snapshot.hasHost() && snapshot.hostDisplayId != displayId)) {
            throw new IllegalStateException("workspace residency cannot change in place");
        }
        mSnapshot = snapshot;
    }

    DesktopShellActivity host() {
        return mClosed ? null : mHost.get();
    }

    synchronized void attachHost(final DesktopShellActivity activity) {
        if (mClosed || activity.getCurrentDisplayId() != displayId
                || activity.getTaskId() != mSnapshot.hostTaskId) {
            throw new IllegalStateException("UI host does not own this workspace");
        }
        mHost = new WeakReference<>(activity);
        notifyAll();
    }

    synchronized int awaitHostTask(final int expectedTaskId, final long timeoutMillis)
            throws java.io.IOException {
        final long deadline = System.nanoTime()
                + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (!mClosed) {
            final int attachedTaskId = mSnapshot.hostTaskId;
            if (attachedTaskId >= 0 && mHost.get() != null
                    && (expectedTaskId < 0 || attachedTaskId == expectedTaskId)) {
                return attachedTaskId;
            }
            final long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            try {
                // EVENT_WAIT: matching Activity attachment or residency close; timeout fails startup.
                EventDrivenWaits.await(this, EventDrivenWaits.Reason.TASK_CREATION,
                        Math.max(1L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remaining)));
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException("interrupted waiting for desktop host", error);
            }
        }
        throw new java.io.IOException((mClosed ? "workspace closed" : "desktop host registration timed out")
                + ": display=" + displayId + ", expectedTask=" + expectedTaskId);
    }

    synchronized void detachHost() {
        mHost.clear();
    }

    boolean isClosed() {
        return mClosed;
    }

    synchronized void close() {
        mClosed = true;
        detachHost();
        notifyAll();
    }
}
