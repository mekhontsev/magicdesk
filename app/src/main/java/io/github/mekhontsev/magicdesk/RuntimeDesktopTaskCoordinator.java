package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Handler;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Owns a task controller per workspace; preparation can precede its HOME host. */
final class RuntimeDesktopTaskCoordinator {
    enum Mode { DISABLED, OBSERVING, ACTIVE }

    private final Context mContext;
    private final Handler mHandler;
    private final Runnable mTaskStackChanged;
    private final Consumer<DesktopWorkspaceRuntime> mDesktopPrepared;
    private final Map<Integer, Entry> mEntries = new java.util.concurrent.ConcurrentHashMap<>();
    private final Set<Entry> mDraining = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final DesktopTaskParkingController mParking = new DesktopTaskParkingController();
    private boolean mDestroyed;

    RuntimeDesktopTaskCoordinator(final Context context, final Handler handler,
            final Runnable taskStackChanged,
            final Consumer<DesktopWorkspaceRuntime> desktopPrepared) {
        mContext = context;
        mHandler = handler;
        mTaskStackChanged = taskStackChanged;
        mDesktopPrepared = desktopPrepared;
    }

    void prepare(final int displayId) {
        if (mDestroyed || displayId < 0) {
            throw new IllegalStateException("invalid desktop preparation");
        }
        mEntries.computeIfAbsent(displayId, Entry::new).tasks.setTaskWatcherEnabled(true);
    }

    void reconcile(final List<DesktopSessionSnapshot> sessions, final boolean shellReady) {
        if (mDestroyed) { return; }
        for (final DesktopSessionSnapshot session : sessions) {
            if (session.target() != null) {
                mEntries.computeIfAbsent(session.target().workspaceDisplayId, Entry::new);
            }
        }
        for (final Entry entry : List.copyOf(mEntries.values())) {
            final DesktopSessionSnapshot session = DesktopRuntimeBridge.getSessionSnapshot(entry.displayId);
            final DesktopWorkspaceRuntime workspace = DesktopRuntimeBridge.getWorkspaceRuntime(entry.displayId);
            if (workspace != entry.workspace) {
                entry.workspace = workspace;
                entry.preparedHostTaskId = -1;
                if (workspace != null && session.target() != null) {
                    mParking.restoreWhenReady(session.target());
                }
            }
            final Mode mode = modeFor(session, shellReady);
            if (mode == Mode.ACTIVE) {
                entry.tasks.setTaskWatcherEnabled(true);
                entry.tasks.start(entry.displayId);
            } else {
                entry.preparedHostTaskId = -1;
                if (entry.mode == Mode.ACTIVE) { entry.tasks.stop(); }
                entry.tasks.setTaskWatcherEnabled(mode == Mode.OBSERVING);
            }
            entry.mode = mode;
        }
    }

    CompletableFuture<Void> destroy() {
        if (!mDestroyed) {
            mDestroyed = true;
            mParking.clear();
        }
        return releaseSession();
    }

    CompletableFuture<Void> releaseSession() {
        final List<Entry> entries = detachAll();
        final var drained = CompletableFuture.allOf(mDraining.stream().map(entry -> entry.retired)
                .toArray(CompletableFuture<?>[]::new));
        for (final Entry entry : entries) entry.release();
        return drained;
    }

    private List<Entry> detachAll() {
        final List<Entry> entries = List.copyOf(mEntries.values());
        mEntries.clear();
        // No controller callbacks until every display's previous residency is detached.
        for (final Entry entry : entries) entry.retire();
        return entries;
    }

    CompletableFuture<Void> releaseWorkspace(final DesktopWorkspaceRuntime workspace) {
        if (workspace == null) return CompletableFuture.completedFuture(null);
        for (final Entry retiring : mDraining) {
            if (retiring.workspace == workspace) return retiring.retired;
        }
        final Entry entry = mEntries.get(workspace.displayId);
        final DesktopWorkspaceRuntime admitted = DesktopRuntimeBridge.getWorkspaceRuntime(workspace.displayId);
        if (entry == null || !canReleaseWorkspace(workspace, entry.workspace, admitted)) {
            return CompletableFuture.completedFuture(null);
        }
        mEntries.remove(workspace.displayId, entry);
        entry.workspace = workspace;
        entry.retire();
        return entry.release();
    }

    CompletableFuture<Void> releaseFailedPreparation(final int displayId) {
        if (DesktopRuntimeBridge.hasWorkspace(displayId)) return CompletableFuture.completedFuture(null);
        final Entry entry = mEntries.get(displayId);
        if (entry == null) {
            return CompletableFuture.allOf(mDraining.stream().filter(old -> old.displayId == displayId)
                    .map(old -> old.retired).toArray(CompletableFuture<?>[]::new));
        }
        mEntries.remove(displayId, entry);
        entry.retire();
        return entry.release();
    }

    static boolean canReleaseWorkspace(final DesktopWorkspaceRuntime requested,
            final DesktopWorkspaceRuntime active, final DesktopWorkspaceRuntime admitted) {
        return requested != null && (active == null || active == requested)
                && (admitted == null || admitted == requested);
    }

    DesktopTaskRuntime operations(final int displayId) {
        final Entry entry = mEntries.get(displayId);
        return entry == null ? null : entry.tasks;
    }

    DesktopTaskParkingRuntime parking() { return mParking; }

    static Mode modeFor(final DesktopSessionSnapshot session, final boolean shellReady) {
        if (!shellReady) { return Mode.DISABLED; }
        return session != null && session.hasHost() ? Mode.ACTIVE : Mode.OBSERVING;
    }

    private final class Entry {
        final int displayId;
        final DesktopTaskController tasks;
        Mode mode = Mode.OBSERVING;
        DesktopWorkspaceRuntime workspace;
        int preparedHostTaskId = -1;
        CompletableFuture<Void> retired;

        void retire() {
            retired = new CompletableFuture<>();
            mDraining.add(this);
            mParking.retire(displayId);
        }

        CompletableFuture<Void> release() {
            try {
                tasks.destroy().whenComplete((unused, failure) -> finish(failure));
            } catch (RuntimeException | Error failure) {
                finish(failure);
            }
            return retired;
        }

        private void finish(Throwable failure) {
            if (failure == null) retired.complete(null); else retired.completeExceptionally(failure);
            mDraining.remove(this);
        }

        Entry(final int displayId) {
            this.displayId = displayId;
            tasks = new DesktopTaskController(displayId, mContext, mHandler,
                    () -> { if (retired == null) mTaskStackChanged.run(); },
                    (id, observed, workArea, ownershipReady, ownedTaskIds, floatingBounds) -> {
                        if (retired != null) return;
                        mParking.observe(id, observed, workArea, ownershipReady, ownedTaskIds, floatingBounds);
                        final DesktopSessionSnapshot session = DesktopRuntimeBridge.getSessionSnapshot(id);
                        final int hostTaskId = session.hostTaskId();
                        if (hostTaskId >= 0 && hostTaskId != preparedHostTaskId
                                && workspace != null && !workspace.isClosed()
                                && workspace == DesktopRuntimeBridge.getWorkspaceRuntime(id)
                                && ownershipReady && DesktopRuntimeBridge.isDesktopReadyOnDisplay(id)
                                && mParking.isWorkspacePrepared(session)) {
                            preparedHostTaskId = hostTaskId;
                            mDesktopPrepared.accept(workspace);
                        }
                    });
        }
    }
}
