package io.github.mekhontsev.magicdesk;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.graphics.Point;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.os.UserHandle;
import android.system.Os;
import android.util.Log;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class ShellCommandService extends IShellCommandService.Stub {
    private static final String TAG = "MagicDeskShell";
    private static final long HEARTBEAT_INTERVAL_MILLIS = 1_000L;
    private static final long STREAM_STOP_GRACE_MILLIS = 1_000L;
    private final Context mContext;
    private final Map<Long, OwnedStreamSession> mStreams =
            new ConcurrentHashMap<>();
    private final ShellTaskObserverManager mTaskObserverManager;
    private final PlatformPointerDriver mPointerDriver;
    private final ShellDisplayRecordingSession mDisplayRecording;
    private final ShellDesktopDirectory mDesktopDirectory;
    private final ShellFileSystem mFileSystem;
    private final ShellVirtualDisplays mVirtualDisplays;
    private final ShellUiAutomation mUiAutomation;
    private final ShellBackgroundWork mBackgroundWork;
    private final Object mInputRoutingLock = new Object();
    private DisplayInputRoutingSession mInputRoutingSession;
    private IBinder mInputRoutingOwner;
    private IBinder.DeathRecipient mInputRoutingOwnerDeath;

    public ShellCommandService() {
        this(null);
    }

    public ShellCommandService(final Context context) {
        mContext = context;
        final PlatformDriver platform = PlatformDrivers.current();
        mPointerDriver = platform.pointer();
        mTaskObserverManager = new ShellTaskObserverManager(context);
        mDisplayRecording = new ShellDisplayRecordingSession(context);
        mDesktopDirectory = new ShellDesktopDirectory();
        mFileSystem = new ShellFileSystem();
        mVirtualDisplays = new ShellVirtualDisplays(context);
        mUiAutomation = new ShellUiAutomation(context);
        mBackgroundWork = new ShellBackgroundWork(context, mVirtualDisplays, platform.backgroundWork());
        Log.i(TAG, "command service started uid=" + Os.getuid());
    }

    @Override
    public int uid() {
        return Os.getuid();
    }

    @Override public String sourceId() { return BuildConfig.SOURCE_ID; }

    @Override public IUnixEndpoint openUnixEndpoint(String name, int expectedUid, int ioTimeoutMillis, IUnixConnectionReceiver receiver) {
        try { return new UnixSocketEndpoint(name, expectedUid, ioTimeoutMillis, receiver,
                RuntimeDataPaths.privileged(Os.getuid()).temporary()); }
        catch (IOException error) { throw FailureDiagnostics.binderFailure("Cannot create Unix endpoint", error); }
    }

    @Override public String getSystemNightMode(final int userId) {
        final long identity = Binder.clearCallingIdentity();
        try { return FrameworkRuntime.current().systemTheme().read(userId).name(); }
        catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("Cannot read system theme", error);
        } finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public void setSystemNightMode(final int userId, final String mode) {
        final long identity = Binder.clearCallingIdentity();
        try { FrameworkRuntime.current().systemTheme().write(userId, SystemNightMode.valueOf(mode)); }
        catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("Cannot change system theme", error);
        } finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public boolean getChildProcessMonitoringDefault() {
        final long identity = Binder.clearCallingIdentity();
        try { return FrameworkRuntime.current().childProcesses().readDefault(); }
        catch (ReflectiveOperationException | IOException error) {
            throw FailureDiagnostics.binderFailure("Cannot read child process monitoring", error);
        } finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public void preserveDisplayBrightness(final int displayId) {
        final long identity = Binder.clearCallingIdentity();
        try { FrameworkRuntime.current().displayBrightness().preserveCurrentBrightness(displayId); }
        catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("Cannot preserve display brightness", error);
        } finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public void configureCommandEnvironment(String endpoint, String apk) {
        try { CommandShellEnvironment.configure(endpoint, apk, mContext.getApplicationInfo().nativeLibraryDir); }
        catch (IOException error) { throw FailureDiagnostics.binderFailure("Cannot prepare shell commands", error); }
    }

    @Override public String executeUiAutomation(final IBinder ownerToken,
            final String operation, final String arguments) {
        return mUiAutomation.execute(ownerToken, operation, arguments);
    }

    @Override public void releaseUiAutomation(final IBinder ownerToken) {
        final long identity = android.os.Binder.clearCallingIdentity();
        try { mUiAutomation.release(ownerToken); }
        finally { android.os.Binder.restoreCallingIdentity(identity); }
    }

    @Override
    public void initializeFramework(final int desktopToggle, final String settingError,
            final boolean windowGeometry) {
        FrameworkWindowingCompat.initialize(desktopToggle, settingError);
        FrameworkWindowGeometry.initialize(windowGeometry);
    }

    @Override public DesktopDisplayInfo[] listDesktopDisplays() {
        return mVirtualDisplays.list();
    }

    @Override public DesktopDisplayInfo createVirtualDisplay(final int width,
            final int height, final int densityDpi, final boolean protectedContent,
            final boolean alwaysUnlocked, final IBinder ownerToken) {
        return mVirtualDisplays.create(new VirtualDisplaySpec(width, height, densityDpi, protectedContent)
                .withAlwaysUnlocked(alwaysUnlocked), ownerToken);
    }

    @Override public boolean canCreateAlwaysUnlockedDisplay() {
        return FrameworkVirtualDisplayApi.canCreateAlwaysUnlockedDisplay(mContext);
    }

    @Override public IBackgroundWorkLease acquireBackgroundWork(int displayId, String uniqueId,
            int appUid, long durationMillis, boolean keepDisplayAwake, IBinder displayOwner, IBinder owner) {
        final long identity = Binder.clearCallingIdentity();
        try { return mBackgroundWork.acquire(displayId, uniqueId, appUid, durationMillis,
                keepDisplayAwake, displayOwner, owner); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public boolean canCreateProtectedDisplay() {
        return FrameworkVirtualDisplayApi.canCreateProtectedDisplay(mContext);
    }

    @Override public void removeVirtualDisplay(final int displayId,
            final String uniqueId, final IBinder ownerToken) {
        mVirtualDisplays.remove(displayId, uniqueId, ownerToken);
    }

    @Override public IDisplayViewer openDisplayViewer(int sourceDisplayId, String sourceUniqueId,
            int outputDisplayId, String outputUniqueId, boolean direct, IBinder displayOwner, IBinder viewerOwner) {
        return mVirtualDisplays.openViewer(sourceDisplayId, sourceUniqueId,
                outputDisplayId, outputUniqueId, direct, displayOwner, viewerOwner);
    }

    @Override
    public DisplayWindowingSnapshot readDisplayWindowing(final int displayId) {
        try {
            return FrameworkRuntime.current().displayWindowing().read(displayId);
        } catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("cannot read display default mode display=" + displayId, error);
        }
    }

    @Override
    public void setDisplayWindowing(
            final int displayId, final String uniqueId, final int mode) {
        try {
            FrameworkRuntime.current().displayWindowing().set(
                    displayId, uniqueId, mode);
        } catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure(
                    "cannot set display default mode display=" + displayId + " mode=" + mode, error);
        }
    }

    @Override
    public SystemMonitorSnapshot readSystemMonitorSnapshot() {
        return SystemMonitorReader.read();
    }

    @Override public SystemCpuSnapshot readSystemCpuSnapshot() {
        try { return SystemCpuReader.read(); }
        catch (IOException | RuntimeException error) { return SystemCpuSnapshot.UNKNOWN; }
    }

    @Override
    public String execute(final String command) {
        if (command == null || command.isEmpty()) {
            return "-1\nempty command";
        }
        Process process = null;
        try {
            process = ShellExecutionEnvironment.command(mContext, command)
                    .redirectErrorStream(true)
                    .start();
            final BoundedProcessRunner.Result result =
                    BoundedProcessRunner.run(process);
            return result.exitCode + "\n" + result.output;
        } catch (IOException error) {
            return "-1\n" + usefulMessage(error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return "-1\ncommand interrupted";
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
    }

    @Override
    public String probeCapabilities() {
        return ShellCapabilityProbe.run(mContext);
    }

    @Override
    public String executeAppFunction(
            final String packageName,
            final String functionIdentifier,
            final String parametersJson,
            final long timeoutMillis) {
        return ShellAppFunctionGateway.execute(
                mContext,
                packageName,
                functionIdentifier,
                parametersJson,
                timeoutMillis);
    }

    @Override
    public String searchAppFunctions(
            final String searchJson,
            final long timeoutMillis) {
        return ShellAppFunctionGateway.search(
                mContext, searchJson, timeoutMillis);
    }

    @Override
    public String queryIntentHandlers(final String requestJson) {
        return ShellAndroidIntegrationGateway.queryHandlers(
                mContext, requestJson);
    }

    @Override
    public String captureSecondaryHome(final int userId) {
        try {
            return new FrameworkSecondaryHomeApi(userId).capture(mContext);
        } catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("SECONDARY_HOME resolution failed user=" + userId, error);
        }
    }

    @Override
    public void claimSecondaryHome(final int userId) {
        try {
            new FrameworkSecondaryHomeApi(userId).claim();
        } catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("SECONDARY_HOME selection failed user=" + userId, error);
        }
    }

    @Override
    public void restoreSecondaryHome(final int userId, final String componentName) {
        try {
            new FrameworkSecondaryHomeApi(userId).restore(mContext, componentName);
        } catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("SECONDARY_HOME restoration failed user=" + userId, error);
        }
    }

    @Override
    public AndroidActivityResolution resolveActivity(final Intent intent) {
        try {
            return ShellAndroidIntegrationGateway.resolveActivity(
                    mContext, intent);
        } catch (android.content.pm.PackageManager.NameNotFoundException error) {
            throw FailureDiagnostics.binderFailure(
                    "shell package context is unavailable", error);
        }
    }

    @Override
    public void launchActivityOnDisplay(
            final Intent intent,
            final int displayId,
            final boolean fullscreen, final Rect bounds) {
        try {
            FrameworkActivityLaunchApi.launch(
                    HiddenTaskApi.getService(), intent, displayId, fullscreen, bounds);
        } catch (ReflectiveOperationException | RuntimeException error) {
            if (error instanceof SecurityException denied) throw denied;
            if (error instanceof java.lang.reflect.InvocationTargetException
                    && error.getCause() instanceof SecurityException denied) throw denied;
            throw FailureDiagnostics.binderFailure(
                    "shell Activity launch failed", error);
        }
    }

    @Override
    public void sendActivityOnDisplay(final android.app.PendingIntent intent, final int displayId,
            final Rect bounds) {
        try {
            FrameworkActivityLaunchApi.send(mContext, intent, displayId, bounds);
        } catch (ReflectiveOperationException | android.app.PendingIntent.CanceledException error) {
            throw FailureDiagnostics.binderFailure("shell pending Activity launch failed", error);
        }
    }

    @Override public void releaseDesktopTasks(final int displayId, final int[] taskIds) {
        mTaskObserverManager.releaseDesktopTasks(displayId, taskIds);
    }

    @Override public void resizeTaskBounds(int displayId, int[] taskIds, Rect[] bounds) {
        try { TaskWindowingCommand.resizeBounds(HiddenTaskApi.getService(), displayId, taskIds, bounds); }
        catch (ReflectiveOperationException | RuntimeException error) {
            throw FailureDiagnostics.binderFailure("task bounds change failed", error);
        }
    }

    @Override public void sendDisplayKeys(int displayId, int[] keys) {
        ShellDisplayKeyboard.send(displayId, keys);
    }

    @Override public boolean normalizeTaskScale(FrameworkTaskSnapshot expected, float retainedScale) {
        try { return TaskWindowingCommand.normalizeTaskScale(HiddenTaskApi.getService(), expected, retainedScale); }
        catch (ReflectiveOperationException | RuntimeException error) {
            throw FailureDiagnostics.binderFailure("native window resize failed", error);
        }
    }

    @Override public void moveOrdinaryTask(final int taskId, final int sourceDisplayId,
            final int targetDisplayId, final int userId, final Rect bounds) {
        try {
            FrameworkActivityLaunchApi.moveTask(HiddenTaskApi.getService(), taskId,
                    sourceDisplayId, targetDisplayId, userId, bounds);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw FailureDiagnostics.binderFailure("ordinary task transfer failed", error);
        }
    }

    @Override
    public android.app.PendingIntent getShortcutLaunchIntent(
            final String packageName, final String shortcutId) {
        return ShellShortcutGateway.launchIntent(mContext, ShellShortcutGateway.require(
                mContext, packageName, shortcutId, android.os.Process.myUserHandle()));
    }

    @Override
    public ShortcutInfo[] queryAppShortcuts(final String packageName) {
        return ShellShortcutGateway.query(mContext, packageName);
    }

    @Override
    public ParcelFileDescriptor openDisplayCapture(
            final String captureSource,
            final int left,
            final int top,
            final int right,
            final int bottom,
            final int outputWidth,
            final int outputHeight) {
        final DisplayCaptureSource source =
                DisplayCaptureSource.parse(captureSource);
        final Rect crop = new Rect(left, top, right, bottom);
        if (crop.isEmpty() || outputWidth <= 0 || outputHeight <= 0
                || outputWidth > 8192 || outputHeight > 8192) {
            throw new IllegalArgumentException("invalid display capture size");
        }
        try {
            return CapturePngPipe.open(() -> DisplayPixelProbe.captureBitmap(
                    source, crop, outputWidth, outputHeight));
        } catch (IOException error) {
            throw new IllegalStateException(
                    "cannot create display capture pipe", error);
        }
    }

    @Override
    public TaskCapture openTaskCapture(final int taskId, final Rect region) {
        FrameworkTaskCaptureApi.Frame frame = null;
        try {
            frame = FrameworkRuntime.current().taskCapture().capture(taskId, region);
            final Bitmap bitmap = frame.bitmap();
            return new TaskCapture(frame.info(), CapturePngPipe.open(() -> bitmap));
        } catch (IllegalArgumentException error) {
            if (frame != null) frame.bitmap().recycle();
            throw error;
        } catch (ReflectiveOperationException | IOException | RuntimeException error) {
            if (frame != null) frame.bitmap().recycle();
            throw new IllegalStateException("task capture failed: " + usefulMessage(error), error);
        }
    }

    @Override
    public int[] captureDisplayPixels(
            final String captureSource,
            final int[] xCoordinates,
            final int[] yCoordinates) {
        if (xCoordinates == null || yCoordinates == null
                || xCoordinates.length == 0
                || xCoordinates.length != yCoordinates.length
                || xCoordinates.length > 64) {
            throw new IllegalArgumentException("invalid pixel coordinates");
        }
        int left = Integer.MAX_VALUE;
        int top = Integer.MAX_VALUE;
        int right = 0;
        int bottom = 0;
        for (int index = 0; index < xCoordinates.length; index++) {
            if (xCoordinates[index] < 0 || yCoordinates[index] < 0) {
                throw new IllegalArgumentException("invalid pixel coordinate");
            }
            left = Math.min(left, xCoordinates[index]);
            top = Math.min(top, yCoordinates[index]);
            right = Math.max(right, xCoordinates[index] + 1);
            bottom = Math.max(bottom, yCoordinates[index] + 1);
        }
        Bitmap bitmap = null;
        try {
            bitmap = DisplayPixelProbe.captureBitmap(
                    DisplayCaptureSource.parse(captureSource),
                    new Rect(left, top, right, bottom),
                    right - left,
                    bottom - top);
            final int[] colors = new int[xCoordinates.length];
            for (int index = 0; index < colors.length; index++) {
                colors[index] = bitmap.getPixel(
                        xCoordinates[index] - left,
                        yCoordinates[index] - top);
            }
            return colors;
        } catch (IOException error) {
            throw new IllegalStateException(
                    "display pixel capture failed: "
                            + usefulMessage(error), error);
        } finally {
            if (bitmap != null) {
                bitmap.recycle();
            }
        }
    }

    @Override
    public String updateHardwareKeyboardLayout(final String mode, final String descriptor) {
        try {
            final HardwareKeyboardLayoutCommand.Result result =
                    HardwareKeyboardLayoutCommand.executeSelection(mode, descriptor);
            if (result.isAvailable()) {
                persistHardwareKeyboardLayout(result);
            }
            return result.format();
        } catch (ReflectiveOperationException
                | IOException
                | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot update hardware keyboard layout: "
                            + usefulMessage(error),
                    error);
        }
    }

    @Override
    public String getHardwareKeyboardLayouts() {
        try {
            return HardwareKeyboardLayoutCommand.snapshot().toJson();
        } catch (ReflectiveOperationException | org.json.JSONException | RuntimeException error) {
            throw new IllegalStateException("Cannot read hardware keyboard layouts: " + usefulMessage(error), error);
        }
    }

    @Override
    public void requestHideCurrentInputMethod(final int originatingDisplayId) {
        final long identity = Binder.clearCallingIdentity();
        try {
            FrameworkRuntime.current().inputMethod().hideCurrentInputMethod(originatingDisplayId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "Could not hide current input method", error);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private void persistHardwareKeyboardLayout(
            final HardwareKeyboardLayoutCommand.Result result)
            throws IOException {
        final String command =
                "/system/bin/settings put global "
                        + HardwareKeyboardLayoutController.LAYOUT_LABEL_STATE
                        + " " + ShellCommandLine.quote(result.code) + "; "
                        + "/system/bin/settings put global "
                        + HardwareKeyboardLayoutController.LAYOUT_NAME_STATE
                        + " " + ShellCommandLine.quote(result.name) + "; "
                        + "/system/bin/settings put global "
                        + HardwareKeyboardLayoutController.LAYOUT_STATE
                        + " " + ShellCommandLine.quote(result.descriptor);
        Process process = null;
        try {
            process = ShellExecutionEnvironment.command(mContext, command)
                    .redirectErrorStream(true)
                    .start();
            final BoundedProcessRunner.Result output =
                    BoundedProcessRunner.run(process);
            if (output.exitCode != 0) {
                throw new IOException(
                        "settings command failed "
                                + output.exitCode + ": "
                                + output.output.trim());
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException(
                    "settings command interrupted", error);
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
    }

    @Override
    public ParcelFileDescriptor openOwnedStream(
            final String command,
            final long requestId,
            final IBinder ownerToken) {
        if (ownerToken == null) {
            throw new IllegalArgumentException("missing stream owner token");
        }
        return openStream(command, requestId, ownerToken, false);
    }

    @Override
    public ParcelFileDescriptor openPtyStream(
            final String workingDirectory,
            final int rows,
            final int columns,
            final String[] environment,
            final long requestId,
            final IBinder ownerToken) {
        if (ownerToken == null) {
            throw new IllegalArgumentException("missing stream owner token");
        }
        if (mContext == null) {
            throw new IllegalStateException("UserService context is unavailable");
        }
        if (workingDirectory == null || !workingDirectory.startsWith("/")
                || workingDirectory.indexOf('\n') >= 0
                || workingDirectory.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("invalid PTY working directory");
        }
        if (rows < 2 || rows > 65535 || columns < 2 || columns > 65535) {
            throw new IllegalArgumentException("invalid PTY dimensions");
        }
        closeStream(requestId);

        ParcelFileDescriptor readSide = null;
        ParcelFileDescriptor writeSide = null;
        Process process = null;
        try {
            final ParcelFileDescriptor[] pipe =
                    ParcelFileDescriptor.createPipe();
            readSide = pipe[0];
            writeSide = pipe[1];
            ProcessBuilder builder = ProcessPtyTransport.builder(mContext, workingDirectory, rows, columns,
                    TerminalLaunchEnvironment.decode(environment));
            process = builder.redirectErrorStream(true).start();
            final PtyStreamSession session = new PtyStreamSession(
                    requestId, process, writeSide, ownerToken);
            mStreams.put(Long.valueOf(requestId), session);
            try {
                session.start();
            } catch (RemoteException error) {
                mStreams.remove(Long.valueOf(requestId), session);
                session.stop();
                throw error;
            }
            Log.i(TAG, "PTY opened id=" + requestId
                    + " rows=" + rows + " columns=" + columns);
            return readSide;
        } catch (IOException | RemoteException error) {
            if (process != null) {
                process.destroyForcibly();
            }
            closeQuietly(writeSide);
            closeQuietly(readSide);
            throw new IllegalStateException(
                    "cannot open PTY: " + usefulMessage(error), error);
        }
    }

    @Override
    public void startTaskObserver(
            final int displayId,
            final ITaskObserverCallback callback,
            final IActivityLaunchCallback activityLauncher) {
        mTaskObserverManager.start(displayId, callback, activityLauncher);
    }

    @Override
    public void configureTaskObserver(
            final ITaskObserverCallback callback,
            final int displayId,
            final int displayLeft,
            final int displayTop,
            final int displayRight,
            final int displayBottom,
            final int workLeft,
            final int workTop,
            final int workRight,
            final int workBottom,
            final int desktopHostTaskId,
            final boolean homeRole,
            final DesktopCompatibilityPolicy compatibility) {
        mTaskObserverManager.configure(
                callback,
                displayId,
                new Rect(displayLeft, displayTop, displayRight, displayBottom),
                new Rect(workLeft, workTop, workRight, workBottom),
                desktopHostTaskId, homeRole, compatibility);
    }

    @Override
    public boolean configureDesktopHomeDelegate(final ITaskObserverCallback callback,
            final int displayId, final int taskId, final IBinder activityToken) {
        return mTaskObserverManager.configureDesktopHomeDelegate(
                callback, displayId, taskId, activityToken);
    }

    @Override
    public void configureDesktopActivityInput(
            final ITaskObserverCallback callback,
            final int displayId,
            final IBinder activityToken) {
        mTaskObserverManager.configureDesktopActivityInput(
                callback, displayId, activityToken);
    }

    @Override
    public int prepareDesktopChromeHost(
            final ITaskObserverCallback callback,
            final int displayId, final boolean requireTrustedOverlay) {
        return mTaskObserverManager.prepareDesktopChromeHost(
                callback, displayId, requireTrustedOverlay);
    }

    @Override public IInputRegionReceipt observeWindowInputRegion(IBinder window, int displayId,
            android.graphics.Region region, IInputRegionCallback callback) {
        return new ShellInputRegionReceipt(window, displayId, region, callback);
    }

    @Override public void orderHostedSurface(android.view.SurfaceControl surface,
            android.view.SurfaceControl relative) {
        final long identity = Binder.clearCallingIdentity();
        try { FrameworkRuntime.current().hostedSurface().order(surface, relative); }
        catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("Hosted surface ordering is unavailable", error);
        } finally {
            if (surface != null) surface.release();
            if (relative != null) relative.release();
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override
    public void setPhoneTrayVisible(final ITaskObserverCallback callback,
            final int displayId, final boolean visible) {
        mTaskObserverManager.setPhoneTrayVisible(callback, displayId, visible);
    }

    @Override
    public void setDesktopChromeFocusable(final ITaskObserverCallback callback,
            final int displayId, final int taskId, final boolean focusable) {
        mTaskObserverManager.setDesktopChromeFocusable(
                callback, displayId, taskId, focusable);
    }

    @Override
    public boolean clearTaskObserverConfiguration(
            final ITaskObserverCallback callback,
            final int expectedDisplayId) {
        return mTaskObserverManager.clearConfiguration(
                callback, expectedDisplayId);
    }

    @Override
    public void executeDesktopWorkspaceCommand(
            final ITaskObserverCallback callback,
            final long sequence,
            final DesktopWorkspaceCommand command) {
        mTaskObserverManager.executeWorkspaceCommand(
                callback, sequence, command);
    }

    @Override
    public void notifyDesktopInputFocusRefreshComplete(
            final ITaskObserverCallback callback,
            final int taskId) {
        mTaskObserverManager.notifyInputFocusRefreshComplete(
                callback, taskId);
    }

    @Override
    public boolean concealFullscreenTaskPlanes(
            final ITaskObserverCallback callback,
            final int displayId) {
        return mTaskObserverManager.concealFullscreenTaskPlanes(
                callback, displayId);
    }

    @Override
    public int launchDesktopHost(
            final int displayId,
            final String intentUri) {
        return mTaskObserverManager.launchDesktopHost(
                displayId, intentUri);
    }

    @Override
    public boolean restoreFullscreenTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final int left,
            final int top,
            final int right,
            final int bottom,
            final int densityDpi) {
        return mTaskObserverManager.restoreFullscreenTask(
                callback,
                displayId,
                taskId,
                new Rect(left, top, right, bottom),
                densityDpi);
    }

    @Override
    public boolean beginAppFullscreenTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final int restoreLeft,
            final int restoreTop,
            final int restoreRight,
            final int restoreBottom,
            final int densityDpi) {
        return mTaskObserverManager.beginAppFullscreenTask(
                callback,
                displayId,
                taskId,
                new Rect(
                        restoreLeft,
                        restoreTop,
                        restoreRight,
                        restoreBottom),
                densityDpi);
    }

    @Override
    public boolean beginFullscreenTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final int densityDpi) {
        return mTaskObserverManager.beginFullscreenTask(
                callback, displayId, taskId, densityDpi);
    }

    @Override
    public boolean beginWindowedTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final int left,
            final int top,
            final int right,
            final int bottom,
            final int densityDpi) {
        return mTaskObserverManager.beginWindowedTask(
                callback,
                displayId,
                taskId,
                new Rect(left, top, right, bottom),
                densityDpi);
    }

    @Override
    public boolean protectExplicitFullscreenTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId) {
        return mTaskObserverManager.protectExplicitFullscreenTask(
                callback, displayId, taskId);
    }

    @Override
    public boolean closeDesktopTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final int focusTaskId) {
        return mTaskObserverManager.closeDesktopTask(
                callback, displayId, taskId, focusTaskId);
    }

    @Override
    public int launchWindowedTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final Intent intent,
            final int left,
            final int top,
            final int right,
            final int bottom,
            final int densityDpi) {
        return mTaskObserverManager.launchWindowedTask(
                callback,
                displayId,
                intent,
                new Rect(left, top, right, bottom),
                densityDpi);
    }

    @Override
    public int launchFullscreenTask(
            final ITaskObserverCallback callback,
            final int displayId,
            final Intent intent,
            final int densityDpi) {
        return mTaskObserverManager.launchFullscreenTask(
                callback, displayId, intent, densityDpi);
    }

    @Override
    public int launchAppShortcut(
            final ITaskObserverCallback callback,
            final int displayId,
            final String packageName,
            final String shortcutId,
            final UserHandle user,
            final int windowingMode,
            final int left,
            final int top,
            final int right,
            final int bottom,
            final int densityDpi,
            final int existingTaskId) {
        return mTaskObserverManager.launchAppShortcut(
                callback,
                displayId,
                packageName,
                shortcutId,
                user,
                windowingMode,
                new Rect(left, top, right, bottom),
                densityDpi,
                existingTaskId);
    }

    @Override
    public int launchPendingActivity(
            final ITaskObserverCallback callback,
            final int displayId,
            final String expectedPackage,
            final ComponentName expectedComponent,
            final PendingIntent pendingIntent,
            final int windowingMode,
            final int left,
            final int top,
            final int right,
            final int bottom,
            final int densityDpi,
            final int existingTaskId) {
        return mTaskObserverManager.launchPendingActivity(
                callback,
                displayId,
                expectedPackage,
                expectedComponent,
                pendingIntent,
                windowingMode,
                new Rect(left, top, right, bottom),
                densityDpi,
                existingTaskId);
    }

    @Override
    public boolean setDesktopTaskDensity(
            final ITaskObserverCallback callback,
            final int displayId,
            final int[] taskIds,
            final int densityDpi) {
        return mTaskObserverManager.setDesktopTaskDensity(
                callback, displayId, taskIds, densityDpi);
    }

    @Override
    public void launchTaskAction(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final Intent intent) {
        mTaskObserverManager.launchTaskAction(
                callback, displayId, taskId, intent);
    }

    @Override
    public void startSelfTestTaskStackGuard(
            final ITaskObserverCallback callback,
            final int displayId,
            final int hostTaskId,
            final String stage) {
        mTaskObserverManager.startSelfTestTaskStackGuard(
                callback, displayId, hostTaskId, stage);
    }

    @Override
    public void setSelfTestTaskStackGuardStage(
            final ITaskObserverCallback callback,
            final String stage) {
        mTaskObserverManager.setSelfTestTaskStackGuardStage(callback, stage);
    }

    @Override
    public SelfTestTaskStackReport stopSelfTestTaskStackGuard(
            final ITaskObserverCallback callback) {
        return mTaskObserverManager.stopSelfTestTaskStackGuard(callback);
    }

    @Override
    public TaskWindowSnapshot inspectTaskWindow(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId) {
        return mTaskObserverManager.inspectTaskWindow(
                callback, displayId, taskId);
    }

    @Override
    public FrameworkTaskSnapshot[] readTaskSnapshots(
            final int displayId,
            final int limit) {
        try {
            return FrameworkTaskSnapshotSource.readArray(
                    HiddenTaskApi.getService(),
                    displayId,
                    Math.max(1, Math.min(limit, 200)),
                    FrameworkRuntime.current().windowingCompat());
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot read framework task snapshots: "
                            + usefulMessage(error),
                    error);
        }
    }

    @Override
    public FrameworkTaskSnapshot[] readDiagnosticTaskSnapshots(
            final int displayId,
            final int limit) {
        try {
            return FrameworkTaskSnapshotSource.readDiagnosticArray(
                    HiddenTaskApi.getService(),
                    displayId,
                    Math.max(1, Math.min(limit, 200)),
                    FrameworkRuntime.current().windowingCompat());
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot read diagnostic framework task snapshots: "
                            + usefulMessage(error),
                    error);
        }
    }

    @Override
    public String readWindowGeometryDiagnostics(final FrameworkTaskSnapshot[] tasks) {
        return FrameworkWindowGeometryDiagnostics.capture(tasks);
    }

    @Override
    public String getFrameworkRuntimeDiagnostics() {
        return FrameworkRuntime.current().diagnosticDetail()
                + "; surfaceTransactionQueue="
                + ShellWindowTransitionExecutor.surfaceTransactionQueueState()
                + "; windowCommitBarrier={"
                + FrameworkWindowCommitBarrier.diagnostics() + "}"
                + "; boundedWaits={" + BoundedStateAwaiter.diagnostics() + "}"
                + "; eventWaits={" + EventDrivenWaits.diagnostics() + "}"
                + "; inputWindowEvents={"
                + FrameworkInputWindowObservationSource.diagnostics() + "}"
                + "; inputFocusCommits={"
                + InputFocusCommitAwaiter.diagnostics() + "}"
                + "; delays={" + RuntimeDelays.diagnostics() + "}";
    }

    @Override
    public void stopTaskObserver(final ITaskObserverCallback callback) {
        mTaskObserverManager.stop(callback);
    }

    @Override
    public void setPhoneTouchpadPreservation(
            final ITaskObserverCallback callback,
            final boolean enabled) {
        mTaskObserverManager.setPhoneTouchpadPreservation(
                callback, enabled);
    }

    @Override
    public void setPhoneTouchpadRequested(
            final ITaskObserverCallback callback,
            final boolean requested) {
        mTaskObserverManager.setPhoneTouchpadRequested(
                callback, requested);
    }

    @Override
    public void setExternalTaskMigrationProtection(
            final ITaskObserverCallback callback,
            final boolean enabled) {
        mTaskObserverManager.setExternalTaskMigrationProtection(
                callback, enabled);
    }

    @Override
    public void refreshTaskCaption(
            final ITaskObserverCallback callback,
            final int displayId,
            final int taskId,
            final int sourceId) {
        mTaskObserverManager.refreshTaskCaption(
                callback, displayId, taskId, sourceId);
    }

    @Override
    public boolean injectPointerHoverAt(
            final int displayId,
            final int x,
            final int y) {
        try {
            DesktopPointerInjector.injectMouseHover(
                    displayId, new Point(x, y));
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.e(TAG, "pointer hover injection failed", error);
            return false;
        }
    }

    @Override
    public boolean injectPointerClickAt(
            final int displayId,
            final int x,
            final int y,
            final int button) {
        try {
            DesktopPointerInjector.injectClickAt(
                    displayId, new Point(x, y), button);
            return true;
        } catch (RuntimeException error) {
            Log.e(TAG, "positioned pointer click injection failed", error);
            return false;
        }
    }

    @Override
    public int[] observeMousePosition() {
        final PointerPosition position = mPointerDriver.observePosition();
        return position == null ? null
                : new int[] {position.displayId, position.x, position.y};
    }

    @Override
    public int[] startInputRouting(
            final int displayId,
            final boolean desktopShortcuts,
            final IBinder ownerToken) {
        if (ownerToken == null) {
            throw new IllegalArgumentException(
                    "missing input routing owner token");
        }
        synchronized (mInputRoutingLock) {
            stopInputRoutingLocked(null);
            DisplayInputRoutingSession session = null;
            IBinder.DeathRecipient ownerDeath = null;
            boolean ownerLinked = false;
            try {
                session = DisplayInputRoutingSession.open(
                        displayId, desktopShortcuts);
                ownerDeath = () -> stopInputRoutingForOwner(ownerToken);
                ownerToken.linkToDeath(ownerDeath, 0);
                ownerLinked = true;
                mInputRoutingSession = session;
                mInputRoutingOwner = ownerToken;
                mInputRoutingOwnerDeath = ownerDeath;
                return new int[] {
                        session.displayId(),
                        session.associationCount()
                };
            } catch (Exception error) {
                if (ownerLinked) {
                    ownerToken.unlinkToDeath(ownerDeath, 0);
                }
                if (session != null) {
                    try {
                        session.close();
                    } catch (IOException cleanup) {
                        error.addSuppressed(cleanup);
                    }
                }
                throw new IllegalStateException(
                        "cannot start input routing: "
                                + usefulMessage(error),
                        error);
            }
        }
    }

    @Override
    public void refreshInputRouting(final IBinder ownerToken) {
        synchronized (mInputRoutingLock) {
            if (ownerToken == null || !ownerToken.equals(mInputRoutingOwner)
                    || mInputRoutingSession == null) {
                throw new IllegalStateException("input routing owner is no longer active");
            }
            try {
                mInputRoutingSession.refresh();
            } catch (IOException error) {
                throw new IllegalStateException("cannot refresh input routing: " + usefulMessage(error), error);
            }
        }
    }

    @Override
    public void setInputKeyboardPlacement(final IBinder ownerToken, final boolean onAppDisplay) {
        synchronized (mInputRoutingLock) {
            if (ownerToken == null || !ownerToken.equals(mInputRoutingOwner)
                    || mInputRoutingSession == null) {
                throw new IllegalStateException("input routing owner is no longer active");
            }
            try {
                mInputRoutingSession.setKeyboardPlacement(onAppDisplay);
            } catch (IOException error) {
                throw new IllegalStateException("cannot change keyboard placement: " + usefulMessage(error), error);
            }
        }
    }

    @Override
    public void stopInputRouting(final IBinder ownerToken) {
        synchronized (mInputRoutingLock) {
            stopInputRoutingLocked(ownerToken);
        }
    }

    @Override public void requestInputKeyboard(final IBinder ownerToken) {
        final DisplayInputRoutingSession session;
        synchronized (mInputRoutingLock) {
            if (ownerToken == null || !ownerToken.equals(mInputRoutingOwner) || mInputRoutingSession == null)
                throw new IllegalStateException("input routing owner is no longer active");
            session = mInputRoutingSession;
        }
        final long identity = Binder.clearCallingIdentity();
        try {
            session.requestKeyboard();
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("cannot request screen keyboard: " + usefulMessage(error), error);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override
    public int cleanupInputRouting() {
        synchronized (mInputRoutingLock) {
            if (mInputRoutingSession != null) {
                return 0;
            }
            try {
                return DisplayInputRoutingSession
                        .cleanupStaleAssociations();
            } catch (Exception error) {
                throw new IllegalStateException(
                        "cannot clean stale input routing: "
                                + usefulMessage(error),
                        error);
            }
        }
    }

    @Override
    public String[] getOwnedInputPorts() {
        synchronized (mInputRoutingLock) {
            try {
                return DesktopInputRoutingOwnership.ports().toArray(new String[0]);
            } catch (IOException error) {
                throw FailureDiagnostics.binderFailure("cannot read input routing ownership", error);
            }
        }
    }

    @Override
    public int[] getRoutedKeyboardDeviceIds(final int displayId) {
        try {
            return FrameworkRuntime.current().inputRouting().keyboardDeviceIds(displayId);
        } catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("cannot observe routed keyboard devices", error);
        }
    }

    @Override
    public String startDisplayRecording(
            final String physicalDisplayId,
            final String outputPath,
            final int width,
            final int height,
            final int bitrateMbps,
            final String audioMode,
            final IBinder ownerToken) {
        return mDisplayRecording.start(
                physicalDisplayId,
                outputPath,
                width,
                height,
                bitrateMbps,
                audioMode,
                ownerToken);
    }

    @Override
    public String stopDisplayRecording(final IBinder ownerToken) {
        return mDisplayRecording.stop(ownerToken);
    }

    @Override
    public DesktopFileInfo[] listDesktopFiles() {
        return mDesktopDirectory.list();
    }

    @Override
    public ParcelFileDescriptor openDesktopFile(
            final String relativePath, final String mode) {
        return mDesktopDirectory.open(relativePath, mode);
    }

    @Override
    public DesktopFileInfo createDesktopEntry(
            final String name, final boolean directory) {
        return mDesktopDirectory.create(name, directory);
    }

    @Override
    public DesktopFileInfo renameDesktopEntry(
            final String relativePath, final String newName) {
        return mDesktopDirectory.rename(relativePath, newName);
    }

    @Override
    public void deleteDesktopEntry(final String relativePath) {
        mDesktopDirectory.delete(relativePath);
    }

    @Override
    public void startDesktopFolderObserver(
            final IDesktopFolderObserverCallback callback) {
        mDesktopDirectory.startObserver(callback);
    }

    @Override
    public void stopDesktopFolderObserver(
            final IDesktopFolderObserverCallback callback) {
        mDesktopDirectory.stopObserver(callback);
    }

    @Override
    public DesktopFileInfo getDesktopFileInfo(final String relativePath) {
        return mDesktopDirectory.info(relativePath);
    }

    @Override
    public String readDesktopState() {
        return mDesktopDirectory.readState();
    }

    @Override
    public void writeDesktopState(final String encodedState) {
        mDesktopDirectory.writeState(encodedState);
    }

    @Override
    public ParcelFileDescriptor openDesktopWallpaper() {
        return mDesktopDirectory.openWallpaper();
    }

    @Override
    public void writeDesktopWallpaper(final ParcelFileDescriptor source) {
        mDesktopDirectory.writeWallpaper(source);
    }

    @Override
    public boolean deleteDesktopWallpaper() {
        return mDesktopDirectory.deleteWallpaper();
    }

    @Override
    public ShellFilePage listShellDirectory(
            final String absolutePath,
            final int offset,
            final int limit,
            final boolean showHidden,
            final int sortMode,
            final boolean ascending) {
        return mFileSystem.list(
                absolutePath,
                offset,
                limit,
                showHidden,
                sortMode,
                ascending);
    }

    @Override
    public ShellFileInfo getShellFileInfo(final String absolutePath) {
        return mFileSystem.info(absolutePath);
    }

    @Override
    public ParcelFileDescriptor openShellFile(
            final String absolutePath, final String mode) {
        return mFileSystem.open(absolutePath, mode);
    }

    @Override
    public ShellFileInfo createShellEntry(
            final String parentPath,
            final String name,
            final boolean directory) {
        return mFileSystem.create(parentPath, name, directory);
    }

    @Override
    public ShellFileInfo renameShellEntry(
            final String absolutePath, final String newName) {
        return mFileSystem.rename(absolutePath, newName);
    }

    @Override
    public long startShellFileOperation(
            final int operation,
            final String[] sourcePaths,
            final String destinationDirectory,
            final IFileOperationCallback callback,
            final IBinder ownerToken) {
        return mFileSystem.startOperation(
                operation,
                sourcePaths,
                destinationDirectory,
                callback,
                ownerToken);
    }

    @Override
    public void cancelShellFileOperation(final long operationId) {
        mFileSystem.cancel(operationId);
    }

    @Override
    public void startShellDirectoryObserver(
            final String absolutePath,
            final IShellDirectoryObserverCallback callback) {
        mFileSystem.startDirectoryObserver(absolutePath, callback);
    }

    @Override
    public void stopShellDirectoryObserver(
            final IShellDirectoryObserverCallback callback) {
        mFileSystem.stopDirectoryObserver(callback);
    }

    @Override
    public long startShellFileSearch(
            final String rootPath,
            final String query,
            final boolean showHidden,
            final int maxResults,
            final IFileSearchCallback callback,
            final IBinder ownerToken) {
        return mFileSystem.startSearch(
                rootPath,
                query,
                showHidden,
                maxResults,
                callback,
                ownerToken);
    }

    @Override
    public void cancelShellFileSearch(final long searchId) {
        mFileSystem.cancelSearch(searchId);
    }

    @Override
    public ParcelFileDescriptor openVerifiedShellFile(
            final String absolutePath,
            final String mode,
            final long deviceId,
            final long inode) {
        return mFileSystem.openVerified(
                absolutePath, mode, deviceId, inode);
    }

    @Override
    public void deleteVerifiedShellFile(
            final String absolutePath, final long deviceId, final long inode) {
        mFileSystem.deleteVerifiedFile(absolutePath, deviceId, inode);
    }

    @Override
    public ShellFileInfo publishVerifiedShellFile(String source, long deviceId, long inode,
            String target, boolean overwrite) {
        return mFileSystem.publishVerifiedFile(source, deviceId, inode, target, overwrite);
    }

    @Override public String prepareMagicDeskUpdate(String source, long deviceId,
            long inode, String sha256, int userId) {
        return ShellAppUpdate.prepare(mContext, mFileSystem, source, deviceId, inode, sha256, userId);
    }

    @Override public void abandonMagicDeskUpdate(int sessionId, int userId) {
        ShellAppUpdate.abandon(mContext, sessionId, userId);
    }

    @Override
    public ShellFileInfo createAvailableShellEntry(
            final String parentPath,
            final String name,
            final boolean directory) {
        return mFileSystem.createAvailable(parentPath, name, directory);
    }

    @Override
    public void setPreferredFileHandler(
            final String mimeType,
            final String[] candidateComponents,
            final String selectedComponent,
            final int match) {
        PreferredFileHandlerCommand.set(
                mimeType,
                candidateComponents,
                selectedComponent,
                match);
    }

    @Override
    public String getSelectedFileHandler(
            final String mimeType, final String dataUri) {
        return PreferredFileHandlerCommand.getSelected(mimeType, dataUri);
    }

    @Override
    public ParcelFileDescriptor openHeartbeatStream(
            final String command,
            final long requestId,
            final IBinder ownerToken) {
        if (ownerToken == null) {
            throw new IllegalArgumentException("missing stream owner token");
        }
        return openStream(command, requestId, ownerToken, true);
    }

    private ParcelFileDescriptor openStream(
            final String command,
            final long requestId,
            final IBinder ownerToken,
            final boolean heartbeatEnabled) {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("empty stream command");
        }
        closeStream(requestId);

        ParcelFileDescriptor readSide = null;
        ParcelFileDescriptor writeSide = null;
        Process process = null;
        try {
            final ParcelFileDescriptor[] pipe =
                    ParcelFileDescriptor.createPipe();
            readSide = pipe[0];
            writeSide = pipe[1];
            process = ShellExecutionEnvironment.command(mContext, command)
                    .redirectErrorStream(true)
                    .start();
            final StreamSession session = new StreamSession(
                    requestId,
                    process,
                    writeSide,
                    ownerToken,
                    heartbeatEnabled);
            mStreams.put(Long.valueOf(requestId), session);
            try {
                session.start();
            } catch (RemoteException error) {
                mStreams.remove(Long.valueOf(requestId), session);
                session.stop();
                throw error;
            }
            Log.i(TAG, "stream opened id=" + requestId);
            return readSide;
        } catch (IOException | RemoteException error) {
            if (process != null) {
                process.destroyForcibly();
            }
            closeQuietly(writeSide);
            closeQuietly(readSide);
            throw new IllegalStateException(
                    "cannot open command stream: " + usefulMessage(error),
                    error);
        }
    }

    @Override
    public void closeStream(final long requestId) {
        final OwnedStreamSession session =
                mStreams.remove(Long.valueOf(requestId));
        if (session != null) {
            session.stop();
            Log.i(TAG, "stream closed id=" + requestId);
        }
    }

    @Override
    public void writeStream(final long requestId, final String line) {
        final OwnedStreamSession session =
                mStreams.get(Long.valueOf(requestId));
        if (session == null) {
            throw new IllegalStateException(
                    "Shell stream is not active: " + requestId);
        }
        try {
            session.writeLine(line);
        } catch (IOException error) {
            throw new IllegalStateException(
                    "cannot write Shell stream: "
                            + usefulMessage(error),
                    error);
        }
    }

    @Override
    public void writeStreamBytes(final long requestId, final byte[] data) {
        final OwnedStreamSession session =
                mStreams.get(Long.valueOf(requestId));
        if (!(session instanceof PtyStreamSession)) {
            throw new IllegalStateException(
                    "Shell PTY is not active: " + requestId);
        }
        try {
            ((PtyStreamSession) session).writeBytes(data);
        } catch (IOException error) {
            throw new IllegalStateException(
                    "cannot write Shell PTY: " + usefulMessage(error),
                    error);
        }
    }

    @Override
    public void resizePtyStream(
            final long requestId, final int rows, final int columns) {
        final OwnedStreamSession session =
                mStreams.get(Long.valueOf(requestId));
        if (!(session instanceof PtyStreamSession)) {
            throw new IllegalStateException(
                    "Shell PTY is not active: " + requestId);
        }
        try {
            ((PtyStreamSession) session).resize(rows, columns);
        } catch (IOException error) {
            throw new IllegalStateException(
                    "cannot resize Shell PTY: " + usefulMessage(error),
                    error);
        }
    }

    @Override
    public String getPtyWorkingDirectory(final long requestId) {
        final PtyStreamSession session = requirePtySession(requestId);
        try {
            return session.workingDirectory();
        } catch (IOException error) {
            throw new IllegalStateException(
                    "cannot read Shell PTY directory: "
                            + usefulMessage(error),
                    error);
        }
    }

    @Override
    public String getPtyEndpoint(final long requestId) {
        final PtyStreamSession session = requirePtySession(requestId);
        try {
            session.processId();
            return session.endpoint.wireValue();
        } catch (IOException error) {
            throw new IllegalStateException(
                    "cannot read Shell PTY process: "
                            + usefulMessage(error),
                    error);
        }
    }

    private PtyStreamSession requirePtySession(final long requestId) {
        final OwnedStreamSession session =
                mStreams.get(Long.valueOf(requestId));
        if (!(session instanceof PtyStreamSession)) {
            throw new IllegalStateException(
                    "Shell PTY is not active: " + requestId);
        }
        return (PtyStreamSession) session;
    }

    @Override
    public void destroy() {
        mBackgroundWork.close();
        mUiAutomation.close();
        mVirtualDisplays.close();
        Log.i(TAG, "command service stopped");
        mDisplayRecording.close();
        mDesktopDirectory.close();
        mFileSystem.close();
        stopInputRoutingForOwner(null);
        mTaskObserverManager.close();
        for (final OwnedStreamSession session
                : new ArrayList<>(mStreams.values())) {
            closeStream(session.requestId);
        }
        System.exit(0);
    }

    private void stopInputRoutingForOwner(final IBinder ownerToken) {
        synchronized (mInputRoutingLock) {
            try {
                stopInputRoutingLocked(ownerToken);
            } catch (RuntimeException error) {
                Log.e(TAG, "Input routing owner cleanup failed; journal retained", error);
            }
        }
    }

    private void stopInputRoutingLocked(final IBinder expectedOwner) {
        if (expectedOwner != null
                && (mInputRoutingOwner == null
                        || !mInputRoutingOwner.equals(expectedOwner))) {
            return;
        }
        final DisplayInputRoutingSession session = mInputRoutingSession;
        final IBinder owner = mInputRoutingOwner;
        final IBinder.DeathRecipient ownerDeath =
                mInputRoutingOwnerDeath;
        if (session != null) {
            try {
                session.close();
            } catch (IOException error) {
                throw FailureDiagnostics.binderFailure("cannot restore input routing", error);
            }
        }
        mInputRoutingSession = null;
        mInputRoutingOwner = null;
        mInputRoutingOwnerDeath = null;
        if (owner != null && ownerDeath != null) {
            owner.unlinkToDeath(ownerDeath, 0);
        }
    }

    private static void closeQuietly(final Closeable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (IOException ignored) {
            // Stream shutdown is best effort.
        }
    }

    private static String usefulMessage(final Throwable error) {
        final String message = error.getMessage();
        return message == null || message.isEmpty()
                ? error.getClass().getSimpleName() : message;
    }

    private abstract class OwnedStreamSession implements Runnable {
        final long requestId;
        final Process process;
        final ParcelFileDescriptor writeSide;
        final Thread thread;
        final IBinder ownerToken;
        final IBinder.DeathRecipient ownerDeathRecipient;
        volatile boolean stopped;
        boolean ownerLinked;

        OwnedStreamSession(
                final long requestId,
                final Process process,
                final ParcelFileDescriptor writeSide,
                final IBinder ownerToken,
                final String threadName) {
            this.requestId = requestId;
            this.process = process;
            this.writeSide = writeSide;
            this.ownerToken = ownerToken;
            thread = new Thread(this, threadName + requestId);
            thread.setDaemon(true);
            ownerDeathRecipient = () -> {
                Log.i(TAG, "stream owner died id=" + requestId);
                closeStream(requestId);
            };
        }

        synchronized void start() throws RemoteException {
            ownerToken.linkToDeath(ownerDeathRecipient, 0);
            ownerLinked = true;
            thread.start();
            onStarted();
        }

        synchronized void stop() {
            if (stopped) {
                return;
            }
            stopped = true;
            if (ownerLinked) {
                ownerToken.unlinkToDeath(ownerDeathRecipient, 0);
                ownerLinked = false;
            }
            interruptAuxiliaryThreads();
            closeCommandInput();
            awaitProcessExit();
            closeQuietly(writeSide);
            if (process.isAlive()) {
                process.destroy();
            }
            thread.interrupt();
        }

        void writeLine(final String line) throws IOException {
            throw new IOException("stream does not accept line input");
        }

        void onStarted() {
        }

        void interruptAuxiliaryThreads() {
        }

        abstract void closeCommandInput();

        private void awaitProcessExit() {
            try {
                process.waitFor(
                        STREAM_STOP_GRACE_MILLIS,
                        TimeUnit.MILLISECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void run() {
            try (InputStream input = process.getInputStream();
                    OutputStream output =
                            new ParcelFileDescriptor.AutoCloseOutputStream(
                                    writeSide)) {
                copyOutput(input, output);
            } catch (IOException error) {
                if (!stopped) {
                    Log.w(TAG,
                            "stream failed id=" + requestId,
                            error);
                }
            } finally {
                mStreams.remove(Long.valueOf(requestId), this);
                stop();
            }
        }

        void copyOutput(final InputStream input, final OutputStream output)
                throws IOException {
            final byte[] buffer = new byte[8192];
            int count;
            while (!stopped && (count = input.read(buffer)) >= 0) {
                output.write(buffer, 0, count);
            }
        }
    }

    private final class StreamSession extends OwnedStreamSession {
        final BufferedWriter commandWriter;
        final Thread heartbeatThread;

        StreamSession(
                final long requestId,
                final Process process,
                final ParcelFileDescriptor writeSide,
                final IBinder ownerToken,
                final boolean heartbeatEnabled) {
            super(requestId, process, writeSide, ownerToken,
                    "MagicDeskShellStream-");
            commandWriter = new BufferedWriter(new OutputStreamWriter(
                    process.getOutputStream(), StandardCharsets.UTF_8));
            if (heartbeatEnabled) {
                heartbeatThread = new Thread(
                        this::runHeartbeat,
                        "MagicDeskShellHeartbeat-" + requestId);
                heartbeatThread.setDaemon(true);
            } else {
                heartbeatThread = null;
            }
        }

        @Override
        void onStarted() {
            if (heartbeatThread != null) {
                heartbeatThread.start();
            }
        }

        @Override
        void interruptAuxiliaryThreads() {
            if (heartbeatThread != null) {
                heartbeatThread.interrupt();
            }
        }

        @Override
        void closeCommandInput() {
            closeQuietly(commandWriter);
        }

        @Override
        synchronized void writeLine(final String line) throws IOException {
            if (stopped) {
                throw new IOException("stream is stopped");
            }
            commandWriter.write(line == null ? "" : line);
            commandWriter.newLine();
            commandWriter.flush();
        }

        private void runHeartbeat() {
            while (!stopped) {
                try {
                    writeLine("ping");
                    RuntimeDelays.pauseInterruptibly(
                            RuntimeDelays.Reason.STREAM_HEARTBEAT,
                            HEARTBEAT_INTERVAL_MILLIS);
                } catch (IOException error) {
                    if (!stopped) {
                        Log.w(TAG,
                                "stream heartbeat failed id=" + requestId,
                                error);
                        closeStream(requestId);
                    }
                    return;
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private final class PtyStreamSession extends OwnedStreamSession {
        final DataOutputStream commandWriter;
        final CountDownLatch shellPidReady = new CountDownLatch(1);
        volatile PtyEndpoint endpoint;

        PtyStreamSession(
                final long requestId,
                final Process process,
                final ParcelFileDescriptor writeSide,
                final IBinder ownerToken) {
            super(requestId, process, writeSide, ownerToken,
                    "MagicDeskShellPty-");
            commandWriter = new DataOutputStream(process.getOutputStream());
        }

        @Override
        void closeCommandInput() {
            closeQuietly(commandWriter);
        }

        synchronized void writeBytes(final byte[] data) throws IOException {
            if (stopped) {
                throw new IOException("PTY is stopped");
            }
            if (data == null || data.length == 0) {
                return;
            }
            PtyControlProtocol.writeData(commandWriter, data);
            commandWriter.flush();
        }

        synchronized void resize(final int rows, final int columns)
                throws IOException {
            if (stopped) {
                throw new IOException("PTY is stopped");
            }
            PtyControlProtocol.writeResize(commandWriter, rows, columns);
            commandWriter.flush();
        }

        @Override
        void copyOutput(final InputStream input, final OutputStream output)
                throws IOException {
            try {
                endpoint = PtyControlProtocol.readEndpoint(input);
            } catch (IOException error) {
                shellPidReady.countDown();
                throw new IOException("invalid PTY shell process", error);
            }
            shellPidReady.countDown();
            super.copyOutput(input, output);
        }

        long processId() throws IOException {
            try {
                if (!shellPidReady.await(1, TimeUnit.SECONDS)) {
                    throw new IOException("PTY shell process is not ready");
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IOException("PTY directory lookup interrupted", error);
            }
            if (endpoint == null) {
                throw new IOException("PTY shell process is unavailable");
            }
            return endpoint.processId();
        }

        String workingDirectory() throws IOException {
            final long processId = processId();
            final String directory = new File(
                    "/proc/" + processId + "/cwd").toPath().toRealPath().toString();
            if (!directory.startsWith("/")) {
                throw new IOException("PTY shell directory is invalid");
            }
            return directory;
        }
    }
}
