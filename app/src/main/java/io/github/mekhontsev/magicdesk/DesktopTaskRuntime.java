package io.github.mekhontsev.magicdesk;

import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.Rect;
import android.os.IBinder;
import android.os.UserHandle;

import java.io.IOException;
import java.util.List;

/** Task operations owned by the active process runtime. */
interface DesktopTaskRuntime {
    boolean isTaskObserverReady();

    TaskRepository.Snapshot observedTaskSnapshot(int displayId);

    /**
     * Tasks the chrome shows as windows although Android does not report them freeform:
     * captionless windows, and fullscreen windows from a legacy caption's maximize that Desktop
     * is windowing.
     */
    java.util.Set<Integer> windowingTasks(int displayId);

    /**
     * Whether Desktop frames the windows of {@code displayId}, as last configured on the
     * privileged observer, or null before it configures one.
     */
    WindowFraming windowFraming(int displayId);

    int pendingTaskFocus(int displayId);

    void setWindowLayoutPolicy(WindowLayoutPolicy policy, TaskRepository.ActionCallback callback);

    TaskRepository.Snapshot selectDesktopTaskSnapshot(
            int displayId, TaskRepository.Snapshot snapshot);

    int launchWindowedTask(
            int displayId, Intent intent, Rect bounds, int densityDpi)
            throws IOException;

    int launchFullscreenTask(
            int displayId, Intent intent, int densityDpi) throws IOException;

    boolean attachWindowedTask(
            int displayId, int taskId, Rect bounds, int densityDpi)
            throws IOException;

    /**
     * Moves a running task of {@code sourceDisplayId} into this Desktop as a window at window
     * {@code bounds}, which it shows in MagicDesk's frame; only while Desktop frames windows.
     * Returns the transfer's report, with the surface observation that {@code surfaceReference}
     * asks for, or none.
     */
    String transferWindowedTask(
            int displayId,
            int taskId,
            int sourceDisplayId,
            Rect bounds,
            DesktopTransitionSurfaceProbe.Reference surfaceReference,
            int densityDpi) throws IOException;

    boolean attachFullscreenTask(
            int displayId, int taskId, int densityDpi) throws IOException;

    int launchAppShortcut(
            int displayId,
            String packageName,
            String shortcutId,
            UserHandle user,
            int windowingMode,
            Rect bounds,
            int densityDpi,
            int existingTaskId) throws IOException;

    int launchPendingActivity(
            int displayId,
            AppLaunchTarget target,
            PendingIntent pendingIntent,
            int windowingMode,
            Rect bounds,
            int densityDpi,
            int existingTaskId) throws IOException;

    boolean applyAppPresentation(
            AppIdentity application,
            int densityDpi,
            TaskRepository.ActionCallback callback);

    void noteTaskLaunchFocus(int displayId, int taskId);

    void launchTaskAction(
            int displayId, int taskId, Intent intent) throws IOException;

    boolean closeTask(
            TaskRepository.TaskEntry task,
            TaskRepository.ActionCallback callback);

    boolean makeTaskFullscreen(
            TaskRepository.TaskEntry task,
            TaskRepository.ActionCallback callback);

    List<TaskRepository.TaskEntry> getVisibleFreeformTasks(int displayId);

    List<TaskRepository.TaskEntry> getLastVisibleFreeformTasks(int displayId);

    Boolean hasVisibleAppTaskSnapshot(int displayId);

    DesktopDisplayTaskState.Capture beginFullscreenTransition(
            int displayId,
            List<TaskRepository.TaskEntry> visibleTasks,
            int excludedTaskId);

    void forgetVisibleFreeformTasks(int displayId);

    void focusDesktopTask(
            int displayId,
            int taskId,
            TaskRepository.ActionCallback callback);

    void showDesktop(
            int displayId,
            int desktopHostTaskId,
            TaskRepository.ActionCallback callback);

    void presentDesktopWorkspace(
            int displayId,
            int desktopHostTaskId,
            TaskRepository.ActionCallback callback);

    void restoreShowDesktopWorkspace(
            int displayId,
            int desktopHostTaskId,
            TaskRepository.ActionCallback callback);

    void toggleShowDesktopWorkspace(
            int displayId,
            int desktopHostTaskId,
            TaskRepository.ActionCallback callback);

    void restoreDesktopWorkspace(
            int displayId,
            List<Integer> backToFrontTaskIds,
            TaskRepository.ActionCallback callback);

    void toggleTaskbarTask(
            int displayId,
            int taskId,
            TaskRepository.ActionCallback callback);

    boolean handleActiveTaskShortcut(DesktopWindowAction shortcut);

    void concealTask(int displayId, int taskId, TaskRepository.ActionCallback callback);

    boolean isTaskConcealed(int displayId, int taskId);

    boolean arrangeTask(int taskId, DesktopWindowAction shortcut);

    void setMaximized(int displayId, int taskId, io.github.mekhontsev.magicdesk.hosted.HostedMaximization maximized, TaskRepository.ActionCallback callback);

    void setWindowBounds(
            int displayId,
            int taskId,
            Rect bounds,
            TaskRepository.ActionCallback callback);

    void noteManualFreeformTransition(int taskId);

    void beginExplicitWindowedLaunch(int taskId);

    boolean protectExplicitFullscreenTask(int displayId, int taskId);

    java.io.Closeable preservePhoneTouchpad();

    void syncPhoneTouchpadRequest(int displayId);

    void configureDesktopActivityInput(int displayId, IBinder activityToken);

    void configureDesktopHomeDelegate(int displayId, int taskId,
            IBinder activityToken, TaskRepository.ActionCallback callback);

    void prepareDesktopChromeHost(
            int displayId, boolean requireTrustedOverlay, TaskRepository.ActionCallback callback);

    void setDesktopChromeFocusable(int displayId, int taskId,
            boolean focusable, TaskRepository.ActionCallback callback);

    boolean disableExternalTaskMigrationProtection();

    boolean dismissTransientActivity();

    boolean sendSystemBack();

    void backToTask(int displayId, int taskId, TaskRepository.ActionCallback callback);

    boolean startSelfTestTaskStackGuard(
            int displayId, int hostTaskId, String stage);

    void setSelfTestTaskStackGuardStage(String stage);

    SelfTestTaskStackReport stopSelfTestTaskStackGuard();

    TaskWindowSnapshot inspectTaskWindow(int displayId, int taskId);
}
