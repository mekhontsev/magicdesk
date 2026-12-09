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

final class ShellTaskObserverHandle implements Closeable {
    private final IShellCommandService mService;
    private final ITaskObserverCallback mCallback;
    private final ShellObserverRegistration mRegistration;
    final PhoneTouchpadPreservation phoneTouchpad;

    private ShellTaskObserverHandle(
            final IShellCommandService service,
            final ITaskObserverCallback callback,
            final ShellObserverRegistration registration, int displayId) {
        mService = service;
        mCallback = callback;
        mRegistration = registration;
        phoneTouchpad = new PhoneTouchpadPreservation(
                () -> MagicDeskTouchpadActivity.requestedTaskId(displayId), taskId -> {
                    if (taskId >= 0 || !isClosed())
                        callService(() -> mService.setPhoneTouchpadTask(mCallback, taskId));
                });
    }

    static ShellTaskObserverHandle open(IShellCommandService service, int displayId,
            ITaskObserverCallback callback, IActivityLaunchCallback launcher,
            Runnable disconnected) throws RemoteException {
        return new ShellTaskObserverHandle(service, callback, ShellObserverRegistration.open(
                service.asBinder(), () -> service.startTaskObserver(displayId, callback, launcher),
                () -> service.stopTaskObserver(callback), disconnected), displayId);
    }

    void configure(
            final int displayId,
            final Rect displayBounds,
            final Rect workAreaBounds,
            final int desktopHostTaskId,
            final boolean homeRole,
            final DesktopCompatibilityPolicy compatibility,
            final WindowFraming windowFraming) throws IOException {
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
                desktopHostTaskId, homeRole, compatibility,
                windowFraming.encodedTitle(),
                windowFraming.encodedBorder()));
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

    boolean frameDesktopWindow(
            final int displayId,
            final int taskId,
            final Rect bounds) throws IOException {
        if (bounds == null || bounds.isEmpty()) {
            return false;
        }
        return callServiceForResult(() -> mService.frameDesktopWindow(
                mCallback, displayId, taskId, new Rect(bounds)));
    }

    boolean unframeDesktopWindow(final int displayId, final int taskId) throws IOException {
        return callServiceForResult(() -> mService.unframeDesktopWindow(
                mCallback, displayId, taskId));
    }

    String transferWindowedTask(
            final int displayId,
            final int taskId,
            final int sourceDisplayId,
            final Rect bounds,
            final int densityDpi,
            final boolean captionless,
            final DesktopTransitionSurfaceProbe.Reference surfaceReference) throws IOException {
        if (bounds == null || bounds.isEmpty()) {
            throw new IOException("window transfer requires bounds");
        }
        return callServiceForResult(() -> mService.transferWindowedTask(
                mCallback, displayId, taskId, sourceDisplayId, new Rect(bounds), densityDpi,
                captionless,
                surfaceReference == null ? null : surfaceReference.commandArguments()));
    }

    boolean maximizeCaptionlessTask(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi) throws IOException {
        if (bounds == null || bounds.isEmpty()) {
            return false;
        }
        return callServiceForResult(() -> mService.maximizeCaptionlessTask(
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
            final int densityDpi,
            final boolean captionless) throws IOException {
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
                densityDpi,
                captionless));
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
            final int densityDpi,
            final boolean captionless) throws IOException {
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
                densityDpi,
                captionless));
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
        return mRegistration.isClosed();
    }

    @Override
    public void close() {
        mRegistration.close();
    }

    private void callService(final RemoteServiceCall call)
            throws IOException {
        if (isClosed()) {
            throw new IOException("task observer is closed");
        }
        try {
            call.run();
        } catch (RemoteException | RuntimeException error) {
            throw callFailure(error);
        }
    }

    private <T> T callServiceForResult(
            final RemoteResultServiceCall<T> call) throws IOException {
        if (isClosed()) {
            throw new IOException("task observer is closed");
        }
        try {
            return call.run();
        } catch (RemoteException | RuntimeException error) {
            throw callFailure(error);
        }
    }

    private IOException callFailure(Exception error) {
        if (ShellAccess.isServiceTransportFailure(error)) mRegistration.transportFailed(error);
        return new IOException("task observer call failed: " + ShellAccess.usefulMessage(error), error);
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
