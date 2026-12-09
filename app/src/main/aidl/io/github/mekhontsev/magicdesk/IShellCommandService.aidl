package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.DisplayWindowingSnapshot;
import io.github.mekhontsev.magicdesk.DesktopDisplayInfo;
import io.github.mekhontsev.magicdesk.DesktopCompatibilityPolicy;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.UserHandle;
import io.github.mekhontsev.magicdesk.AndroidActivityResolution;
import io.github.mekhontsev.magicdesk.DesktopFileInfo;
import io.github.mekhontsev.magicdesk.DesktopFileInventory;
import io.github.mekhontsev.magicdesk.DesktopWorkspaceCommand;
import io.github.mekhontsev.magicdesk.FrameworkTaskSnapshot;
import io.github.mekhontsev.magicdesk.FrameworkTaskInventory;
import io.github.mekhontsev.magicdesk.IDesktopFolderObserverCallback;
import io.github.mekhontsev.magicdesk.IFileOperationCallback;
import io.github.mekhontsev.magicdesk.IFileSearchCallback;
import io.github.mekhontsev.magicdesk.IShellDirectoryObserverCallback;
import io.github.mekhontsev.magicdesk.IActivityLaunchCallback;
import io.github.mekhontsev.magicdesk.ITaskObserverCallback;
import io.github.mekhontsev.magicdesk.SelfTestTaskStackReport;
import io.github.mekhontsev.magicdesk.ShellFileInfo;
import io.github.mekhontsev.magicdesk.ShellFilePage;
import io.github.mekhontsev.magicdesk.SystemMonitorSnapshot;
import io.github.mekhontsev.magicdesk.TaskWindowSnapshot;
import io.github.mekhontsev.magicdesk.TaskCapture;
import io.github.mekhontsev.magicdesk.BinderPayload;
import io.github.mekhontsev.magicdesk.ShellCommandResult;
import io.github.mekhontsev.magicdesk.StagedAppUpdate;

interface IShellCommandService {
    void destroy() = 16777114;

    int uid() = 1;

    String sourceId() = 4;

    ShellCommandResult execute(String command) = 2;

    String probeCapabilities() = 3;

    void closeStream(long requestId) = 5;

    void writeStream(long requestId, String line) = 6;

    String updateHardwareKeyboardLayout(String mode, String descriptor) = 7;

    ParcelFileDescriptor openHeartbeatStream(
        String command, long requestId, IBinder ownerToken) = 9;

    ParcelFileDescriptor openOwnedStream(
        String command, long requestId, IBinder ownerToken) = 10;

    void startTaskObserver(
        int displayId,
        ITaskObserverCallback callback,
        IActivityLaunchCallback activityLauncher) = 11;

    void configureTaskObserver(
        ITaskObserverCallback callback,
        int displayId,
        int displayLeft,
        int displayTop,
        int displayRight,
        int displayBottom,
        int workLeft,
        int workTop,
        int workRight,
        int workBottom,
        int desktopHostTaskId,
        boolean homeRole,
        in DesktopCompatibilityPolicy compatibility,
        // The title bar and border of framed windows; a title of 0 when Desktop frames none,
        // or -1 while Desktop cannot yet say. See WindowFraming.
        int windowFrameTitle,
        int windowFrameBorder) = 12;

    void stopTaskObserver(ITaskObserverCallback callback) = 14;

    int[] startInputRouting(
        int displayId,
        boolean desktopShortcuts,
        boolean retainShortcutFilter,
        IBinder ownerToken) = 18;

    void refreshInputRouting(IBinder ownerToken) = 19;

    // Moves the owner's routed devices to another display in place (pointer edge crossing).
    void retargetInputRouting(IBinder ownerToken, int displayId) = 168;

    void setInputKeyboardPlacement(IBinder ownerToken, boolean onAppDisplay) = 139;
    void requestInputKeyboard(IBinder ownerToken) = 154;

    // Requests dismissal of the current IME, even when it is shown on another display.
    oneway void requestHideCurrentInputMethod(int originatingDisplayId) = 140;

    void stopInputRouting(IBinder ownerToken) = 20;

    int cleanupInputRouting() = 21;

    // Keeps the Desktop shortcut filter enabled after its session, or restores it now.
    void setShortcutFilterRetained(boolean retained) = 169;

    String[] getOwnedInputPorts() = 22;

    int[] getRoutedKeyboardDeviceIds(int displayId) = 23;

    String startDisplayRecording(
        String physicalDisplayId,
        String outputPath,
        int width,
        int height,
        int bitrateMbps,
        String audioMode,
        IBinder ownerToken) = 24;

    String stopDisplayRecording(IBinder ownerToken) = 25;

    DesktopFileInventory listDesktopFiles() = 26;

    ParcelFileDescriptor openDesktopFile(String relativePath, String mode) = 27;

    DesktopFileInfo createDesktopEntry(String name, boolean directory) = 28;

    DesktopFileInfo renameDesktopEntry(
        String relativePath, String newName) = 29;

    void deleteDesktopEntry(String relativePath) = 30;

    void startDesktopFolderObserver(
        IDesktopFolderObserverCallback callback) = 31;

    void stopDesktopFolderObserver(
        IDesktopFolderObserverCallback callback) = 32;

    DesktopFileInfo getDesktopFileInfo(String relativePath) = 33;

    @nullable BinderPayload readDesktopState() = 42;

    void writeDesktopState(in BinderPayload encodedState) = 43;

    ParcelFileDescriptor openDesktopWallpaper() = 44;

    void writeDesktopWallpaper(in ParcelFileDescriptor source) = 45;

    boolean deleteDesktopWallpaper() = 46;

    void refreshTaskCaption(
        ITaskObserverCallback callback,
        int displayId,
        int taskId,
        int sourceId) = 48;

    ShellFilePage listShellDirectory(
        String absolutePath,
        int offset,
        int limit,
        boolean showHidden,
        int sortMode,
        boolean ascending) = 49;

    ShellFileInfo getShellFileInfo(String absolutePath) = 50;

    ParcelFileDescriptor openShellFile(String absolutePath, String mode) = 51;

    ShellFileInfo createShellEntry(
        String parentPath, String name, boolean directory) = 52;

    ShellFileInfo renameShellEntry(
        String absolutePath, String newName) = 53;

    long startShellFileOperation(
        int operation,
        in String[] sourcePaths,
        String destinationDirectory,
        IFileOperationCallback callback,
        IBinder ownerToken) = 54;

    void cancelShellFileOperation(long operationId) = 55;

    ParcelFileDescriptor openVerifiedShellFile(
        String absolutePath,
        String mode,
        long deviceId,
        long inode,
        boolean followLink) = 56;

    ShellFileInfo createAvailableShellEntry(
        String parentPath, String name, boolean directory) = 57;

    void setPreferredFileHandler(
        String mimeType,
        in String[] candidateComponents,
        String selectedComponent,
        int match) = 58;

    void setExternalTaskMigrationProtection(
        ITaskObserverCallback callback, boolean enabled) = 60;

    boolean restoreFullscreenTask(
        ITaskObserverCallback callback,
        int displayId,
        int taskId,
        int left,
        int top,
        int right,
        int bottom,
        int densityDpi) = 61;

    // Maximizes a desktop window as a captionless MULTI_WINDOW task at the given work area.
    boolean maximizeCaptionlessTask(
        ITaskObserverCallback callback,
        int displayId,
        int taskId,
        int left,
        int top,
        int right,
        int bottom,
        int densityDpi) = 170;

    // Frames a Desktop window with its configured title bar and border at window bounds, or
    // moves and resizes a framed one there.
    boolean frameDesktopWindow(
        ITaskObserverCallback callback,
        int displayId,
        int taskId,
        in Rect bounds) = 171;

    // Returns a framed Desktop window to a freeform window at its window bounds.
    boolean unframeDesktopWindow(
        ITaskObserverCallback callback,
        int displayId,
        int taskId) = 172;

    // Moves a running task of another display into a Desktop that frames its windows, shown in
    // its frame by the transfer itself. Returns the transfer report that the transfer command
    // prints; a surface reference, or null, names the desktop pixel the transfer samples.
    String transferWindowedTask(
        ITaskObserverCallback callback,
        int displayId,
        int taskId,
        int sourceDisplayId,
        in Rect bounds,
        int densityDpi,
        boolean captionless,
        String surfaceReference) = 174;

    void startSelfTestTaskStackGuard(
        ITaskObserverCallback callback,
        int displayId,
        int hostTaskId,
        String stage) = 62;

    void setSelfTestTaskStackGuardStage(
        ITaskObserverCallback callback,
        String stage) = 63;

    SelfTestTaskStackReport stopSelfTestTaskStackGuard(
        ITaskObserverCallback callback) = 64;

    void startShellDirectoryObserver(
        String absolutePath,
        IShellDirectoryObserverCallback callback) = 66;

    void stopShellDirectoryObserver(
        IShellDirectoryObserverCallback callback) = 67;

    long startShellFileSearch(
        String rootPath,
        String query,
        boolean showHidden,
        int maxResults,
        IFileSearchCallback callback,
        IBinder ownerToken) = 68;

    oneway void cancelShellFileSearch(long searchId) = 69;

    SystemMonitorSnapshot readSystemMonitorSnapshot() = 70;

    boolean beginAppFullscreenTask(
        ITaskObserverCallback callback,
        int displayId,
        int taskId,
        int restoreLeft,
        int restoreTop,
        int restoreRight,
        int restoreBottom,
        int densityDpi) = 72;

    int launchWindowedTask(
        ITaskObserverCallback callback,
        int displayId,
        in Intent intent,
        int left,
        int top,
        int right,
        int bottom,
        int densityDpi,
        boolean captionless) = 73;

    int launchDesktopHost(int displayId, String intentUri) = 75;

    boolean closeDesktopTask(
        ITaskObserverCallback callback,
        int displayId,
        int taskId,
        int focusTaskId) = 76;

    void launchTaskAction(
        ITaskObserverCallback callback,
        int displayId,
        int taskId,
        in Intent intent) = 78;

    boolean beginFullscreenTask(
        ITaskObserverCallback callback,
        int displayId,
        int taskId,
        int densityDpi) = 79;

    ParcelFileDescriptor openDisplayCapture(
        String captureSource,
        int left,
        int top,
        int right,
        int bottom,
        int outputWidth,
        int outputHeight) = 82;

    int[] captureDisplayPixels(
        String captureSource,
        in int[] xCoordinates,
        in int[] yCoordinates) = 83;

    boolean injectPointerHoverAt(
        int displayId, int x, int y) = 84;

    boolean injectPointerClickAt(
        int displayId, int x, int y, int button) = 85;

    boolean protectExplicitFullscreenTask(
        ITaskObserverCallback callback,
        int displayId,
        int taskId) = 86;

    void setPhoneTouchpadTask(ITaskObserverCallback callback, int taskId) = 87;

    int launchFullscreenTask(
        ITaskObserverCallback callback,
        int displayId,
        in Intent intent,
        int densityDpi) = 88;

    TaskWindowSnapshot inspectTaskWindow(
        ITaskObserverCallback callback,
        int displayId,
        int taskId) = 89;

    ParcelFileDescriptor openPtyStream(
        String workingDirectory,
        int rows,
        int columns,
        in String[] environment,
        long requestId,
        IBinder ownerToken) = 90;

    void writeStreamBytes(long requestId, in byte[] data) = 91;

    void resizePtyStream(long requestId, int rows, int columns) = 92;

    String getPtyWorkingDirectory(long requestId) = 93;

    String getPtyEndpoint(long requestId) = 94;

    boolean clearTaskObserverConfiguration(
        ITaskObserverCallback callback,
        int expectedDisplayId) = 95;

    boolean concealFullscreenTaskPlanes(
        ITaskObserverCallback callback,
        int displayId) = 96;

    FrameworkTaskInventory readTaskSnapshots(
        int displayId,
        int limit) = 97;

    String getFrameworkRuntimeDiagnostics() = 98;

    void executeDesktopWorkspaceCommand(
        ITaskObserverCallback callback,
        long sequence,
        in DesktopWorkspaceCommand command) = 99;

    void notifyDesktopInputFocusRefreshComplete(
        ITaskObserverCallback callback,
        int taskId) = 100;

    // Returns [observedDisplayId, x, y]; display -1 means unscoped observation.
    int[] observeMousePosition() = 101;

    FrameworkTaskInventory readDiagnosticTaskSnapshots(
        int displayId,
        int limit) = 102;

    String executeAppFunction(
        String packageName,
        String functionIdentifier,
        String parametersJson,
        long timeoutMillis) = 103;

    String searchAppFunctions(
        String searchJson,
        long timeoutMillis) = 104;

    String queryIntentHandlers(String requestJson) = 105;

    AndroidActivityResolution resolveActivity(in Intent intent) = 106;

    ShortcutInfo[] queryAppShortcuts(String packageName) = 107;

    int launchAppShortcut(
        ITaskObserverCallback callback,
        int displayId,
        String packageName,
        String shortcutId,
        in UserHandle user,
        int windowingMode,
        int left,
        int top,
        int right,
        int bottom,
        int densityDpi,
        int existingTaskId) = 108;

    void configureDesktopActivityInput(
        ITaskObserverCallback callback,
        int displayId,
        IBinder activityToken) = 110;

    boolean beginWindowedTask(
        ITaskObserverCallback callback,
        int displayId,
        int taskId,
        int left,
        int top,
        int right,
        int bottom,
        int densityDpi,
        boolean captionless) = 112;

    int prepareDesktopChromeHost(
        ITaskObserverCallback callback,
        int displayId,
        boolean requireTrustedOverlay) = 113;

    int launchPendingActivity(
        ITaskObserverCallback callback,
        int displayId,
        String expectedPackage,
        in ComponentName expectedComponent,
        in PendingIntent pendingIntent,
        int windowingMode,
        int left,
        int top,
        int right,
        int bottom,
        int densityDpi,
        int existingTaskId) = 114;

    void launchActivityOnDisplay(in Intent intent, int displayId, boolean fullscreen, in Rect bounds) = 115;

    boolean setDesktopTaskDensity(
        ITaskObserverCallback callback,
        int displayId,
        in int[] taskIds,
        int densityDpi) = 116;

    void deleteVerifiedShellFile(String absolutePath, long deviceId, long inode) = 117;

    void setDesktopChromeFocusable(
        ITaskObserverCallback callback,
        int displayId,
        int taskId,
        boolean focusable) = 118;

    DisplayWindowingSnapshot readDisplayWindowing(int displayId) = 119;

    void setDisplayWindowing(int displayId, String uniqueId, int mode) = 120;

    DesktopDisplayInfo[] listDesktopDisplays() = 121;

    DesktopDisplayInfo createVirtualDisplay(int width, int height, int densityDpi,
        boolean protectedContent, boolean alwaysUnlocked, IBinder ownerToken) = 122;

    void removeVirtualDisplay(int displayId, String uniqueId, IBinder ownerToken) = 123;

    boolean configureDesktopHomeDelegate(ITaskObserverCallback callback,
        int displayId, int taskId, IBinder activityToken) = 124;

    void initializeFramework(int desktopToggle, String settingError, boolean windowGeometry) = 125;

    ShellFileInfo publishVerifiedShellFile(String source, long deviceId, long inode,
        String target, boolean overwrite) = 126;

    StagedAppUpdate prepareMagicDeskUpdate(in ParcelFileDescriptor apk, String sha256, int userId) = 127;

    void abandonMagicDeskUpdate(int sessionId, int userId) = 128;

    String executeUiAutomation(IBinder ownerToken, String operation, String arguments) = 129;

    void releaseUiAutomation(IBinder ownerToken) = 130;

    void sendActivityOnDisplay(in PendingIntent intent, int displayId, in Rect bounds) = 131;

    PendingIntent getShortcutLaunchIntent(String packageName, String shortcutId) = 132;

    void configureCommandEnvironment(String endpoint, String apk) = 133;
    void moveOrdinaryTask(int taskId, int sourceDisplayId, int targetDisplayId, int userId, in Rect bounds) = 134;
    String captureSecondaryHome(int userId) = 135;
    void claimSecondaryHome(int userId) = 136;
    void restoreSecondaryHome(int userId, String componentName) = 137;
    io.github.mekhontsev.magicdesk.IDisplayViewer openDisplayViewer(
        int sourceDisplayId, String sourceUniqueId, int outputDisplayId,
        String outputUniqueId, boolean direct, IBinder displayOwner, IBinder viewerOwner) = 138;
    boolean canCreateProtectedDisplay() = 141;
    void releaseDesktopTasks(int displayId, in int[] taskIds) = 142;
    String getHardwareKeyboardLayouts() = 143;
    TaskCapture openTaskCapture(int taskId, in Rect region, int maxWidth, int maxHeight) = 144;
    boolean canCreateAlwaysUnlockedDisplay() = 145;
    io.github.mekhontsev.magicdesk.IBackgroundWorkLease acquireBackgroundWork(
        int displayId, String uniqueId, int appUid, long durationMillis,
        boolean keepDisplayAwake, IBinder displayOwner, IBinder owner) = 146;
    void preserveDisplayBrightness(int displayId) = 147;
    io.github.mekhontsev.magicdesk.IInputRegionReceipt observeWindowInputRegion(
        IBinder window, int displayId, in Region region,
        io.github.mekhontsev.magicdesk.IInputRegionCallback callback) = 148;
    void orderHostedSurface(in android.view.SurfaceControl surface,
        in android.view.SurfaceControl relative) = 149;
    void resizeTaskBounds(int displayId, in int[] taskIds, in Rect[] bounds) = 150;
    String getSystemNightMode(int userId) = 151;
    void setSystemNightMode(int userId, String mode) = 152;
    io.github.mekhontsev.magicdesk.SystemCpuSnapshot readSystemCpuSnapshot() = 153;
    io.github.mekhontsev.magicdesk.IUnixEndpoint openUnixEndpoint(String name, int expectedUid, int ioTimeoutMillis,
        io.github.mekhontsev.magicdesk.IUnixConnectionReceiver receiver) = 155;
    boolean getChildProcessMonitoringDefault() = 156;
    String readWindowGeometryDiagnostics(in FrameworkTaskSnapshot[] tasks) = 157;
    boolean normalizeTaskScale(in FrameworkTaskSnapshot expected, float retainedScale) = 158;
    void sendDisplayKeys(int displayId, in int[] keys) = 159;
    BinderPayload readInputSnapshot() = 160;
    int readDisplayDensity(int displayId) = 161;
    void applyDisplayDensity(int displayId, int dpi) = 162;
    FrameworkTaskInventory readTaskInventory(int displayId) = 163;
    @nullable FrameworkTaskSnapshot findLiveTask(int displayId, int taskId) = 164;
    Bundle readSystemControls(int displayId) = 165;
    void setSystemControl(String toggle, boolean enabled) = 166;
    void setDisplayBrightness(int displayId, float brightness) = 167;
    void restoreDesktopWindows(int displayId, in int[] taskIds, in Rect[] bounds) = 173;
    List<Bundle> readWifiNetworks(boolean scan) = 175;
    void connectWifiNetwork(int networkId) = 176;
    List<Bundle> readBluetoothDevices() = 177;
    boolean setBluetoothDeviceConnected(String address, boolean connected) = 178;
}
