package io.github.mekhontsev.magicdesk;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.UserHandle;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import java.io.Closeable;

final class ShellTaskObserverManager implements Closeable {
    private static final String TAG = "MagicDeskTasks";

    private final Object mLock = new Object();
    private final Context mContext;
    private boolean mClosed;
    private final ShellWorkspaceMembership mMembership = new ShellWorkspaceMembership();

    private final java.util.Map<IBinder, Session> mSessions = new java.util.LinkedHashMap<>();

    ShellTaskObserverManager(final Context context) {
        mContext = context;
    }

    void start(
            final int displayId,
            final ITaskObserverCallback callback,
            final IActivityLaunchCallback activityLauncher) {
        if (callback == null || activityLauncher == null) {
            throw new IllegalArgumentException(
                    "missing task observer callbacks");
        }
        if (displayId < 0) throw new IllegalArgumentException("missing task observer display");
        final Session session = new Session(displayId, callback.asBinder());
        synchronized (mLock) {
            if (mClosed) throw new IllegalStateException("task observer manager is closed");
            if (mSessions.containsKey(session.ownerToken)) {
                throw new IllegalStateException("client already has a task observer");
            }
            if (mSessions.values().stream().anyMatch(value -> value.displayId == displayId)) {
                throw new IllegalStateException("display already has a task observer: " + displayId);
            }
            mSessions.put(session.ownerToken, session);
        }
        try {
            session.ownerToken.linkToDeath(session.ownerDeathRecipient, 0);
            session.ownerLinked = true;
            synchronized (mLock) { session.requireOpening(); }
            session.observer = new ShellTaskObserver(mContext, callback, activityLauncher,
                    mMembership, session::disconnected);
            session.observer.start();
            synchronized (mLock) {
                session.requireOpening();
                session.phase = Session.Phase.ACTIVE;
                publishMembership();
            }
        } catch (ReflectiveOperationException | RemoteException | RuntimeException error) {
            ResourceCleanup.rollback(error, () -> release(session));
            throw new IllegalStateException("cannot start task observer: " + usefulMessage(error), error);
        } catch (Error error) {
            ResourceCleanup.rollback(error, () -> release(session));
            throw error;
        }
        Log.i(TAG, "task observer started");
    }

    void releaseDesktopTasks(final int displayId, final int[] taskIds) {
        requireDisplay(displayId).observer.releaseDesktopTasks(taskIds);
    }

    /**
     * Places windows at window bounds: through the Desktop on the display, whose frames place its
     * framed windows in the same transition, or as freeform windows on a display without one.
     */
    void resizeDesktopWindows(final Object service, final int displayId, final int[] taskIds,
            final Rect[] bounds) throws ReflectiveOperationException {
        final Session session;
        synchronized (mLock) {
            session = mSessions.values().stream().filter(value -> value.displayId == displayId)
                    .findFirst().orElse(null);
        }
        if (session == null) {
            TaskWindowingCommand.resizeBounds(service, displayId, taskIds, bounds);
            return;
        }
        session.observer.resizeDesktopWindows(displayId, taskIds, bounds);
    }

    /**
     * Restores Desktop windows, listed back to front, in one transition: through the Desktop on
     * the display, which frames its windows, or as freeform windows on a display without one.
     */
    void restoreDesktopWindows(final Object service, final int displayId, final int[] taskIds,
            final Rect[] bounds) throws ReflectiveOperationException {
        final Session session;
        synchronized (mLock) {
            session = mSessions.values().stream().filter(value -> value.displayId == displayId)
                    .findFirst().orElse(null);
        }
        if (session == null) {
            TaskWindowingCommand.restoreLayout(service, displayId, taskIds, bounds, null);
            return;
        }
        session.observer.restoreDesktopWindows(displayId, taskIds, bounds);
    }

    void configure(
            final ITaskObserverCallback callback,
            final int displayId,
            final Rect displayBounds,
            final Rect workAreaBounds,
            final int desktopHostTaskId,
            final boolean homeRole,
            final DesktopCompatibilityPolicy compatibility,
            final WindowFraming windowFraming) {
        final Session session = requireSession(callback);
        if (displayId != session.displayId && displayId >= 0) {
            throw new IllegalArgumentException("observer belongs to display " + session.displayId);
        }
        session.observer.configure(
                displayId,
                displayBounds,
                workAreaBounds,
                desktopHostTaskId, homeRole, compatibility, windowFraming);
    }

    boolean configureDesktopHomeDelegate(final ITaskObserverCallback callback,
            final int displayId, final int taskId, final IBinder activityToken) {
        return requireSession(callback).observer.configureDesktopHomeDelegate(
                displayId, taskId, activityToken);
    }

    void configureDesktopActivityInput(
            final ITaskObserverCallback callback,
            final int displayId,
            final IBinder activityToken) {
        requireSession(callback).observer.configureDesktopActivityInput(
                displayId, activityToken);
    }

    void setDesktopChromeFocusable(final ITaskObserverCallback callback,
            final int displayId, final int taskId, final boolean focusable) {
        requireSession(callback).observer.setDesktopChromeFocusable(
                displayId, taskId, focusable);
    }

    int prepareDesktopChromeHost(
            final ITaskObserverCallback callback,
            final int displayId, final boolean requireTrustedOverlay) {
        return requireSession(callback).observer.prepareDesktopChromeHost(
                displayId, requireTrustedOverlay);
    }

    boolean clearConfiguration(
            final ITaskObserverCallback callback,
            final int expectedDisplayId) {
        return requireSession(callback).observer.clearConfiguration(
                expectedDisplayId);
    }

    void executeWorkspaceCommand(
            final ITaskObserverCallback callback,
            final long sequence,
            final DesktopWorkspaceCommand command) {
        requireSession(callback).observer.executeWorkspaceCommand(
                sequence, command);
    }

    void notifyInputFocusRefreshComplete(
            final ITaskObserverCallback callback,
            final int taskId) {
        requireSession(callback).observer
                .notifyInputFocusRefreshComplete(taskId);
    }

    boolean concealFullscreenTaskPlanes(
            final ITaskObserverCallback callback,
            final int displayId) {
        return requireSession(callback).observer
                .concealFullscreenTaskPlanes(displayId);
    }

    TaskWindowSnapshot inspectTaskWindow(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId) {
        return requireSession(callback).observer.inspectTaskWindow(
                displayId, taskId);
    }

    int launchDesktopHost(
            final int displayId,
            final String intentUri) {
        return requireDisplay(displayId).observer.launchDesktopHost(displayId, intentUri);
    }

    private Session requireDisplay(int displayId) {
        synchronized (mLock) {
            for (Session session : mSessions.values()) {
                if (!mClosed && session.displayId == displayId && session.phase == Session.Phase.ACTIVE) return session;
            }
            throw new IllegalStateException("task observer is not active on display " + displayId);
        }
    }

    boolean restoreFullscreenTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi) {
        return requireSession(callback).observer.restoreFullscreenTask(
                displayId, taskId, bounds, densityDpi);
    }

    boolean frameDesktopWindow(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final Rect bounds) {
        return requireSession(callback).observer.frameDesktopWindow(displayId, taskId, bounds);
    }

    boolean unframeDesktopWindow(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId) {
        return requireSession(callback).observer.unframeDesktopWindow(displayId, taskId);
    }

    String transferWindowedTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final int sourceDisplayId,
            final Rect bounds,
            final int densityDpi,
            final boolean captionless,
            final String surfaceReference) {
        return requireSession(callback).observer.transferWindowedTask(displayId, taskId,
                sourceDisplayId, bounds, densityDpi, captionless, surfaceReference);
    }

    boolean maximizeCaptionlessTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi) {
        return requireSession(callback).observer.maximizeCaptionlessTask(
                displayId, taskId, bounds, densityDpi);
    }

    boolean beginAppFullscreenTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final Rect restoreBounds,
            final int densityDpi) {
        return requireSession(callback).observer.beginAppFullscreenTask(
                displayId, taskId, restoreBounds, densityDpi);
    }

    boolean beginFullscreenTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final int densityDpi) {
        return requireSession(callback).observer.beginFullscreenTask(
                displayId, taskId, densityDpi);
    }

    boolean beginWindowedTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi,
            final boolean captionless) {
        return requireSession(callback).observer.beginWindowedTask(
                displayId, taskId, bounds, densityDpi, captionless);
    }

    boolean protectExplicitFullscreenTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId) {
        return requireSession(callback).observer
                .protectExplicitFullscreenTask(displayId, taskId);
    }

    boolean closeDesktopTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final int focusTaskId) {
        return requireSession(callback).observer.closeDesktopTask(
                displayId, taskId, focusTaskId);
    }

    int launchWindowedTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final Intent intent,
            final Rect bounds,
            final int densityDpi,
            final boolean captionless) {
        return requireSession(callback).observer.launchWindowedTask(
                displayId, intent, bounds, densityDpi, captionless);
    }

    int launchFullscreenTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final Intent intent,
            final int densityDpi) {
        return requireSession(callback).observer.launchFullscreenTask(
                displayId, intent, densityDpi);
    }

    int launchAppShortcut(
            final ITaskObserverCallback callback,
            final int displayId,
            final String packageName,
            final String shortcutId,
            final UserHandle user,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final int existingTaskId) {
        return requireSession(callback).observer.launchAppShortcut(
                displayId,
                packageName,
                shortcutId,
                user,
                windowingMode,
                bounds,
                densityDpi,
                existingTaskId);
    }

    int launchPendingActivity(
            final ITaskObserverCallback callback,
            final int displayId,
            final String expectedPackage,
            final ComponentName expectedComponent,
            final PendingIntent pendingIntent,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final int existingTaskId) {
        return requireSession(callback).observer.launchPendingActivity(
                displayId,
                expectedPackage,
                expectedComponent,
                pendingIntent,
                windowingMode,
                bounds,
                densityDpi,
                existingTaskId);
    }

    boolean setDesktopTaskDensity(
            final ITaskObserverCallback callback,
            final int displayId,
            final int[] taskIds,
            final int densityDpi) {
        return requireSession(callback).observer.setDesktopTaskDensity(
                displayId, taskIds, densityDpi);
    }

    void launchTaskAction(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final Intent intent) {
        requireSession(callback).observer.launchTaskAction(
                displayId, taskId, intent);
    }

    void startSelfTestTaskStackGuard(
            final ITaskObserverCallback callback,
            final int displayId,
            final int hostTaskId,
            final String stage) {
        requireSession(callback).observer.startSelfTestTaskStackGuard(
                displayId, hostTaskId, stage);
    }

    void setSelfTestTaskStackGuardStage(
            final ITaskObserverCallback callback,
            final String stage) {
        requireSession(callback).observer.setSelfTestTaskStackGuardStage(stage);
    }

    SelfTestTaskStackReport stopSelfTestTaskStackGuard(
            final ITaskObserverCallback callback) {
        return requireSession(callback).observer.stopSelfTestTaskStackGuard();
    }

    void setPhoneTouchpadTask(ITaskObserverCallback callback, int taskId) {
        requireSession(callback).observer.setPhoneTouchpadTask(taskId);
    }

    void setExternalTaskMigrationProtection(
            final ITaskObserverCallback callback,
            final boolean enabled) {
        requireSession(callback).observer
                .setExternalTaskMigrationProtection(enabled);
    }

    void refreshTaskCaption(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final int sourceId) {
        try {
            requireSession(callback).observer.refreshTaskCaption(
                    displayId, taskId, sourceId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot refresh task caption: " + usefulMessage(error),
                    error);
        }
    }

    void stop(final ITaskObserverCallback callback) {
        final Session session;
        synchronized (mLock) {
            session = callback == null ? null : mSessions.get(callback.asBinder());
        }
        if (session != null) retire(session);
    }

    @Override
    public void close() {
        final java.util.List<Session> sessions;
        synchronized (mLock) {
            mClosed = true;
            sessions = java.util.List.copyOf(mSessions.values());
            publishMembership();
        }
        ResourceCleanup.all(sessions, this::retire, null);
    }

    private Session requireSession(final ITaskObserverCallback callback) {
        synchronized (mLock) {
            final Session session = callback == null ? null : mSessions.get(callback.asBinder());
            if (mClosed || session == null || session.phase != Session.Phase.ACTIVE) {
                throw new IllegalStateException("task observer is not active for this client");
            }
            return session;
        }
    }

    private void retire(Session session) {
        retire(session, false);
        // EVENT_WAIT: the opening, disconnect or stop owner finishes releasing this observer.
        session.released.join();
    }

    private void retire(Session session, boolean disconnected) {
        synchronized (mLock) {
            if (mSessions.get(session.ownerToken) != session || session.phase == Session.Phase.RETIRING) return;
            final boolean active = session.phase == Session.Phase.ACTIVE;
            session.phase = Session.Phase.RETIRING;
            if (!active) return; // The opening thread owns partial acquisitions until it unwinds.
            publishMembership();
        }
        Runnable cleanup = () -> {
            try { release(session); }
            catch (RuntimeException error) { Log.w(TAG, "task observer cleanup failed", error); }
        };
        // A failed Binder callback can be running on the very worker that close() drains.
        if (disconnected) new Thread(cleanup, "MagicDeskObserverRelease").start();
        else cleanup.run();
    }

    private void release(Session session) {
        try {
            ResourceCleanup.run(
                    () -> { if (session.ownerLinked) session.ownerToken.unlinkToDeath(session.ownerDeathRecipient, 0); },
                    () -> { if (session.observer != null) session.observer.close(); });
        } finally {
            synchronized (mLock) { mSessions.remove(session.ownerToken, session); }
            session.released.complete(null);
        }
    }

    private static String usefulMessage(final Throwable error) {
        return FailureDiagnostics.rootMessage(error);
    }

    private void publishMembership() {
        mMembership.update(mClosed ? java.util.Set.of() : mSessions.values().stream()
                .filter(session -> session.phase == Session.Phase.ACTIVE).map(session -> session.displayId)
                .collect(java.util.stream.Collectors.toSet()));
    }

    private final class Session {
        enum Phase { OPENING, ACTIVE, RETIRING }

        final int displayId;
        final IBinder ownerToken;
        final java.util.concurrent.CompletableFuture<Void> released = new java.util.concurrent.CompletableFuture<>();
        final IBinder.DeathRecipient ownerDeathRecipient = this::disconnected;
        Phase phase = Phase.OPENING;
        boolean ownerLinked;
        ShellTaskObserver observer;

        Session(int displayId, IBinder ownerToken) {
            this.displayId = displayId;
            this.ownerToken = ownerToken;
        }

        void disconnected() { retire(this, true); }

        void requireOpening() {
            if (mClosed || phase != Phase.OPENING) throw new IllegalStateException("task observer startup cancelled");
        }
    }
}
