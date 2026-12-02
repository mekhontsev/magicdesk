package io.github.mekhontsev.magicdesk;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Rect;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.UserHandle;

import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

final class ShellTaskObserverHandle implements Closeable {
    private final IShellCommandService mService;
    private final IBinder mServiceBinder;
    private final ITaskObserverCallback mCallback;
    private final IActivityLaunchCallback mActivityLauncher;
    private final Runnable mDisconnected;
    private final IBinder.DeathRecipient mServiceDeathRecipient;
    private final AtomicBoolean mClosed = new AtomicBoolean();

    private boolean mRegistered;
    private boolean mServiceLinked;

    ShellTaskObserverHandle(
            final IShellCommandService service,
            final ITaskObserverCallback callback,
            final IActivityLaunchCallback activityLauncher,
            final Runnable disconnected) {
        mService = service;
        mServiceBinder = service.asBinder();
        mCallback = callback;
        mActivityLauncher = activityLauncher;
        mDisconnected = disconnected;
        mServiceDeathRecipient = this::serviceDisconnected;
    }

    void start(final int displayId) throws RemoteException {
        mServiceBinder.linkToDeath(mServiceDeathRecipient, 0);
        synchronized (this) {
            mServiceLinked = true;
        }
        mService.startTaskObserver(displayId, mCallback, mActivityLauncher);
        synchronized (this) {
            if (!mClosed.get()) {
                mRegistered = true;
                return;
            }
        }
        stopRemoteObserver();
        throw new RemoteException(
                "task observer disconnected during registration");
    }

    void configure(
            final int displayId,
            final Rect displayBounds,
            final Rect workAreaBounds,
            final int desktopHostTaskId,
            final boolean homeRole,
            final DesktopCompatibilityPolicy compatibility) throws IOException {
        if (displayBounds == null || workAreaBounds == null) {
            throw new IOException("missing task observer bounds");
        }
        callService(() -> mService.configureTaskObserver(
                mCallback,
                displayId,
                displayBounds.left,
                displayBounds.top,
                displayBounds.right,
                displayBounds.bottom,
                workAreaBounds.left,
                workAreaBounds.top,
                workAreaBounds.right,
                workAreaBounds.bottom,
                desktopHostTaskId, homeRole, compatibility));
    }

    boolean configureDesktopHomeDelegate(final int displayId, final int taskId,
            final IBinder activityToken) throws IOException {
        return callServiceForResult(() -> mService.configureDesktopHomeDelegate(
                mCallback, displayId, taskId, activityToken));
    }

    void configureDesktopActivityInput(
            final int displayId,
            final IBinder activityToken) throws IOException {
        if (activityToken == null) {
            throw new IOException("missing desktop activity token");
        }
        callService(() -> mService.configureDesktopActivityInput(
                mCallback, displayId, activityToken));
    }

    void setPhoneTrayVisible(final int displayId, final boolean visible) throws IOException {
        callService(() -> mService.setPhoneTrayVisible(mCallback, displayId, visible));
    }

    void setDesktopChromeFocusable(final int displayId, final int taskId,
            final boolean focusable) throws IOException {
        callService(() -> mService.setDesktopChromeFocusable(
                mCallback, displayId, taskId, focusable));
    }

    int prepareDesktopChromeHost(final int displayId, final boolean requireTrustedOverlay) throws IOException {
        return callServiceForResult(() ->
                mService.prepareDesktopChromeHost(mCallback, displayId, requireTrustedOverlay));
    }

    boolean clearConfiguration(final int expectedDisplayId)
            throws IOException {
        return callServiceForResult(() ->
                mService.clearTaskObserverConfiguration(
                        mCallback, expectedDisplayId));
    }

    void executeWorkspaceCommand(
            final long sequence,
            final DesktopWorkspaceCommand command) throws IOException {
        callService(() -> mService.executeDesktopWorkspaceCommand(
                mCallback, sequence, command));
    }

    void notifyInputFocusRefreshComplete(final int taskId)
            throws IOException {
        callService(() -> mService.notifyDesktopInputFocusRefreshComplete(
                mCallback, taskId));
    }

    boolean concealFullscreenTaskPlanes(final int displayId)
            throws IOException {
        return callServiceForResult(() ->
                mService.concealFullscreenTaskPlanes(
                        mCallback, displayId));
    }

    boolean restoreFullscreenTask(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi) throws IOException {
        if (bounds == null || bounds.isEmpty()) {
            return false;
        }
        return callServiceForResult(() -> mService.restoreFullscreenTask(
                mCallback,
                displayId,
                taskId,
                bounds.left,
                bounds.top,
                bounds.right,
                bounds.bottom,
                densityDpi));
    }

    boolean beginAppFullscreenTask(
            final int displayId,
            final int taskId,
            final Rect restoreBounds,
            final int densityDpi) throws IOException {
        if (restoreBounds == null || restoreBounds.isEmpty()) {
            return false;
        }
        return callServiceForResult(() -> mService.beginAppFullscreenTask(
                mCallback,
                displayId,
                taskId,
                restoreBounds.left,
                restoreBounds.top,
                restoreBounds.right,
                restoreBounds.bottom,
                densityDpi));
    }

    boolean beginFullscreenTask(
            final int displayId,
            final int taskId,
            final int densityDpi) throws IOException {
        return callServiceForResult(() -> mService.beginFullscreenTask(
                mCallback, displayId, taskId, densityDpi));
    }

    boolean beginWindowedTask(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi) throws IOException {
        if (bounds == null || bounds.isEmpty()) {
            return false;
        }
        return callServiceForResult(() -> mService.beginWindowedTask(
                mCallback,
                displayId,
                taskId,
                bounds.left,
                bounds.top,
                bounds.right,
                bounds.bottom,
                densityDpi));
    }

    boolean protectExplicitFullscreenTask(
            final int displayId,
            final int taskId) throws IOException {
        return callServiceForResult(() ->
                mService.protectExplicitFullscreenTask(
                        mCallback, displayId, taskId));
    }

    boolean closeDesktopTask(
            final int displayId,
            final int taskId,
            final int focusTaskId) throws IOException {
        return callServiceForResult(() -> mService.closeDesktopTask(
                mCallback, displayId, taskId, focusTaskId));
    }

    int launchWindowedTask(
            final int displayId,
            final Intent intent,
            final Rect bounds,
            final int densityDpi) throws IOException {
        if (bounds == null || bounds.isEmpty()) {
            throw new IOException("invalid desktop task bounds");
        }
        return callServiceForResult(() -> mService.launchWindowedTask(
                mCallback,
                displayId,
                intent,
                bounds.left,
                bounds.top,
                bounds.right,
                bounds.bottom,
                densityDpi));
    }

    int launchFullscreenTask(
            final int displayId,
            final Intent intent,
            final int densityDpi) throws IOException {
        return callServiceForResult(() -> mService.launchFullscreenTask(
                mCallback, displayId, intent, densityDpi));
    }

    int launchAppShortcut(
            final int displayId,
            final String packageName,
            final String shortcutId,
            final UserHandle user,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final int existingTaskId) throws IOException {
        if (bounds == null) {
            throw new IllegalArgumentException("shortcut bounds are required");
        }
        return callServiceForResult(() -> mService.launchAppShortcut(
                mCallback,
                displayId,
                packageName,
                shortcutId,
                user,
                windowingMode,
                bounds.left,
                bounds.top,
                bounds.right,
                bounds.bottom,
                densityDpi,
                existingTaskId));
    }

    int launchPendingActivity(
            final int displayId,
            final AppLaunchTarget target,
            final PendingIntent pendingIntent,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final int existingTaskId) throws IOException {
        if (target == null || bounds == null) {
            throw new IllegalArgumentException(
                    "pending Activity target and bounds are required");
        }
        final ComponentName expectedComponent = target.activityClassName.isEmpty()
                ? null : ComponentName.createRelative(
                        target.packageName, target.activityClassName);
        return callServiceForResult(() -> mService.launchPendingActivity(
                mCallback,
                displayId,
                target.packageName,
                expectedComponent,
                pendingIntent,
                windowingMode,
                bounds.left,
                bounds.top,
                bounds.right,
                bounds.bottom,
                densityDpi,
                existingTaskId));
    }

    boolean setDesktopTaskDensity(
            final int displayId,
            final int[] taskIds,
            final int densityDpi) throws IOException {
        return callServiceForResult(() -> mService.setDesktopTaskDensity(
                mCallback, displayId, taskIds, densityDpi));
    }

    void launchTaskAction(
            final int displayId,
            final int taskId,
            final Intent intent) throws IOException {
        callService(() -> mService.launchTaskAction(
                mCallback, displayId, taskId, intent));
    }

    void startSelfTestTaskStackGuard(
            final int displayId,
            final int hostTaskId,
            final String stage) throws IOException {
        callService(() -> mService.startSelfTestTaskStackGuard(
                mCallback, displayId, hostTaskId, stage));
    }

    void setSelfTestTaskStackGuardStage(final String stage)
            throws IOException {
        callService(() -> mService.setSelfTestTaskStackGuardStage(
                mCallback, stage));
    }

    SelfTestTaskStackReport stopSelfTestTaskStackGuard()
            throws IOException {
        return callServiceForResult(() ->
                mService.stopSelfTestTaskStackGuard(mCallback));
    }

    TaskWindowSnapshot inspectTaskWindow(
            final int displayId,
            final int taskId) throws IOException {
        return callServiceForResult(() -> mService.inspectTaskWindow(
                mCallback, displayId, taskId));
    }

    void setPhoneTouchpadPreservation(final boolean enabled)
            throws IOException {
        callService(() -> mService.setPhoneTouchpadPreservation(
                mCallback, enabled));
    }

    void setPhoneTouchpadRequested(final boolean requested)
            throws IOException {
        callService(() -> mService.setPhoneTouchpadRequested(
                mCallback, requested));
    }

    void setExternalTaskMigrationProtection(final boolean enabled)
            throws IOException {
        callService(() -> mService.setExternalTaskMigrationProtection(
                mCallback, enabled));
    }

    void refreshTaskCaption(
            final int displayId,
            final int taskId,
            final int sourceId) throws IOException {
        callService(() -> mService.refreshTaskCaption(
                mCallback, displayId, taskId, sourceId));
    }

    boolean isClosed() {
        return mClosed.get();
    }

    @Override
    public void close() {
        if (!mClosed.compareAndSet(false, true)) {
            return;
        }
        unlinkServiceDeath();
        final boolean registered;
        synchronized (this) {
            registered = mRegistered;
            mRegistered = false;
        }
        if (registered) {
            stopRemoteObserver();
        }
    }

    void closeAfterStartFailure() {
        stopRemoteObserver();
        mClosed.set(true);
        unlinkServiceDeath();
    }

    private void callService(final RemoteServiceCall call)
            throws IOException {
        if (mClosed.get()) {
            throw new IOException("task observer is closed");
        }
        try {
            call.run();
        } catch (RemoteException error) {
            serviceDisconnected();
            throw new IOException(
                    "task observer call failed: "
                            + ShellAccess.usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            // A remote method can report an operation-level failure as a
            // RuntimeException while its Binder and observer remain healthy.
            // Only a transport failure should tear down the observer session.
            throw new IOException(
                    "task observer call failed: "
                            + ShellAccess.usefulMessage(error),
                    error);
        }
    }

    private <T> T callServiceForResult(
            final RemoteResultServiceCall<T> call) throws IOException {
        if (mClosed.get()) {
            throw new IOException("task observer is closed");
        }
        try {
            return call.run();
        } catch (RemoteException error) {
            serviceDisconnected();
            throw new IOException(
                    "task observer call failed: "
                            + ShellAccess.usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            // Keep the registered observer after a rejected task operation.
            // Runtime exceptions cross AIDL for ordinary service-side errors;
            // Binder death is reported separately as RemoteException.
            throw new IOException(
                    "task observer call failed: "
                            + ShellAccess.usefulMessage(error),
                    error);
        }
    }

    private void stopRemoteObserver() {
        try {
            mService.stopTaskObserver(mCallback);
        } catch (RemoteException | RuntimeException ignored) {
            // The observer may already have failed or disconnected.
        }
    }

    private void serviceDisconnected() {
        if (!mClosed.compareAndSet(false, true)) {
            return;
        }
        synchronized (this) {
            mRegistered = false;
        }
        unlinkServiceDeath();
        if (mDisconnected != null) {
            mDisconnected.run();
        }
    }

    private synchronized void unlinkServiceDeath() {
        if (!mServiceLinked) {
            return;
        }
        mServiceBinder.unlinkToDeath(mServiceDeathRecipient, 0);
        mServiceLinked = false;
    }

    @FunctionalInterface
    private interface RemoteServiceCall {
        void run() throws RemoteException;
    }

    @FunctionalInterface
    private interface RemoteResultServiceCall<T> {
        T run() throws RemoteException;
    }
}
