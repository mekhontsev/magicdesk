package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.FrameworkTaskSnapshot;
import io.github.mekhontsev.magicdesk.DesktopProcessFailureEvent;

oneway interface ITaskObserverCallback {
    void onTasksChanged() = 1;

    void onImmersiveRequest(
        int taskId, boolean requesting, boolean initialSample,
        boolean foreground) = 2;

    void onTaskGone(int taskId) = 3;

    void onWindowingModeChanged(
        int taskId, int previousMode, int currentMode,
        int previousCaptionSourceId,
        boolean backgroundAppFullscreenReleased,
        boolean systemFullscreenEntry) = 4;

    void onObserverError(String error) = 6;

    void onFreeformBoundsChanged(
        in FrameworkTaskSnapshot previous, in FrameworkTaskSnapshot task) = 7;

    void onInputFocusRefreshRequired(int focusedTaskId) = 8;

    void onPhoneTaskNormalized(int taskId) = 9;

    void onTaskActivityModeCorrected(
        int taskId, String activityName, String restoredMode) = 11;

    void onDesktopProcessFailure(in DesktopProcessFailureEvent failure) = 12;

    void onDesktopTaskOwnershipChanged(
        int displayId, in int[] taskIds) = 13;

    void onSystemDialogVisibilityChanged(
        int displayId, boolean visible) = 14;

    void onSystemShadeVisibilityChanged(
        int displayId, boolean visible) = 18;

    void onTaskRequestedOrientationChanged(
        int taskId, int requestedOrientation) = 15;

    void onTaskFocusChanged(
        int taskId, int displayId, boolean focused) = 16;

    void onDesktopWorkspaceCommandResult(
        long sequence, boolean success, int taskCount, String error) = 17;
}
