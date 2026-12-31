package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.IOException;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicLong;

public final class ShellAccess {
    static final int ROOT_UID = 0;
    static final int SHELL_UID = 2000;
    private static final AtomicLong NEXT_STREAM_ID =
            new AtomicLong();
    private static final Set<StateListener> STATE_LISTENERS =
            new CopyOnWriteArraySet<>();

    private static final ShellServiceConnection SERVICE_CONNECTION =
            new ShellServiceConnection(() -> {
                // A new command process requires reconciliation even when its launcher stayed ready.
                publish(inspectNow(), true);
            });
    private static boolean sInitialized;
    private static volatile Snapshot sSnapshot = Snapshot.unavailable(
            ShellBackend.SHIZUKU, false, "Privileged service is not initialized");

    interface StateListener {
        void onShellStateChanged(Snapshot snapshot);
    }

    private ShellAccess() {
    }

    static void initialize() {
        synchronized (ShellAccess.class) {
            if (sInitialized) {
                return;
            }
            sInitialized = true;
        }
        ShellServiceLauncher.current().initialize(ShellAccess::refresh, () -> {
            clearService();
            refresh();
        });
        refresh();
    }

    public static boolean isReady() {
        return sSnapshot.isReady();
    }

    static IInputRegionReceipt observeWindowInputRegion(IBinder window, int displayId,
            android.graphics.Region region, IInputRegionCallback callback) throws IOException {
        try { return requireService().observeWindowInputRegion(window, displayId, region, callback); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Window input region acknowledgement failed: " + usefulMessage(error), error);
        }
    }

    public static String statusLabel() {
        return isReady() ? "ready" : "unavailable";
    }

    static void orderHostedSurface(android.view.SurfaceControl surface,
            android.view.SurfaceControl relative) throws IOException {
        try { requireService().orderHostedSurface(surface, relative); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Hosted surface ordering failed: " + usefulMessage(error), error);
        }
    }

    static void resume() {
        if (SERVICE_CONNECTION.resume()) {
            ShellServiceLauncher.current().requestPermission();
            refresh();
        }
    }

    static Snapshot currentSnapshot() {
        return sSnapshot;
    }

    static PlatformWindowingDriver.ScalePolicy windowScalePolicy() {
        return SERVICE_CONNECTION.scalePolicy();
    }

    static void addStateListener(final StateListener listener) {
        if (listener == null) {
            return;
        }
        boolean added = STATE_LISTENERS.add(listener);
        try {
            listener.onShellStateChanged(sSnapshot);
        } catch (RuntimeException | Error failure) {
            if (added) STATE_LISTENERS.remove(listener);
            throw failure;
        }
    }

    static void removeStateListener(final StateListener listener) {
        STATE_LISTENERS.remove(listener);
    }

    static Snapshot refresh() {
        SERVICE_CONNECTION.connect();
        return publish(inspectNow());
    }

    private static Snapshot inspectNow() {
        return SERVICE_CONNECTION.snapshot(ShellServiceLauncher.current().inspect());
    }

    static int connectAndGetUid() throws IOException {
        try {
            return requireService().uid();
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Shell command service failed: "
                    + usefulMessage(error), error);
        }
    }

    static boolean isSupportedServiceUid(final int uid) {
        return uid == SHELL_UID || uid == ROOT_UID;
    }

    public static String run(final String command) throws IOException {
        return executeCommand(command).successfulOutput();
    }

    static int launchDesktopHost(
            final int displayId,
            final Intent intent) throws IOException {
        if (displayId < 0 || intent == null || intent.getComponent() == null) {
            throw new IOException("invalid desktop host launch");
        }
        try {
            return requireService().launchDesktopHost(
                    displayId,
                    intent.toUri(Intent.URI_INTENT_SCHEME));
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "desktop host launch failed: " + usefulMessage(error),
                    error);
        }
    }

    static int readDisplayDensity(int displayId) throws IOException {
        try {
            return requireService().readDisplayDensity(displayId);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("display density read failed: " + usefulMessage(error), error);
        }
    }

    static int readPhoneDensityOverride(String stored) throws IOException {
        try { return requireService().readPhoneDensityOverride(stored); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("phone density read failed: " + usefulMessage(error), error);
        }
    }

    static void applyDisplayDensity(int displayId, int dpi) throws IOException {
        try {
            requireService().applyDisplayDensity(displayId, dpi);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("display density change failed: " + usefulMessage(error), error);
        }
    }

    static DisplayWindowingSnapshot readDisplayWindowing(final int displayId)
            throws IOException {
        try {
            return requireService().readDisplayWindowing(displayId);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("display mode read failed: " + usefulMessage(error), error);
        }
    }

    static void setDisplayWindowing(
            final int displayId, final String uniqueId, final int mode) throws IOException {
        try {
            requireService().setDisplayWindowing(displayId, uniqueId, mode);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("display mode write failed: " + usefulMessage(error), error);
        }
    }

    public static ShellCommandResult executeCommand(final String command) throws IOException {
        try {
            final ShellCommandResult result = requireCommandService().execute(command);
            if (result == null) throw new IOException("Shell command service returned no result");
            return result;
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Shell command service failed: "
                    + usefulMessage(error), error);
        }
    }

    static String readInputSnapshot() throws IOException {
        try {
            final BinderPayload snapshot = requireService().readInputSnapshot();
            if (snapshot == null) throw new IOException("input snapshot unavailable");
            return snapshot.text();
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("input snapshot failed: " + usefulMessage(error), error);
        }
    }

    static String probeCapabilities() throws IOException {
        try {
            final String report = requireService().probeCapabilities();
            if (report == null || report.isEmpty()) {
                throw new IOException("Shell capability probe returned no report");
            }
            return report;
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Shell capability probe failed: "
                    + usefulMessage(error), error);
        }
    }

    static String executeAppFunction(
            final String packageName,
            final String functionIdentifier,
            final String parametersJson,
            final long timeoutMillis) throws IOException {
        try {
            return requireService().executeAppFunction(
                    packageName,
                    functionIdentifier,
                    parametersJson,
                    timeoutMillis);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("App Function execution failed: "
                    + usefulMessage(error), error);
        }
    }

    static String searchAppFunctions(
            final String searchJson,
            final long timeoutMillis) throws IOException {
        try {
            return requireService().searchAppFunctions(
                    searchJson, timeoutMillis);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("App Function discovery failed: "
                    + usefulMessage(error), error);
        }
    }

    static String queryIntentHandlers(final String requestJson)
            throws IOException {
        try {
            return requireService().queryIntentHandlers(requestJson);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Android Intent discovery failed: "
                    + usefulMessage(error), error);
        }
    }

    static String captureSecondaryHome(final int userId) throws IOException {
        try {
            return requireService().captureSecondaryHome(userId);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("SECONDARY_HOME resolution failed: " + usefulMessage(error), error);
        }
    }

    static void claimSecondaryHome(final int userId) throws IOException {
        try {
            requireService().claimSecondaryHome(userId);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("SECONDARY_HOME selection failed: " + usefulMessage(error), error);
        }
    }

    static void restoreSecondaryHome(final int userId, final String componentName) throws IOException {
        try {
            requireService().restoreSecondaryHome(userId, componentName);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("SECONDARY_HOME restoration failed: " + usefulMessage(error), error);
        }
    }

    static AndroidActivityResolution resolveActivity(final Intent intent)
            throws IOException {
        try {
            return requireService().resolveActivity(intent);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Android Activity resolution failed: "
                    + usefulMessage(error), error);
        }
    }

    static void launchActivityOnDisplay(
            final Intent intent,
            final int displayId) throws IOException {
        launchActivityOnDisplay(intent, displayId, false);
    }

    static void launchActivityOnDisplay(final Intent intent, final int displayId,
            final boolean fullscreen) throws IOException {
        launchActivityOnDisplay(intent, displayId, fullscreen, null);
    }

    static void launchActivityOnDisplay(final Intent intent, final int displayId,
            final boolean fullscreen, final Rect bounds) throws IOException {
        try {
            requireService().launchActivityOnDisplay(intent, displayId, fullscreen, bounds);
        } catch (SecurityException denied) {
            throw new DisplayActivityDeniedException(denied);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Android Activity launch failed: "
                    + usefulMessage(error), error);
        }
    }

    static void sendActivityOnDisplay(final android.app.PendingIntent intent, final int displayId,
            final Rect bounds) throws IOException {
        try {
            requireService().sendActivityOnDisplay(intent, displayId, bounds);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Android pending Activity launch failed: "
                    + usefulMessage(error), error);
        }
    }

    static void releaseDesktopTasks(final int displayId, final int[] taskIds) throws IOException {
        try { requireService().releaseDesktopTasks(displayId, taskIds); }
        catch (android.os.RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("could not release desktop tasks: " + usefulMessage(error), error);
        }
    }

    static void moveOrdinaryTask(final TaskRepository.TaskEntry task, final int displayId)
            throws IOException {
        moveOrdinaryTask(task, displayId, null);
    }

    static void moveOrdinaryTask(final TaskRepository.TaskEntry task, final int displayId,
            final Rect bounds) throws IOException {
        try {
            requireService().moveOrdinaryTask(task.taskId, task.displayId, displayId, task.userId, bounds);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("task transfer failed: " + usefulMessage(error), error);
        }
    }

    static void launchShortcutOnDisplay(String packageName, String shortcutId, int displayId, Rect bounds)
            throws IOException {
        try {
            requireService().launchShortcutOnDisplay(packageName, shortcutId, displayId, bounds);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Android shortcut launch failed: "
                    + usefulMessage(error), error);
        }
    }

    static ShortcutInfo[] queryAppShortcuts(final String packageName)
            throws IOException {
        try {
            return requireService().queryAppShortcuts(packageName);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "shortcut query failed: " + usefulMessage(error), error);
        }
    }

    static SystemCpuSnapshot readSystemCpuSnapshot() throws IOException {
        try {
            SystemCpuSnapshot snapshot = requireService().readSystemCpuSnapshot();
            return snapshot == null ? SystemCpuSnapshot.UNKNOWN : snapshot;
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Shell CPU counters unavailable: " + usefulMessage(error), error);
        }
    }

    static SystemMonitorSnapshot readSystemMonitorSnapshot() throws IOException {
        try {
            final SystemMonitorSnapshot snapshot = requireService()
                    .readSystemMonitorSnapshot();
            if (snapshot == null) {
                throw new IOException(
                        "Shell service returned no system snapshot");
            }
            return snapshot;
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Shell system monitor failed: "
                    + usefulMessage(error), error);
        }
    }

    static ParcelFileDescriptor openDisplayCapture(
            final DisplayCaptureSource source,
            final Rect crop,
            final int outputWidth,
            final int outputHeight, String baseline, boolean metadataOnly) throws IOException {
        if (source == null || crop == null) {
            throw new IllegalArgumentException("display capture is required");
        }
        try {
            final ParcelFileDescriptor descriptor = requireService()
                    .openDisplayCapture(
                            source.commandArgument(),
                            crop.left,
                            crop.top,
                            crop.right,
                            crop.bottom,
                            outputWidth,
                            outputHeight, baseline, metadataOnly);
            if (descriptor == null) {
                throw new IOException(
                        "shell service returned no display capture");
            }
            return descriptor;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "display capture failed: " + usefulMessage(error), error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "display capture failed: " + usefulMessage(error), error);
        }
    }

    /** Opens a fresh task frame; a positive maximum scales the PNG down to fit it. */
    static TaskCapture openTaskCapture(final int taskId, final Rect crop,
            final int maxWidth, final int maxHeight, String baseline, boolean metadataOnly) throws IOException {
        try {
            final TaskCapture capture = requireService().openTaskCapture(
                    taskId, crop, maxWidth, maxHeight, baseline, metadataOnly);
            if (capture == null) throw new IOException("shell service returned no task capture");
            return capture;
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException("task capture failed: " + usefulMessage(error), error);
        } catch (RuntimeException error) {
            throw new IOException(usefulMessage(error), error);
        }
    }

    static int captureDisplayPixel(final DisplayCaptureSource source, final int x, final int y)
            throws IOException {
        return captureDisplayPixels(source, new int[]{x}, new int[]{y})[0];
    }

    static int[] captureDisplayPixels(
            final DisplayCaptureSource source,
            final int[] xCoordinates,
            final int[] yCoordinates) throws IOException {
        if (source == null) {
            throw new IllegalArgumentException("display capture is required");
        }
        try {
            final int[] pixels = requireService().captureDisplayPixels(
                    source.commandArgument(), xCoordinates, yCoordinates);
            if (pixels == null || pixels.length != xCoordinates.length) {
                throw new IOException(
                        "shell service returned invalid pixel data");
            }
            return pixels;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "display pixel capture failed: "
                            + usefulMessage(error), error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "display pixel capture failed: "
                            + usefulMessage(error), error);
        }
    }

    static HardwareKeyboardLayouts.Selection updateHardwareKeyboardLayout(final String mode, final String descriptor)
            throws IOException {
        try {
            return HardwareKeyboardLayouts.Selection.fromJson(requireService().updateHardwareKeyboardLayout(mode, descriptor));
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException("Shell keyboard layout update failed: " + usefulMessage(error), error);
        } catch (org.json.JSONException | RuntimeException error) {
            throw new IOException("Shell keyboard layout update failed: " + usefulMessage(error), error);
        }
    }

    static HardwareKeyboardLayouts getHardwareKeyboardLayouts() throws IOException {
        try {
            return HardwareKeyboardLayouts.fromJson(requireService().getHardwareKeyboardLayouts());
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException("Cannot read hardware keyboard layouts", error);
        } catch (org.json.JSONException | RuntimeException error) {
            throw new IOException("Cannot read hardware keyboard layouts: " + usefulMessage(error), error);
        }
    }

    static boolean requestHideCurrentInputMethod(final int originatingDisplayId) {
        if (!isReady() || originatingDisplayId < 0) {
            return false;
        }
        final IShellCommandService service = connectedServiceOrConnect();
        if (service == null) {
            return false;
        }
        try {
            service.requestHideCurrentInputMethod(originatingDisplayId);
            return true;
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            return false;
        }
    }

    static boolean injectPointerHoverAt(
            final int displayId,
            final int x,
            final int y) {
        if (!isReady() || displayId < 0) {
            return false;
        }
        final IShellCommandService service = connectedServiceOrConnect();
        if (service == null) {
            return false;
        }
        try {
            return service.injectPointerHoverAt(displayId, x, y);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            return false;
        }
    }

    static boolean injectPointerClickAt(
            final int displayId,
            final int x,
            final int y,
            final int button) {
        if (!isReady() || displayId < 0) {
            return false;
        }
        final IShellCommandService service = connectedServiceOrConnect();
        if (service == null) {
            return false;
        }
        try {
            return service.injectPointerClickAt(
                    displayId, x, y, button);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            return false;
        }
    }

    static PointerPosition observeMousePosition() {
        if (!isReady()) {
            return null;
        }
        final IShellCommandService service = connectedServiceOrConnect();
        if (service == null) {
            return null;
        }
        try {
            final int[] position = service.observeMousePosition();
            return position != null && position.length == 3
                    ? new PointerPosition(position[0], position[1], position[2]) : null;
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            return null;
        }
    }

    static DesktopFileInfo[] listDesktopFiles() throws IOException {
        try {
            final DesktopFileInventory inventory = requireService().listDesktopFiles();
            if (inventory == null) throw new IOException("Shell returned no desktop directory listing");
            return inventory.files;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell desktop directory read failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell desktop directory read failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static ParcelFileDescriptor openDesktopFile(final String relativePath)
            throws IOException {
        return openDesktopFile(relativePath, "r");
    }

    static ParcelFileDescriptor openDesktopFile(
            final String relativePath, final String mode) throws IOException {
        try {
            final ParcelFileDescriptor descriptor =
                    requireService().openDesktopFile(relativePath, mode);
            if (descriptor == null) {
                throw new IOException(
                        "Shell command service returned no desktop file");
            }
            return descriptor;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell desktop file open failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell desktop file open failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static DesktopFileInfo getDesktopFileInfo(final String relativePath)
            throws IOException {
        try {
            final DesktopFileInfo file = requireService()
                    .getDesktopFileInfo(relativePath);
            if (file == null) {
                throw new IOException(
                        "Shell command service returned no desktop entry");
            }
            return file;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell desktop entry read failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell desktop entry read failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static DesktopFileInfo createDesktopEntry(
            final String name, final boolean directory) throws IOException {
        try {
            final DesktopFileInfo file = requireService()
                    .createDesktopEntry(name, directory);
            if (file == null) {
                throw new IOException(
                        "Shell command service returned no desktop entry");
            }
            return file;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell desktop entry creation failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell desktop entry creation failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static DesktopFileInfo renameDesktopEntry(
            final String relativePath, final String newName)
            throws IOException {
        try {
            final DesktopFileInfo file = requireService()
                    .renameDesktopEntry(relativePath, newName);
            if (file == null) {
                throw new IOException(
                        "Shell command service returned no desktop entry");
            }
            return file;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell desktop entry rename failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell desktop entry rename failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static void deleteDesktopEntry(final String relativePath)
            throws IOException {
        try {
            requireService().deleteDesktopEntry(relativePath);
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell desktop entry deletion failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell desktop entry deletion failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static ShellFilePage listShellDirectory(
            final String absolutePath,
            final int offset,
            final int limit,
            final boolean showHidden,
            final int sortMode,
            final boolean ascending) throws IOException {
        try {
            final ShellFilePage page = requireService().listShellDirectory(
                    absolutePath,
                    offset,
                    limit,
                    showHidden,
                    sortMode,
                    ascending);
            if (page == null) {
                throw new IOException(
                        "Shell command service returned no file page");
            }
            return page;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("directory read", error);
        } catch (RuntimeException error) {
            throw shellFileFailure("directory read", error);
        }
    }

    static ShellFileInfo getShellFileInfo(final String absolutePath)
            throws IOException {
        return getShellFileInfo(absolutePath, null);
    }

    private static IShellCommandService fileService(Integer uid) throws IOException {
        return uid == null ? requireService() : SERVICE_CONNECTION.requireConnectedUid(uid);
    }

    static ShellFileInfo getShellFileInfo(String absolutePath, Integer uid) throws IOException {
        try {
            final ShellFileInfo info = fileService(uid)
                    .getShellFileInfo(absolutePath);
            if (info == null) {
                throw new IOException(
                        "Shell command service returned no file info");
            }
            return info;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("file info", error);
        } catch (RuntimeException error) {
            throw shellFileFailure("file info", error);
        }
    }

    static IUnixEndpoint openExecutorEndpoint(String name, int executorUid, int ioTimeoutMillis, IUnixConnectionReceiver receiver) throws IOException {
        try {
            var endpoint = SERVICE_CONNECTION.requireConnectedUid(executorUid)
                    .openUnixEndpoint(name, executorUid, ioTimeoutMillis, false, receiver);
            if (endpoint == null) throw new IOException("Shell service returned no Unix endpoint");
            return endpoint;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException("Unix endpoint service failed", error);
        } catch (RuntimeException error) {
            throw new IOException("Cannot open Unix endpoint", error);
        }
    }

    static ParcelFileDescriptor openShellFile(
            final String absolutePath, final String mode) throws IOException {
        try {
            final ParcelFileDescriptor descriptor = requireService()
                    .openShellFile(absolutePath, mode);
            if (descriptor == null) {
                throw new IOException(
                        "Shell command service returned no file");
            }
            return descriptor;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("file open", error);
        } catch (RuntimeException error) {
            throw shellFileFailure("file open", error);
        }
    }

    static ParcelFileDescriptor openVerifiedShellFile(
            final ShellFileInfo info, final String mode) throws IOException {
        if (info == null) {
            throw new IOException("missing file grant");
        }
        return openVerifiedShellFile(info.absolutePath, mode, info.deviceId, info.inode, info.symbolicLink);
    }

    static ParcelFileDescriptor openVerifiedShellFile(String path, String mode, long device, long inode,
            boolean followLink) throws IOException {
        return openVerifiedShellFile(path, mode, device, inode, followLink, null);
    }

    static ParcelFileDescriptor openVerifiedShellFile(String path, String mode, long device, long inode,
            boolean followLink, Integer uid) throws IOException {
        try {
            final ParcelFileDescriptor descriptor = fileService(uid)
                    .openVerifiedShellFile(path, mode, device, inode, followLink);
            if (descriptor == null) {
                throw new IOException(
                        "Shell command service returned no verified file");
            }
            return descriptor;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("verified file open", error);
        } catch (RuntimeException error) {
            throw shellFileFailure("verified file open", error);
        }
    }

    static ShellFileInfo createShellEntry(
            final String parentPath,
            final String name,
            final boolean directory) throws IOException {
        try {
            final ShellFileInfo info = requireService().createShellEntry(
                    parentPath, name, directory);
            if (info == null) {
                throw new IOException(
                        "Shell command service returned no created entry");
            }
            return info;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("entry creation", error);
        } catch (RuntimeException error) {
            throw shellFileFailure("entry creation", error);
        }
    }

    static ShellFileCreation beginShellFileCreation(
            final String parentPath, final String name) throws IOException {
        return beginShellFileCreation(parentPath, name, null);
    }

    static ShellFileCreation beginShellFileCreation(String parent, String name, Integer uid) throws IOException {
        return new ShellFileCreation(fileService(uid), parent, name);
    }

    static ShellFileInfo publishVerifiedShellFile(final String path, final long device, final long inode,
            final String target, final boolean overwrite, Integer uid) throws IOException {
        try {
            return fileService(uid).publishVerifiedShellFile(path, device, inode, target, overwrite);
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("file publish", error);
        } catch (RuntimeException error) {
            throw shellFileFailure("file publish", error);
        }
    }

    static StagedAppUpdate prepareMagicDeskUpdate(ParcelFileDescriptor apk, String sha256, int userId) throws IOException {
        try {
            return requireService().prepareMagicDeskUpdate(apk, sha256, userId);
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("app update", error);
        } catch (RuntimeException error) { throw shellFileFailure("app update", error); }
    }

    static void abandonMagicDeskUpdate(int sessionId, int userId) throws IOException {
        try { requireService().abandonMagicDeskUpdate(sessionId, userId); }
        catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("update cleanup", error);
        } catch (RuntimeException error) { throw shellFileFailure("update cleanup", error); }
    }

    static void deleteVerifiedShellFile(final ShellFileInfo file) throws IOException {
        deleteVerifiedShellFile(file.absolutePath, file.deviceId, file.inode);
    }

    static void deleteVerifiedShellFile(final String path, final long deviceId,
            final long inode) throws IOException {
        deleteVerifiedShellFile(path, deviceId, inode, null);
    }

    static void deleteVerifiedShellFile(String path, long deviceId, long inode, Integer uid) throws IOException {
        try {
            fileService(uid).deleteVerifiedShellFile(path, deviceId, inode);
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("file cleanup", error);
        } catch (RuntimeException error) {
            throw shellFileFailure("file cleanup", error);
        }
    }

    static ShellFileInfo renameShellEntry(
            final String absolutePath, final String newName)
            throws IOException {
        try {
            final ShellFileInfo info = requireService().renameShellEntry(
                    absolutePath, newName);
            if (info == null) {
                throw new IOException(
                        "Shell command service returned no renamed entry");
            }
            return info;
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("entry rename", error);
        } catch (RuntimeException error) {
            throw shellFileFailure("entry rename", error);
        }
    }

    static ShellFileOperationHandle startShellFileOperation(
            final int operation,
            final String[] sourcePaths,
            final String destinationDirectory,
            final IFileOperationCallback callback,
            final IBinder ownerToken) throws IOException {
        try {
            final IShellCommandService service = requireService();
            return new ShellFileOperationHandle(service.startShellFileOperation(
                    operation,
                    sourcePaths,
                    destinationDirectory,
                    callback,
                    ownerToken), service);
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("operation start", error);
        } catch (RuntimeException error) {
            throw shellFileFailure("operation start", error);
        }
    }

    static ShellObserverRegistration openShellDirectoryObserver(
            final String absolutePath,
            final IShellDirectoryObserverCallback callback,
            final Runnable disconnected) throws IOException {
        if (callback == null) {
            throw new IOException("missing directory observer callback");
        }
        final IShellCommandService service = requireService();
        try {
            return ShellObserverRegistration.open(service.asBinder(),
                    () -> service.startShellDirectoryObserver(absolutePath, callback),
                    () -> service.stopShellDirectoryObserver(callback), disconnected);
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("directory observer", error);
        } catch (RuntimeException error) {
            throw shellFileFailure("directory observer", error);
        }
    }

    static ShellFileSearchHandle startShellFileSearch(
            final String rootPath,
            final String query,
            final boolean showHidden,
            final int maxResults,
            final IFileSearchCallback callback,
            final IBinder ownerToken) throws IOException {
        try {
            final IShellCommandService service = requireService();
            return new ShellFileSearchHandle(service.startShellFileSearch(
                    rootPath,
                    query,
                    showHidden,
                    maxResults,
                    callback,
                    ownerToken), service);
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw shellFileFailure("search start", error);
        } catch (RuntimeException error) {
            throw shellFileFailure("search start", error);
        }
    }

    private static IOException shellFileFailure(
            final String action, final Throwable error) {
        return new IOException(
                "Shell filesystem " + action + " failed: "
                        + usefulMessage(error),
                error);
    }

    static ShellObserverRegistration openDesktopFolderObserver(
            final IDesktopFolderObserverCallback callback,
            final Runnable disconnected) throws IOException {
        if (callback == null) {
            throw new IOException("missing desktop folder callback");
        }
        final IShellCommandService service = requireService();
        try {
            return ShellObserverRegistration.open(service.asBinder(),
                    () -> service.startDesktopFolderObserver(callback),
                    () -> service.stopDesktopFolderObserver(callback), disconnected);
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell desktop folder observer failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell desktop folder observer failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static String readDesktopState() throws IOException {
        try {
            final BinderPayload state = requireService().readDesktopState();
            return state == null ? null : state.text();
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell desktop state read failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell desktop state read failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static void resizeTaskBounds(int displayId, int taskId, android.graphics.Rect bounds) throws IOException {
        resizeTaskBounds(displayId, new int[] {taskId}, new android.graphics.Rect[] {bounds});
    }

    static boolean normalizeTaskScale(FrameworkTaskSnapshot expected, float retainedScale) throws IOException {
        try { return requireService().normalizeTaskScale(expected, retainedScale); }
        catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException("Native window resize failed: " + usefulMessage(error), error);
        } catch (RuntimeException error) {
            throw new IOException("Native window resize failed: " + usefulMessage(error), error);
        }
    }

    static void resizeTaskBounds(int displayId, int[] taskIds, android.graphics.Rect[] bounds) throws IOException {
        TaskWindowingCommand.validateGeometry(displayId, taskIds, bounds);
        try { requireService().resizeTaskBounds(displayId, taskIds, bounds); }
        catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException("Task bounds change failed: " + usefulMessage(error), error);
        } catch (RuntimeException error) {
            throw new IOException("Task bounds change failed: " + usefulMessage(error), error);
        }
    }

    static FrameworkTaskSnapshot[] readTaskSnapshots(
            final int displayId,
            final int limit) throws IOException {
        try {
            return requireTasks(requireService().readTaskSnapshots(displayId, limit));
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell task snapshot read failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell task snapshot read failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static FrameworkTaskSnapshot[] readTaskInventory(int displayId) throws IOException {
        try {
            return requireTasks(requireService().readTaskInventory(displayId));
        } catch (RemoteException | RuntimeException error) {
            if (error instanceof RemoteException) handleServiceFailure(error);
            throw new IOException("Could not read framework task inventory: " + usefulMessage(error), error);
        }
    }

    private static FrameworkTaskSnapshot[] requireTasks(FrameworkTaskInventory inventory) throws IOException {
        if (inventory == null) throw new IOException("Missing framework task inventory");
        return inventory.tasks;
    }

    static boolean closeApplicationTask(TaskRepository.TaskEntry task) throws IOException {
        try {
            return requireService().closeApplicationTask(
                    task.displayId, task.taskId, task.userId, task.packageName);
        } catch (RemoteException | RuntimeException error) {
            if (error instanceof RemoteException) handleServiceFailure(error);
            throw new IOException("Could not close task: " + usefulMessage(error), error);
        }
    }

    static FrameworkTaskSnapshot findLiveTask(int displayId, int taskId) throws IOException {
        try {
            return requireService().findLiveTask(displayId, taskId);
        } catch (RemoteException | RuntimeException error) {
            if (error instanceof RemoteException) handleServiceFailure(error);
            throw new IOException("Could not resolve framework task: " + usefulMessage(error), error);
        }
    }

    static FrameworkTaskSnapshot[] readDiagnosticTaskSnapshots(
            final int displayId,
            final int limit) throws IOException {
        try {
            return requireTasks(requireService().readDiagnosticTaskSnapshots(displayId, limit));
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell diagnostic task snapshot read failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell diagnostic task snapshot read failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static String readWindowGeometryDiagnostics(final FrameworkTaskSnapshot[] tasks) throws IOException {
        try {
            return requireService().readWindowGeometryDiagnostics(tasks);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Window geometry diagnostics failed: " + usefulMessage(error), error);
        }
    }

    static String frameworkRuntimeDiagnostics() throws IOException {
        try {
            return requireService().getFrameworkRuntimeDiagnostics();
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "framework runtime diagnostics failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "framework runtime diagnostics failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static void writeDesktopState(final String encodedState)
            throws IOException {
        try {
            requireService().writeDesktopState(BinderPayload.fromText(encodedState));
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell desktop state write failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell desktop state write failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static ParcelFileDescriptor openDesktopWallpaper() throws IOException {
        try {
            return requireService().openDesktopWallpaper();
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell desktop wallpaper read failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell desktop wallpaper read failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static void writeDesktopWallpaper(final ParcelFileDescriptor source)
            throws IOException {
        try {
            requireService().writeDesktopWallpaper(source);
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell desktop wallpaper write failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell desktop wallpaper write failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static boolean deleteDesktopWallpaper() throws IOException {
        try {
            return requireService().deleteDesktopWallpaper();
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell desktop wallpaper deletion failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell desktop wallpaper deletion failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static void setPreferredFileHandler(
            final String mimeType,
            final String[] candidateComponents,
            final String selectedComponent,
            final int match) throws IOException {
        try {
            requireService().setPreferredFileHandler(
                    mimeType,
                    candidateComponents,
                    selectedComponent,
                    match);
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell preferred-handler update failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell preferred-handler update failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static ShellStreamHandle openOwnedStream(final String command)
            throws IOException {
        return openStream(command, false, null);
    }

    static ShellStreamHandle openOwnedStream(String command, int executorUid) throws IOException {
        return openStream(command, false, SERVICE_CONNECTION.requireConnectedUid(executorUid));
    }

    static ShellPtyHandle openPty(
            final String workingDirectory,
            final int rows,
            final int columns,
            final java.util.Map<String, String> environment) throws IOException {
        if (workingDirectory == null || !workingDirectory.startsWith("/")) {
            throw new IOException("PTY working directory must be absolute");
        }
        if (rows < 2 || columns < 2) {
            throw new IOException("invalid PTY dimensions");
        }
        final long requestId = NEXT_STREAM_ID.incrementAndGet();
        final IBinder ownerToken = new Binder();
        try {
            final IShellCommandService service = requireCommandService();
            final ParcelFileDescriptor descriptor = service.openPtyStream(
                    workingDirectory,
                    rows,
                    columns,
                    TerminalLaunchEnvironment.encode(environment),
                    requestId,
                    ownerToken);
            if (descriptor == null) {
                throw new IOException(
                        "Shell command service returned no PTY");
            }
            return new ShellPtyHandle(
                    requestId, descriptor, ownerToken, service);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Shell PTY failed: "
                    + usefulMessage(error), error);
        }
    }

    public static ShellStreamHandle openHeartbeatStream(final String command)
            throws IOException {
        return openStream(command, true, null);
    }

    static ShellTaskObserverHandle openTaskObserver(
            final int displayId,
            final ITaskObserverCallback callback,
            final IActivityLaunchCallback activityLauncher,
            final Runnable disconnected) throws IOException {
        if (callback == null || activityLauncher == null) {
            throw new IOException("missing task observer callbacks");
        }
        final IShellCommandService service = requireService();
        try {
            return ShellTaskObserverHandle.open(service, displayId, callback, activityLauncher, disconnected);
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell task observer failed: "
                            + usefulMessage(error),
                    error);
        } catch (RuntimeException error) {
            throw new IOException(
                    "Shell task observer failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    private static final IBinder VIRTUAL_DISPLAY_OWNER = new Binder();

    static DesktopDisplayInfo[] listDesktopDisplays() throws IOException {
        try {
            final DesktopDisplayInfo[] displays = requireService().listDesktopDisplays();
            boolean hasDefault = false;
            if (displays != null) {
                for (final DesktopDisplayInfo display : displays) {
                    if (display == null) throw new IOException("incomplete display catalog");
                    if (display.isDefaultDisplay()) hasDefault = true;
                }
            }
            if (!hasDefault) throw new IOException("default display missing from display catalog");
            return displays;
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("display catalog read failed: " + usefulMessage(error), error);
        }
    }

    static IBinder windowServiceIdentity() throws IOException {
        return requireService().asBinder();
    }

    static ApplicationDisplay openWindowDisplay(VirtualDisplaySpec spec, AndroidWindowTarget grant,
            Runnable disconnected) throws IOException {
        try {
            var service = requireService();
            if (grant.installation().authority() != service.asBinder())
                throw new IOException("Window service changed during selection");
            return new ApplicationDisplay(service, spec, disconnected);
        }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Application display unavailable: " + usefulMessage(error), error);
        }
    }

    static DesktopDisplayInfo createVirtualDisplay(final VirtualDisplaySpec spec) throws IOException {
        try {
            return requireService().createVirtualDisplay(
                    spec.width, spec.height, spec.densityDpi, spec.protectedContent,
                    spec.alwaysUnlocked, false, VIRTUAL_DISPLAY_OWNER);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("virtual display creation failed: " + usefulMessage(error), error);
        }
    }

    static boolean canCreateProtectedDisplay() throws IOException {
        try { return requireService().canCreateProtectedDisplay(); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("protected display permission check failed: " + usefulMessage(error), error);
        }
    }

    static void preserveDisplayBrightness(final int displayId) throws IOException {
        try { requireService().preserveDisplayBrightness(displayId); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("could not preserve display brightness: " + usefulMessage(error), error);
        }
    }

    public static boolean readProjectionPrivacy(PlatformProjectionDriver.Transport transport)
            throws IOException {
        try { return requireService().readProjectionPrivacy(transport.name()); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("could not read projection privacy: " + usefulMessage(error), error);
        }
    }

    public static void setProjectionFilter(PlatformProjectionDriver.Transport transport, boolean enabled)
            throws IOException {
        try { requireService().setProjectionFilter(transport.name(), enabled); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("could not change projection filter: " + usefulMessage(error), error);
        }
    }

    static SystemSettingSwitch.Value readSystemSwitch(SystemSettingSwitch.Key key) throws IOException {
        try { return SystemSettingSwitch.Value.valueOf(requireService().readSystemSwitch(key.name())); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("could not read " + key + ": " + usefulMessage(error), error);
        }
    }

    static void writeSystemSwitch(SystemSettingSwitch.Key key, SystemSettingSwitch.Value value) throws IOException {
        try { requireService().writeSystemSwitch(key.name(), value.name()); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("could not change " + key + ": " + usefulMessage(error), error);
        }
    }

    static SystemNightMode readSystemNightMode() throws IOException {
        try { return SystemNightMode.valueOf(requireService().getSystemNightMode(android.os.Process.myUid() / 100_000)); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("could not read system theme: " + usefulMessage(error), error);
        }
    }

    static void setSystemNightMode(final SystemNightMode mode) throws IOException {
        try { requireService().setSystemNightMode(android.os.Process.myUid() / 100_000, mode.name()); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("could not change system theme: " + usefulMessage(error), error);
        }
    }

    static boolean readChildProcessMonitoringDefault() throws IOException {
        try { return requireService().getChildProcessMonitoringDefault(); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("could not read child process monitoring: " + usefulMessage(error), error);
        }
    }

    static boolean canCreateAlwaysUnlockedDisplay() throws IOException {
        try { return requireService().canCreateAlwaysUnlockedDisplay(); }
        catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("unlocked display permission check failed: " + usefulMessage(error), error);
        }
    }

    public static IBackgroundWorkLease acquireBackgroundWork(final int displayId,
            final long durationMillis, final boolean keepDisplayAwake, final IBinder owner) throws IOException {
        final DesktopDisplayInfo display = DesktopDisplayCatalog.require(displayId, null);
        try {
            return requireService().acquireBackgroundWork(displayId, display.uniqueId,
                    android.os.Process.myUid(), durationMillis, keepDisplayAwake, VIRTUAL_DISPLAY_OWNER, owner);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("background work unavailable: " + usefulMessage(error), error);
        }
    }

    static void awaitSystemTransitions() throws IOException {
        try {
            requireService().awaitSystemTransitions();
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("window transition barrier failed: " + usefulMessage(error), error);
        }
    }

    static void removeVirtualDisplay(final DesktopDisplayInfo display) throws IOException {
        try {
            requireService().removeVirtualDisplay(display.id, display.uniqueId, VIRTUAL_DISPLAY_OWNER);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("virtual display removal failed: " + usefulMessage(error), error);
        }
    }

    static IPointerGesture openPointerGesture(int display, int button, IBinder owner) throws IOException {
        try { return requireService().openPointerGesture(display, button, owner); }
        catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException("Pointer service unavailable", error);
        }
    }

    static IDisplayViewer openDisplayViewer(DesktopDisplayInfo source, DesktopDisplayInfo output,
            DisplayPresentationMode mode, IBinder owner) throws IOException {
        try {
            return requireService().openDisplayViewer(source.id, source.uniqueId,
                    output.id, output.uniqueId, mode == DisplayPresentationMode.DIRECT, VIRTUAL_DISPLAY_OWNER, owner);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("could not open display viewer: " + usefulMessage(error), error);
        }
    }

    static ShellInputRoutingHandle openInputRouting(
            final int displayId, final boolean desktopShortcuts) throws IOException {
        if (displayId < 0) {
            throw new IOException(
                    "input routing requires an active display");
        }
        final IShellCommandService service = requireService();
        final IBinder ownerToken = new Binder();
        try {
            final int[] state = service.startInputRouting(
                    displayId,
                    desktopShortcuts,
                    ownerToken);
            if (state == null || state.length != 2 || state[0] != displayId) {
                service.stopInputRouting(ownerToken);
                throw new IOException("invalid input routing state");
            }
            return new ShellInputRoutingHandle(service, ownerToken, state);
        } catch (RemoteException | RuntimeException error) {
            try {
                service.stopInputRouting(ownerToken);
            } catch (RemoteException | RuntimeException cleanup) {
                error.addSuppressed(cleanup);
            }
            handleServiceFailure(error);
            throw new IOException(
                    "Shell input routing failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static int cleanupInputRouting() throws IOException {
        try {
            return requireService().cleanupInputRouting();
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell input routing cleanup failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static void sendDisplayKeys(int displayId, int[] keys) throws IOException {
        try {
            requireService().sendDisplayKeys(displayId, keys);
        } catch (RemoteException error) {
            handleServiceFailure(error);
            throw new IOException("Display key dispatch failed: " + usefulMessage(error), error);
        } catch (RuntimeException error) {
            throw new IOException(usefulMessage(error), error);
        }
    }

    static ShellUiAutomationHandle openUiAutomation() throws IOException {
        return new ShellUiAutomationHandle(requireService());
    }

    static java.util.Set<String> ownedInputPorts() throws IOException {
        try {
            return java.util.Set.of(requireService().getOwnedInputPorts());
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("cannot read input routing ownership", error);
        }
    }

    static int[] routedKeyboardDeviceIds(final int displayId) throws IOException {
        try {
            return requireService().getRoutedKeyboardDeviceIds(displayId);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("cannot observe routed keyboards", error);
        }
    }

    static String startDisplayRecording(
            final int displayId, final String uniqueId,
            final String outputPath,
            final int width,
            final int height,
            final int bitrateMbps,
            final String audioMode,
            final IRecordingOutput ownerToken) throws IOException {
        try {
            return requireService().startDisplayRecording(
                    displayId, uniqueId,
                    outputPath,
                    width,
                    height,
                    bitrateMbps,
                    audioMode,
                    ownerToken);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell display recording start failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    static String stopDisplayRecording(final IBinder ownerToken)
            throws IOException {
        try {
            return requireService().stopDisplayRecording(ownerToken);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException(
                    "Shell display recording finalization failed: "
                            + usefulMessage(error),
                    error);
        }
    }

    private static ShellStreamHandle openStream(
            final String command,
            final boolean heartbeatEnabled, final IShellCommandService captured) throws IOException {
        if (command == null || command.isEmpty()) {
            throw new IOException("empty Shell stream command");
        }
        final long requestId = NEXT_STREAM_ID.incrementAndGet();
        final IBinder ownerToken = new Binder();
        try {
            final IShellCommandService service = prepareCommandService(captured != null ? captured : requireService());
            final ParcelFileDescriptor descriptor;
            if (heartbeatEnabled) {
                descriptor = service.openHeartbeatStream(
                        command, requestId, ownerToken);
            } else {
                descriptor = service.openOwnedStream(
                        command, requestId, ownerToken);
            }
            if (descriptor == null) {
                throw new IOException(
                        "Shell command service returned no stream");
            }
            return new ShellStreamHandle(
                    requestId,
                    descriptor,
                    ownerToken,
                    service);
        } catch (RemoteException | RuntimeException error) {
            handleServiceFailure(error);
            throw new IOException("Shell command stream failed: "
                    + usefulMessage(error), error);
        }
    }

    static void requestPermission() {
        if (RuntimeLimits.restartRequired(MagicDeskApplication.applicationContext())) {
            throw new IllegalStateException(MagicDeskApplication.applicationContext()
                    .getString(R.string.access_restart_required));
        }
        if (isReady() || SERVICE_CONNECTION.isConnecting()) return;
        clearService();
        SERVICE_CONNECTION.resume();
        ShellServiceLauncher.current().requestPermission();
    }

    static void openManagerOrWebsite(final Context context) {
        ShellServiceLauncher.current().openManager(context);
    }

    static void disconnect() {
        SERVICE_CONNECTION.disconnect();
        publish(inspectNow());
    }

    private static IShellCommandService requireService() throws IOException {
        return SERVICE_CONNECTION.require(sSnapshot);
    }

    private static IShellCommandService requireCommandService() throws IOException, RemoteException {
        return prepareCommandService(requireService());
    }

    private static IShellCommandService prepareCommandService(IShellCommandService service) throws IOException, RemoteException {
        AutomationCommandRuntime.get(MagicDeskApplication.applicationContext()).prepareShell(service);
        return service;
    }

    private static IShellCommandService connectedServiceOrConnect() {
        final IShellCommandService service =
                SERVICE_CONNECTION.connectedService();
        if (service != null) {
            return service;
        }
        SERVICE_CONNECTION.connect();
        return null;
    }

    private static void clearService() {
        SERVICE_CONNECTION.clear();
    }

    static boolean isServiceTransportFailure(final Throwable error) {
        return error instanceof RemoteException
                && !(error instanceof android.os.TransactionTooLargeException);
    }

    private static void handleServiceFailure(final Throwable error) {
        if (isServiceTransportFailure(error) && SERVICE_CONNECTION.clearIfDead()) refresh();
    }

    private static Snapshot publish(final Snapshot snapshot) {
        return publish(snapshot, false);
    }

    private static Snapshot publish(
            final Snapshot snapshot,
            final boolean notifyUnchanged) {
        final boolean notify;
        synchronized (ShellAccess.class) {
            final Snapshot previous = sSnapshot;
            sSnapshot = snapshot;
            notify = shouldNotifyStateListeners(
                    previous, snapshot, notifyUnchanged);
        }
        if (notify) {
            for (final StateListener listener : STATE_LISTENERS) {
                listener.onShellStateChanged(snapshot);
            }
        }
        return snapshot;
    }

    static boolean shouldNotifyStateListeners(
            final Snapshot previous,
            final Snapshot current,
            final boolean commandServiceConnected) {
        return commandServiceConnected
                || previous == null
                || !previous.sameState(current);
    }

    public static String usefulMessage(final Throwable error) {
        final String message = error.getMessage();
        return message == null || message.isEmpty()
                ? error.getClass().getSimpleName() : message;
    }

    static final class Snapshot {
        final ShellBackend backend;
        final boolean installed;
        final boolean running;
        final boolean permissionGranted;
        final int uid;
        final int version;
        final String error;

        Snapshot(
                final ShellBackend backend,
                final boolean installed,
                final boolean running,
                final boolean permissionGranted,
                final int uid,
                final int version,
                final String error) {
            this.backend = backend;
            this.installed = installed;
            this.running = running;
            this.permissionGranted = permissionGranted;
            this.uid = uid;
            this.version = version;
            this.error = error == null ? "" : error;
        }

        static Snapshot unavailable(
                final ShellBackend backend, final boolean installed, final String error) {
            return new Snapshot(backend, installed, false, false, -1, -1, error);
        }

        boolean isReady() {
            return running
                    && permissionGranted
                    && isSupportedServiceUid(uid)
                    && error.isEmpty();
        }

        int readyUidOr(int unavailable) { return isReady() ? uid : unavailable; }

        String accessLabel() {
            return !isReady() ? "none" : uid == ROOT_UID ? "root" : "shell";
        }

        private boolean sameState(final Snapshot other) {
            return other != null
                    && backend == other.backend
                    && installed == other.installed
                    && running == other.running
                    && permissionGranted == other.permissionGranted
                    && uid == other.uid
                    && version == other.version
                    && Objects.equals(error, other.error);
        }
    }

}
