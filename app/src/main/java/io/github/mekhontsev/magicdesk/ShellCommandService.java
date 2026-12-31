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
    private final java.util.Set<Long> mOpeningStreams = ConcurrentHashMap.newKeySet();
    private final ShellTaskObserverManager mTaskObserverManager;
    private final PlatformPointerDriver mPointerDriver;
    private final ShellDisplayRecordingSession mDisplayRecording;
    private final ShellDesktopDirectory mDesktopDirectory;
    private final ShellFileSystem mFileSystem;
    private final ShellVirtualDisplays mVirtualDisplays;
    private final ShellPointerGestures mGestures = new ShellPointerGestures();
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
        mDesktopDirectory = new ShellDesktopDirectory(java.nio.file.Path.of(ProfileSharedStorage.forClient(context).desktop));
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

    @Override public IUnixEndpoint openUnixEndpoint(String name, int expectedUid, int ioTimeoutMillis,
            boolean packets, IUnixConnectionReceiver receiver) {
        try {
            if (packets) return UnixSocketEndpoint.packets(name, expectedUid, ioTimeoutMillis, receiver);
            return new UnixSocketEndpoint(name, expectedUid, ioTimeoutMillis, receiver,
                    RuntimeDataPaths.privileged(Os.getuid()).temporary());
        }
        catch (IOException error) { throw FailureDiagnostics.binderFailure("Cannot create Unix endpoint", error); }
    }

    @Override public boolean readProjectionPrivacy(String transport) {
        final long identity = Binder.clearCallingIdentity();
        try {
            int userId = FrameworkUserApi.clientUserId(mContext);
            return PlatformDrivers.current().projection().readProjectionPrivacy(
                    PlatformProjectionDriver.Transport.valueOf(transport),
                    (authority, method, argument, request) -> FrameworkPrivilegedProcessApi.callProvider(
                            userId, authority, method, argument, request));
        } catch (ReflectiveOperationException | IOException | LinkageError error) {
            throw FailureDiagnostics.binderFailure("Cannot read projection privacy", error);
        } finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public void setProjectionFilter(String transport, boolean enabled) {
        final long identity = Binder.clearCallingIdentity();
        try {
            PlatformDrivers.current().projection().setProjectionFilter(
                    PlatformProjectionDriver.Transport.valueOf(transport), enabled);
        } catch (ReflectiveOperationException | IOException | LinkageError error) {
            throw FailureDiagnostics.binderFailure("Cannot change projection filter", error);
        } finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public String readSystemSwitch(String key) {
        final long identity = Binder.clearCallingIdentity();
        try {
            return FrameworkSystemSwitchApi.read(FrameworkUserApi.clientUserId(mContext),
                    SystemSettingSwitch.Key.valueOf(key)).name();
        } catch (ReflectiveOperationException | IOException error) {
            throw FailureDiagnostics.binderFailure("Cannot read system switch", error);
        } finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public void writeSystemSwitch(String key, String value) {
        final long identity = Binder.clearCallingIdentity();
        try {
            FrameworkSystemSwitchApi.write(FrameworkUserApi.clientUserId(mContext),
                    SystemSettingSwitch.Key.valueOf(key), SystemSettingSwitch.Value.valueOf(value));
        } catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("Cannot update system switch", error);
        } finally { Binder.restoreCallingIdentity(identity); }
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

    @Override public void configureCommandEnvironment(String endpoint, String apk, String renderProvider) {
        try { CommandShellEnvironment.configure(endpoint, apk, mContext.getApplicationInfo(), renderProvider); }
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
    public String initializeFramework(final int desktopToggle, final String settingError,
            final boolean windowGeometry) {
        FrameworkWindowingCompat.initialize(desktopToggle, settingError);
        FrameworkWindowGeometry.initialize(windowGeometry);
        // The app process need not have access to the service's framework APIs.
        return PlatformDrivers.current().windowing().scalePolicy().name();
    }

    @Override public DesktopDisplayInfo[] listDesktopDisplays() {
        return mVirtualDisplays.list();
    }

    @Override public boolean hasWindowDisplay(int displayId, String uniqueId, IBinder ownerToken) {
        return mVirtualDisplays.hasWindow(displayId, uniqueId, ownerToken);
    }

    @Override public DesktopDisplayInfo createVirtualDisplay(final int width,
            final int height, final int densityDpi, final boolean protectedContent,
            final boolean alwaysUnlocked, final boolean privateWindow, final IBinder ownerToken) {
        if (privateWindow && (protectedContent || alwaysUnlocked))
            throw new IllegalArgumentException("Invalid window display policy");
        return mVirtualDisplays.create(new VirtualDisplaySpec(width, height, densityDpi, protectedContent)
                .withAlwaysUnlocked(alwaysUnlocked), privateWindow, ownerToken);
    }

    @Override public void resizeWindowDisplay(int displayId, String uniqueId, IBinder ownerToken,
            int width, int height, int densityDpi) {
        mVirtualDisplays.resizeWindow(displayId, uniqueId, ownerToken, new VirtualDisplaySpec(width, height, densityDpi));
    }

    @Override public void startWindowActivity(int displayId, String uniqueId, IBinder ownerToken,
            android.content.ComponentName activity, Intent builtIn, int sourceDisplayId, String sourceUniqueId, int taskId,
            IWindowDisplayObserver observer) {
        if (builtIn != null && (taskId >= 0 || !activity.equals(builtIn.getComponent())
                || !BuildConfig.APPLICATION_ID.equals(activity.getPackageName())
                || BuiltInDesktopAppCatalog.windowTarget(activity.getClassName()) == null))
            throw new IllegalArgumentException("Invalid built-in window");
        mVirtualDisplays.watchWindow(displayId, uniqueId, ownerToken, observer);
        if (taskId >= 0) {
            mVirtualDisplays.borrowWindow(displayId, uniqueId, ownerToken, activity, sourceDisplayId,
                    sourceUniqueId, taskId);
            return;
        }
        // A PendingIntent retains the creator's UID. Android can report success but
        // launch on the phone if that UID cannot access the private display.
        Intent intent = builtIn == null ? Intent.makeMainActivity(activity) : new Intent(builtIn);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_MULTIPLE_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        try {
            FrameworkUserApi.startShellActivity(intent, FrameworkUserApi.clientUserId(mContext),
                    FrameworkActivityLaunchApi.options(displayId, true, null).toBundle());
        } catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("cannot place window Activity", error);
        }
    }

    @Override public void prepareWindowDrop(int displayId, String uniqueId, IBinder ownerToken) {
        mVirtualDisplays.prepareDrop(displayId, uniqueId, ownerToken);
    }

    @Override public void deliverWindowContent(int displayId, String uniqueId, IBinder ownerToken,
            int taskId, Intent content) {
        mVirtualDisplays.deliver(displayId, uniqueId, ownerToken, taskId, content);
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

    @Override public void awaitSystemTransitions() {
        try {
            FrameworkWindowCommitBarrier.awaitSystemTransitions();
        } catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("cannot settle window transitions", error);
        }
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
    public int readDisplayDensity(int displayId) {
        try {
            return FrameworkRuntime.current().displayDensity().read(displayId);
        } catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("cannot read display density display=" + displayId, error);
        }
    }

    @Override
    public int readPhoneDensityOverride(String stored) {
        final long identity = Binder.clearCallingIdentity();
        try { return FrameworkRuntime.current().displayDensity().phoneOverride(mContext, stored); }
        catch (ReflectiveOperationException error) { throw FailureDiagnostics.binderFailure("cannot read phone density", error); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override
    public void applyDisplayDensity(int displayId, int dpi) {
        final long identity = Binder.clearCallingIdentity();
        try {
            final var api = FrameworkRuntime.current().displayDensity();
            if (displayId == android.view.Display.DEFAULT_DISPLAY) api.apply(displayId, dpi, FrameworkDisplayDensityApi.phoneUser(mContext));
            else api.apply(displayId, dpi);
        } catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("cannot apply display density display=" + displayId, error);
        } finally { Binder.restoreCallingIdentity(identity); }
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
    public ShellCommandResult execute(final String command) {
        if (command == null || command.isEmpty()) {
            return new ShellCommandResult(-1, "empty command");
        }
        try {
            final Process process = ShellExecutionEnvironment.command(mContext, command)
                    .redirectErrorStream(true)
                    .start();
            final BoundedProcessRunner.Result result =
                    BoundedProcessRunner.run(process);
            return new ShellCommandResult(result.exitCode, result.output, result.truncated);
        } catch (IOException error) {
            return new ShellCommandResult(-1, usefulMessage(error));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return new ShellCommandResult(-1, "command interrupted");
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
    public void launchShortcutOnDisplay(String packageName, String shortcutId, int displayId, Rect bounds) {
        try {
            ShellShortcutGateway.launch(mContext, packageName, shortcutId,
                    FrameworkActivityLaunchApi.options(displayId, bounds == null, bounds).toBundle());
        } catch (ReflectiveOperationException error) {
            throw FailureDiagnostics.binderFailure("shell shortcut placement failed", error);
        }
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
            final int outputHeight, String baseline, boolean metadataOnly) {
        final DisplayCaptureSource source =
                DisplayCaptureSource.parse(captureSource);
        final Rect crop = new Rect(left, top, right, bottom);
        if (crop.isEmpty()) {
            throw new IllegalArgumentException("invalid display capture size");
        }
        CaptureRequest.requireDisplayOutput(outputWidth, outputHeight);
        try {
            return CapturePngPipe.open(() -> DisplayPixelProbe.captureBitmap(
                    source, crop, outputWidth, outputHeight), baseline, metadataOnly);
        } catch (IOException error) {
            throw new IllegalStateException(
                    "cannot create display capture pipe", error);
        }
    }

    @Override
    public TaskCapture openTaskCapture(final int taskId, final Rect region,
            final int maxWidth, final int maxHeight, String baseline, boolean metadataOnly) {
        if (maxWidth < 0 || maxHeight < 0 || maxWidth > 8192 || maxHeight > 8192) {
            throw new IllegalArgumentException("invalid task capture size");
        }
        FrameworkTaskCaptureApi.Frame frame = null;
        try {
            frame = FrameworkRuntime.current().taskCapture().capture(taskId, region);
            // Scale before encoding: a preview must not pay for a full-resolution PNG.
            final Bitmap bitmap = CaptureScaling.fit(frame.bitmap(), maxWidth, maxHeight);
            frame = new FrameworkTaskCaptureApi.Frame(frame.info(), bitmap);
            return new TaskCapture(frame.info(), CapturePngPipe.open(() -> bitmap, baseline, metadataOnly));
        } catch (IllegalArgumentException | Error error) {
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
        final var bounds = CaptureRequest.pixelBounds(xCoordinates, yCoordinates);
        Bitmap bitmap = null;
        try {
            bitmap = DisplayPixelProbe.captureBitmap(
                    DisplayCaptureSource.parse(captureSource),
                    new Rect(bounds.left(), bounds.top(), bounds.right(), bounds.bottom()),
                    bounds.width(), bounds.height());
            final int[] colors = new int[xCoordinates.length];
            for (int index = 0; index < colors.length; index++) {
                colors[index] = bitmap.getPixel(
                        xCoordinates[index] - bounds.left(),
                        yCoordinates[index] - bounds.top());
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
                    HardwareKeyboardLayoutCommand.executeSelection(mode, descriptor, FrameworkUserApi.clientUserId(mContext));
            return (result.isAvailable() ? new HardwareKeyboardLayouts.Selection(result.descriptor, result.code, result.name)
                    : HardwareKeyboardLayouts.Selection.NONE).toJson();
        } catch (ReflectiveOperationException | org.json.JSONException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot update hardware keyboard layout: "
                            + usefulMessage(error),
                    error);
        }
    }

    @Override
    public String getHardwareKeyboardLayouts() {
        try {
            return HardwareKeyboardLayoutCommand.snapshot(FrameworkUserApi.clientUserId(mContext)).toJson();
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
        try {
            var builder = ProcessPtyTransport.builder(mContext, workingDirectory, rows, columns,
                    TerminalLaunchEnvironment.decode(environment));
            return admitStream(requestId, builder, (process, output) ->
                    new PtyStreamSession(requestId, process, output, ownerToken));
        } catch (IOException | RemoteException error) {
            throw new IllegalStateException("cannot open PTY: " + usefulMessage(error), error);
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
    public FrameworkTaskInventory readTaskSnapshots(
            final int displayId,
            final int limit) {
        try {
            return new FrameworkTaskInventory(FrameworkTaskSnapshotSource.readArray(
                    HiddenTaskApi.getService(),
                    displayId,
                    Math.max(1, Math.min(limit, 200)),
                    FrameworkRuntime.current().windowingCompat()));
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot read framework task snapshots: "
                            + usefulMessage(error),
                    error);
        }
    }

    @Override
    public FrameworkTaskInventory readTaskInventory(int displayId) {
        try {
            return FrameworkTaskSnapshotSource.readInventory(HiddenTaskApi.getService(), displayId,
                    FrameworkRuntime.current().windowingCompat());
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot read framework task inventory: " + usefulMessage(error), error);
        }
    }

    @Override
    public boolean closeApplicationTask(int displayId, int taskId, int userId, String packageName) {
        try {
            return TaskControlCommand.closeApplication(HiddenTaskApi.getService(),
                    displayId, taskId, userId, packageName);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot close task: " + usefulMessage(error), error);
        }
    }

    @Override
    public FrameworkTaskSnapshot findLiveTask(int displayId, int taskId) {
        if (taskId < 0) throw new IllegalArgumentException("task id is required");
        try {
            return FrameworkTaskSnapshotSource.findTask(HiddenTaskApi.getService(), displayId, taskId);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot resolve framework task: " + usefulMessage(error), error);
        }
    }

    @Override
    public FrameworkTaskInventory readDiagnosticTaskSnapshots(
            final int displayId,
            final int limit) {
        try {
            return new FrameworkTaskInventory(FrameworkTaskSnapshotSource.readDiagnosticArray(
                    HiddenTaskApi.getService(),
                    displayId,
                    Math.max(1, Math.min(limit, 200)),
                    FrameworkRuntime.current().windowingCompat()));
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
    public void setPhoneTouchpadTask(ITaskObserverCallback callback, int taskId) {
        mTaskObserverManager.setPhoneTouchpadTask(callback, taskId);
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
    public IPointerGesture openPointerGesture(int displayId, int button, IBinder owner) {
        try {
            var display = DesktopDisplayCatalog.require(mVirtualDisplays.list(), displayId, null);
            return mGestures.open(display, button, owner);
        } catch (IOException error) {
            throw new IllegalStateException("Cannot open pointer gesture", error);
        }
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
            final IBinder.DeathRecipient ownerDeath = () -> stopInputRoutingForOwner(ownerToken);
            try {
                session = DisplayInputRoutingSession.open(
                        displayId, desktopShortcuts);
                final int[] result = { session.displayId(), session.associationCount() };
                ownerToken.linkToDeath(ownerDeath, 0);
                mInputRoutingSession = session;
                mInputRoutingOwner = ownerToken;
                mInputRoutingOwnerDeath = ownerDeath;
                return result;
            } catch (Exception error) {
                if (session != null) {
                    try {
                        session.close();
                    } catch (IOException | RuntimeException cleanup) {
                        ResourceCleanup.combine(error, cleanup);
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
    public int setInputKeyboardPlacement(final IBinder ownerToken, final boolean onAppDisplay) {
        synchronized (mInputRoutingLock) {
            if (ownerToken == null || !ownerToken.equals(mInputRoutingOwner)
                    || mInputRoutingSession == null) {
                throw new IllegalStateException("input routing owner is no longer active");
            }
            try {
                return mInputRoutingSession.setKeyboardPlacement(onAppDisplay);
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
            final int displayId, final String uniqueId,
            final String outputPath,
            final int width,
            final int height,
            final int bitrateMbps,
            final String audioMode,
            final IRecordingOutput ownerToken) {
        return mDisplayRecording.start(
                displayId, uniqueId,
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
    public DesktopFileInventory listDesktopFiles() {
        return new DesktopFileInventory(mDesktopDirectory.list());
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
    public BinderPayload readInputSnapshot() {
        try {
            return FrameworkInputSnapshotSource.capture();
        } catch (IOException error) {
            throw new IllegalStateException(usefulMessage(error), error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("input snapshot interrupted", error);
        }
    }

    @Override
    public BinderPayload readDesktopState() {
        byte[] bytes = mDesktopDirectory.readState();
        return bytes == null ? null : new BinderPayload(bytes);
    }

    @Override
    public void writeDesktopState(final BinderPayload encodedState) {
        mDesktopDirectory.writeState(encodedState == null ? null : encodedState.bytes);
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
            final long inode,
            final boolean followLink) {
        return mFileSystem.openVerified(
                absolutePath, mode, deviceId, inode, followLink);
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

    @Override public StagedAppUpdate prepareMagicDeskUpdate(ParcelFileDescriptor apk, String sha256, int userId) {
        return ShellAppUpdate.prepare(mContext, apk, sha256, userId);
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
                match,
                FrameworkUserApi.userId(UserHandle.getUserHandleForUid(Binder.getCallingUid())));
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
        try {
            var builder = ShellExecutionEnvironment.command(mContext, command).redirectErrorStream(true);
            return admitStream(requestId, builder, (process, output) ->
                    new StreamSession(requestId, process, output, ownerToken, heartbeatEnabled));
        } catch (IOException | RemoteException error) {
            throw new IllegalStateException("cannot open command stream: " + usefulMessage(error), error);
        }
    }

    private ParcelFileDescriptor admitStream(long requestId, ProcessBuilder builder,
            java.util.function.BiFunction<CommandInputProcess, ParcelFileDescriptor, OwnedStreamSession> create)
            throws IOException, RemoteException {
        if (!mOpeningStreams.add(requestId)) throw new IllegalStateException("stream is opening: " + requestId);
        try {
            if (mStreams.containsKey(requestId)) throw new IllegalStateException("stream is active: " + requestId);
            return startReservedStream(requestId, builder, create);
        } finally { mOpeningStreams.remove(requestId); }
    }

    private ParcelFileDescriptor startReservedStream(long requestId, ProcessBuilder builder,
            java.util.function.BiFunction<CommandInputProcess, ParcelFileDescriptor, OwnedStreamSession> create)
            throws IOException, RemoteException {
        final var pipe = ParcelFileDescriptor.createPipe();
        CommandInputProcess child = null;
        OwnedStreamSession session = null;
        boolean admitted = false;
        try {
            child = CommandInputProcess.start(builder);
            session = create.apply(child, pipe[1]);
            mStreams.put(requestId, session);
            session.start();
            admitted = true;
            return pipe[0];
        } finally {
            if (!admitted) {
                closeQuietly(pipe[0]);
                try {
                    if (child != null) {
                        closeQuietly(child.input());
                        child.process().destroyForcibly();
                    }
                } finally {
                    if (session == null) closeQuietly(pipe[1]);
                    else session.finish();
                }
            }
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
        int status = 0;
        try {
            ResourceCleanup.run(mGestures::close, mBackgroundWork::close, mUiAutomation::close,
                    () -> stopInputRoutingForOwner(null), mVirtualDisplays::close,
                    mDisplayRecording::close, mDesktopDirectory::close, mFileSystem::close,
                    mTaskObserverManager::close,
                    () -> ResourceCleanup.all(new ArrayList<>(mStreams.values()), OwnedStreamSession::finish, null));
            Log.i(TAG, "command service stopped");
        } catch (RuntimeException | Error error) {
            status = 1;
            Log.e(TAG, "command service shutdown failed", error);
        } finally {
            System.exit(status);
        }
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
        final Closeable commandInput;
        final ParcelFileDescriptor writeSide;
        final Thread thread;
        final IBinder ownerToken;
        final IBinder.DeathRecipient ownerDeathRecipient;
        volatile boolean stopped;
        boolean ownerLinked;

        OwnedStreamSession(
                final long requestId,
                final CommandInputProcess child,
                final ParcelFileDescriptor writeSide,
                final IBinder ownerToken,
                final String threadName) {
            this.requestId = requestId;
            this.process = child.process();
            commandInput = child.input();
            this.writeSide = writeSide;
            this.ownerToken = ownerToken;
            thread = new Thread(this, threadName + requestId);
            thread.setDaemon(true);
            ownerDeathRecipient = () -> {
                Log.i(TAG, "stream owner died id=" + requestId);
                finish();
            };
        }

        synchronized void start() throws RemoteException {
            if (stopped) throw new IllegalStateException("stream closed before startup");
            ownerToken.linkToDeath(ownerDeathRecipient, 0);
            ownerLinked = true;
            thread.start();
            onStarted();
        }

        void finish() {
            mStreams.remove(requestId, this);
            stop();
        }

        synchronized void stop() {
            if (stopped) {
                return;
            }
            stopped = true;
            try {
                ResourceCleanup.run(
                        () -> { if (ownerLinked) ownerToken.unlinkToDeath(ownerDeathRecipient, 0); },
                        this::interruptAuxiliaryThreads, () -> closeQuietly(commandInput), this::awaitProcessExit,
                        () -> closeQuietly(writeSide), () -> { if (process.isAlive()) process.destroy(); },
                        thread::interrupt);
            } catch (RuntimeException error) {
                Log.w(TAG, "stream cleanup failed id=" + requestId, error);
            }
        }

        void writeLine(final String line) throws IOException {
            throw new IOException("stream does not accept line input");
        }

        void onStarted() {
        }

        void interruptAuxiliaryThreads() {
        }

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
                finish();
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
                final CommandInputProcess child,
                final ParcelFileDescriptor writeSide,
                final IBinder ownerToken,
                final boolean heartbeatEnabled) {
            super(requestId, child, writeSide, ownerToken,
                    "MagicDeskShellStream-");
            commandWriter = new BufferedWriter(new OutputStreamWriter(
                    child.writer(), StandardCharsets.UTF_8));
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
        void writeLine(final String line) throws IOException {
            synchronized (commandWriter) {
                if (stopped) throw new IOException("stream is stopped");
                commandWriter.write(line == null ? "" : line);
                commandWriter.newLine();
                commandWriter.flush();
            }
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
                        finish();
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
                final CommandInputProcess child,
                final ParcelFileDescriptor writeSide,
                final IBinder ownerToken) {
            super(requestId, child, writeSide, ownerToken,
                    "MagicDeskShellPty-");
            commandWriter = new DataOutputStream(child.writer());
        }

        void writeBytes(final byte[] data) throws IOException {
            synchronized (commandWriter) {
                if (stopped) throw new IOException("PTY is stopped");
                if (data == null || data.length == 0) return;
                PtyControlProtocol.writeData(commandWriter, data);
                commandWriter.flush();
            }
        }

        void resize(final int rows, final int columns) throws IOException {
            synchronized (commandWriter) {
                if (stopped) throw new IOException("PTY is stopped");
                PtyControlProtocol.writeResize(commandWriter, rows, columns);
                commandWriter.flush();
            }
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
