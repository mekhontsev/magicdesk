package io.github.mekhontsev.magicdesk.platform.nubia;

import io.github.mekhontsev.magicdesk.CompatibilityDiagnostics;
import io.github.mekhontsev.magicdesk.ShellAccess;
import io.github.mekhontsev.magicdesk.ShellCommandLine;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

final class RedmagicHardwareController {
    enum FanMode {
        SYSTEM,
        OFF,
        AUTO,
        EXTREME
    }

    enum PumpMode {
        SYSTEM,
        OFF,
        SLOW,
        MEDIUM,
        FAST
    }

    interface Listener {
        void onHardwareStateChanged(RedmagicHardwareSnapshot snapshot);
    }

    interface ResultCallback {
        void onComplete(boolean success);
    }

    private static final String TAG = "MagicDeskHardware";
    private static final String PREFS = "magicdesk_redmagic_hardware";
    private static final String OWNER_VENDOR_FAN_ACTIVE =
            "owner_vendor_fan_active";
    private static final String OWNER_VENDOR_PUMP_ACTIVE =
            "owner_vendor_pump_active";
    private static final String BASELINE_VENDOR_FAN_MANUAL =
            "baseline_vendor_fan_manual";
    private static final String BASELINE_VENDOR_FAN_MODE =
            "baseline_vendor_fan_mode";
    private static final String BASELINE_VENDOR_FAN_NAMESPACE =
            "baseline_vendor_fan_namespace";
    private static final String BASELINE_VENDOR_PUMP_MAIN =
            "baseline_vendor_pump_main";
    private static final String BASELINE_VENDOR_PUMP_FLOW =
            "baseline_vendor_pump_flow";
    private static final String BASELINE_VENDOR_PUMP_NAMESPACE =
            "baseline_vendor_pump_namespace";
    private static final String ABSENT_SETTING = "__magicdesk_absent__";
    private static final long POLL_SECONDS = 4;
    // Positional arguments are thermal zone directories. Use only shell builtins per sensor.
    static final String READ_THERMAL_ZONES = "for z do t= v=; "
            + "{ IFS= read -r t || [ -n \"$t\" ]; } < \"$z/type\" || continue; "
            + "{ IFS= read -r v || [ -n \"$v\" ]; } < \"$z/temp\" || continue; "
            + "printf 'thermal=%s|%s\\n' \"$t\" \"$v\"; done 2>/dev/null";

    private static final String VENDOR_FAN_MANUAL =
            RedmagicHardwareSettings.FAN_MANUAL;
    private static final String VENDOR_FAN_MODE =
            RedmagicHardwareSettings.FAN_MODE;
    private static final String VENDOR_FAN_EFFECTIVE =
            RedmagicHardwareSettings.FAN_EFFECTIVE;
    private static final String VENDOR_PUMP_MAIN =
            RedmagicHardwareSettings.PUMP_MAIN;
    private static final String VENDOR_PUMP_FLOW =
            RedmagicHardwareSettings.PUMP_FLOW;
    private static final String VENDOR_PUMP_EFFECTIVE =
            RedmagicHardwareSettings.PUMP_EFFECTIVE;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object CONTROL_LOCK = new Object();
    private static final Set<Listener> LISTENERS =
            new CopyOnWriteArraySet<>();
    private static volatile ScheduledExecutorService sExecutor;
    private static ScheduledFuture<?> sPollTask;
    private static SharedPreferences sPreferences;
    private static volatile RedmagicHardwareSnapshot sSnapshot =
            RedmagicHardwareSnapshot.UNAVAILABLE;
    private static volatile FanMode sFanMode = FanMode.SYSTEM;
    private static volatile PumpMode sPumpMode = PumpMode.SYSTEM;
    private static volatile boolean sStopping;
    // May be set while a previous executor is still completing asynchronous stop.
    private static SharedPreferences sRequestedPreferences;

    private RedmagicHardwareController() {
    }

    static synchronized void start(final Context context) {
        if (!ShellAccess.isReady()) {
            return;
        }
        sRequestedPreferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (sStopping || sExecutor != null) {
            return;
        }
        startRequestedContextLocked();
    }

    private static void startRequestedContextLocked() {
        sPreferences = sRequestedPreferences;
        if (sPreferences == null) {
            return;
        }
        sStopping = false;
        sExecutor = Executors.newSingleThreadScheduledExecutor(
                new ThreadFactory() {
                    @Override
                    public Thread newThread(final Runnable runnable) {
                        final Thread thread =
                                new Thread(runnable, "MagicDeskHardware");
                        thread.setDaemon(true);
                        return thread;
                    }
                });
        if (canControlHardware()) {
            sExecutor.execute(
                    RedmagicHardwareController::recoverBaselineIfNeeded);
        }
        sExecutor.execute(RedmagicHardwareController::pollInternal);
        updatePollingLocked(POLL_SECONDS);
    }

    static synchronized void stop() {
        sRequestedPreferences = null;
        if (sStopping) {
            return;
        }
        sStopping = true;
        cancelPollingLocked();
        final ScheduledExecutorService executor = sExecutor;
        if (executor == null) {
            clearStoppedState();
            sStopping = false;
            return;
        }
        executor.execute(() -> {
            try {
                synchronized (CONTROL_LOCK) {
                    if (!restoreBaselineIfOwned()) Log.w(TAG, "hardware state remains owned after runtime stop");
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "hardware restoration failed at runtime stop", error);
            } finally {
                finishStop(executor);
            }
        });
        executor.shutdown();
    }

    private static synchronized void finishStop(ScheduledExecutorService executor) {
        if (sExecutor != executor) return;
        sExecutor = null;
        clearStoppedState();
        sStopping = false;
        if (sRequestedPreferences != null && ShellAccess.isReady()) startRequestedContextLocked();
    }

    private static void clearStoppedState() {
        sFanMode = FanMode.SYSTEM;
        sPumpMode = PumpMode.SYSTEM;
        sSnapshot = RedmagicHardwareSnapshot.UNAVAILABLE;
        notifyListeners();
        sPreferences = null;
    }

    static synchronized void addListener(final Listener listener) {
        if (!LISTENERS.add(listener)) return;
        try {
            updatePollingLocked(0L);
        } catch (RuntimeException | Error failure) {
            LISTENERS.remove(listener);
            throw failure;
        }
    }

    static synchronized void removeListener(final Listener listener) {
        if (LISTENERS.remove(listener) && LISTENERS.isEmpty()) cancelPollingLocked();
    }

    static RedmagicHardwareSnapshot snapshot() {
        return sSnapshot;
    }

    static FanMode fanMode() {
        return sFanMode;
    }

    static PumpMode pumpMode() {
        return sPumpMode;
    }

    static void setFanMode(final FanMode mode, final ResultCallback callback) {
        submitControl(() -> mode != null && canControlHardware() && applyVendorFanMode(mode), callback);
    }

    static void setPumpMode(final PumpMode mode, final ResultCallback callback) {
        submitControl(() -> mode != null && canControlHardware() && applyVendorPumpMode(mode), callback);
    }

    static void restoreChangedState(final ResultCallback callback) {
        if (sExecutor == null && !sStopping) {
            complete(callback, true);
            return;
        }
        submitControl(() -> {
            if (!restoreBaselineIfOwned()) return false;
            sFanMode = FanMode.SYSTEM;
            sPumpMode = PumpMode.SYSTEM;
            pollInternal();
            return true;
        }, callback);
    }

    private static void submitControl(final BooleanSupplier operation, final ResultCallback callback) {
        final ScheduledExecutorService executor = sExecutor;
        if (executor == null || sStopping) {
            complete(callback, false);
            return;
        }
        try {
            executor.execute(() -> {
                boolean success = false;
                try {
                    synchronized (CONTROL_LOCK) {
                        success = !sStopping && operation.getAsBoolean();
                    }
                } catch (RuntimeException error) {
                    Log.w(TAG, "hardware control failed", error);
                }
                complete(callback, success);
            });
        } catch (RejectedExecutionException error) {
            complete(callback, false);
        }
    }

    private static void recoverBaselineIfNeeded() {
        synchronized (CONTROL_LOCK) {
            if (hasOwnedState()) {
                Log.w(TAG,
                        "recovering hardware state left by an interrupted session");
                restoreBaselineIfOwned();
            }
        }
    }

    private static void pollInternal() {
        final RedmagicHardwareSnapshot snapshot = readSnapshot();
        sSnapshot = snapshot;
        notifyListeners();
    }

    private static void updatePollingLocked(final long initialDelaySeconds) {
        if (sExecutor == null || sExecutor.isShutdown()
                || LISTENERS.isEmpty() || sStopping) {
            cancelPollingLocked();
            return;
        }
        if (sPollTask != null && !sPollTask.isDone()) {
            return;
        }
        sPollTask = sExecutor.scheduleWithFixedDelay(
                RedmagicHardwareController::pollInternal,
                initialDelaySeconds,
                POLL_SECONDS,
                TimeUnit.SECONDS);
    }

    private static void cancelPollingLocked() {
        if (sPollTask != null) {
            sPollTask.cancel(false);
            sPollTask = null;
        }
    }

    private static boolean applyVendorFanMode(final FanMode mode) {
        final boolean success;
        if (mode == FanMode.SYSTEM) {
            success = restoreVendorFanState();
        } else if (!captureVendorFanBaseline()) {
            success = false;
        } else {
            final RedmagicSettingsNamespace namespace = ownedNamespace(
                    BASELINE_VENDOR_FAN_NAMESPACE);
            if (mode == FanMode.OFF) {
                success = writeVendorSettings(
                        settingPut(namespace, VENDOR_FAN_MANUAL, "0"),
                        settingEquals(namespace, VENDOR_FAN_MANUAL, "0"));
            } else if (mode == FanMode.AUTO) {
                success = writeVendorSettings(
                        settingPut(namespace, VENDOR_FAN_MODE, "1")
                                + settingPut(
                                        namespace,
                                        VENDOR_FAN_MANUAL,
                                        "1"),
                        settingEquals(namespace, VENDOR_FAN_MODE, "1")
                                + settingEquals(
                                        namespace,
                                        VENDOR_FAN_MANUAL,
                                        "1"));
            } else {
                success = writeVendorSettings(
                        settingPut(namespace, VENDOR_FAN_MODE, "0")
                                + settingPut(
                                        namespace,
                                        VENDOR_FAN_MANUAL,
                                        "1"),
                        settingEquals(namespace, VENDOR_FAN_MODE, "0")
                                + settingEquals(
                                        namespace,
                                        VENDOR_FAN_MANUAL,
                                        "1"));
            }
        }
        if (success) {
            sFanMode = mode;
            notifyListeners();
        }
        return success;
    }

    private static boolean applyVendorPumpMode(final PumpMode mode) {
        final boolean success;
        if (mode == PumpMode.SYSTEM) {
            success = restoreVendorPumpState();
        } else if (!captureVendorPumpBaseline()) {
            success = false;
        } else {
            final RedmagicSettingsNamespace namespace = ownedNamespace(
                    BASELINE_VENDOR_PUMP_NAMESPACE);
            if (mode == PumpMode.OFF) {
                success = writeVendorSettings(
                        settingPut(namespace, VENDOR_PUMP_MAIN, "0"),
                        settingEquals(namespace, VENDOR_PUMP_MAIN, "0"));
            } else {
                final String flow = mode == PumpMode.SLOW
                        ? "low" : (mode == PumpMode.MEDIUM ? "mid" : "fast");
                success = writeVendorSettings(
                        settingPut(namespace, VENDOR_PUMP_FLOW, flow)
                                + settingPut(
                                        namespace,
                                        VENDOR_PUMP_MAIN,
                                        "1"),
                        settingEquals(namespace, VENDOR_PUMP_FLOW, flow)
                                + settingEquals(
                                        namespace,
                                        VENDOR_PUMP_MAIN,
                                        "1"));
            }
        }
        if (success) {
            sPumpMode = mode;
            notifyListeners();
        }
        return success;
    }

    private static RedmagicHardwareSnapshot readSnapshot() {
        if (!ShellAccess.isReady()) {
            return RedmagicHardwareSnapshot.UNAVAILABLE;
        }
        try {
            return RedmagicHardwareSnapshot.parse(
                    ShellAccess.run("set -- /sys/class/thermal/thermal_zone*; " + READ_THERMAL_ZONES
                            + vendorMonitoringCommand()));
        } catch (IOException | RuntimeException error) {
            Log.w(TAG, "Shell thermal read failed", error);
            CompatibilityDiagnostics.record(
                    "REDMAGIC-HW-MONITOR-001",
                    "Could not read RedMagic thermal sensors",
                    "shell=" + ShellAccess.statusLabel(),
                    error);
            return RedmagicHardwareSnapshot.UNAVAILABLE;
        }
    }

    private static String vendorMonitoringCommand() {
        return "; fe=$(/system/bin/settings get global "
                + VENDOR_FAN_EFFECTIVE + "); "
                + "case \"$fe\" in 0|1) "
                + "printf 'node.fan_enable=%s\\n' \"$fe\";; esac; "
                + "pe=$(/system/bin/settings get system "
                + VENDOR_PUMP_EFFECTIVE + "); "
                + "case \"$pe\" in 0|1) "
                + "printf 'node.pump_enable=%s\\n' \"$pe\";; esac; "
                + RedmagicHardwareSettings.readCommand(VENDOR_PUMP_MAIN, VENDOR_PUMP_FLOW);
    }

    private static boolean captureVendorFanBaseline() {
        final SharedPreferences preferences = preferences();
        if (preferences.getBoolean(OWNER_VENDOR_FAN_ACTIVE, false)) {
            return true;
        }
        final RedmagicHardwareSettings.Snapshot output = readVendorSettings(
                VENDOR_FAN_MANUAL, VENDOR_FAN_MODE);
        final RedmagicSettingsNamespace namespace = output == null
                ? null : output.selectNamespace(
                        VENDOR_FAN_MANUAL, VENDOR_FAN_MODE);
        if (namespace == null) {
            return false;
        }
        final String manual = settingFromOutput(
                output, namespace, VENDOR_FAN_MANUAL);
        final String mode = settingFromOutput(
                output, namespace, VENDOR_FAN_MODE);
        if (manual == null || mode == null) {
            return false;
        }
        return preferences.edit()
                .putString(BASELINE_VENDOR_FAN_MANUAL, manual)
                .putString(BASELINE_VENDOR_FAN_MODE, mode)
                .putString(
                        BASELINE_VENDOR_FAN_NAMESPACE,
                        namespace.shellName)
                .putBoolean(OWNER_VENDOR_FAN_ACTIVE, true)
                .commit();
    }

    private static boolean captureVendorPumpBaseline() {
        final SharedPreferences preferences = preferences();
        if (preferences.getBoolean(OWNER_VENDOR_PUMP_ACTIVE, false)) {
            return true;
        }
        final RedmagicHardwareSettings.Snapshot output = readVendorSettings(
                VENDOR_PUMP_MAIN, VENDOR_PUMP_FLOW);
        final RedmagicSettingsNamespace namespace = output == null
                ? null : output.selectNamespace(
                        VENDOR_PUMP_MAIN, VENDOR_PUMP_FLOW);
        if (namespace == null) {
            return false;
        }
        final String main = settingFromOutput(
                output, namespace, VENDOR_PUMP_MAIN);
        final String flow = settingFromOutput(
                output, namespace, VENDOR_PUMP_FLOW);
        if (main == null || flow == null) {
            return false;
        }
        return preferences.edit()
                .putString(BASELINE_VENDOR_PUMP_MAIN, main)
                .putString(BASELINE_VENDOR_PUMP_FLOW, flow)
                .putString(
                        BASELINE_VENDOR_PUMP_NAMESPACE,
                        namespace.shellName)
                .putBoolean(OWNER_VENDOR_PUMP_ACTIVE, true)
                .commit();
    }

    private static boolean restoreBaselineIfOwned() {
        if (!ShellAccess.isReady()) return !hasOwnedState();
        final boolean vendorFan = restoreVendorFanState();
        final boolean vendorPump = restoreVendorPumpState();
        return vendorFan && vendorPump;
    }

    private static boolean restoreVendorFanState() {
        final SharedPreferences preferences = preferences();
        if (!preferences.getBoolean(OWNER_VENDOR_FAN_ACTIVE, false)) {
            return true;
        }
        if (!preferences.contains(BASELINE_VENDOR_FAN_MANUAL)
                || !preferences.contains(BASELINE_VENDOR_FAN_MODE)) {
            return false;
        }
        final String manual = preferences.getString(
                BASELINE_VENDOR_FAN_MANUAL, ABSENT_SETTING);
        final String mode = preferences.getString(
                BASELINE_VENDOR_FAN_MODE, ABSENT_SETTING);
        final RedmagicSettingsNamespace namespace = ownedNamespace(
                BASELINE_VENDOR_FAN_NAMESPACE);
        final boolean success = writeVendorSettings(
                settingPut(namespace, VENDOR_FAN_MANUAL, "0")
                        + restoreSetting(namespace, VENDOR_FAN_MODE, mode)
                        + restoreSetting(
                                namespace,
                                VENDOR_FAN_MANUAL,
                                manual),
                settingEquals(
                        namespace,
                        VENDOR_FAN_MODE,
                        expectedSetting(mode))
                        + settingEquals(
                                namespace,
                                VENDOR_FAN_MANUAL,
                                expectedSetting(manual)));
        if (!success) {
            recordVendorRestoreFailure("fan");
            return false;
        }
        return preferences.edit()
                .remove(OWNER_VENDOR_FAN_ACTIVE)
                .remove(BASELINE_VENDOR_FAN_MANUAL)
                .remove(BASELINE_VENDOR_FAN_MODE)
                .remove(BASELINE_VENDOR_FAN_NAMESPACE)
                .commit();
    }

    private static boolean restoreVendorPumpState() {
        final SharedPreferences preferences = preferences();
        if (!preferences.getBoolean(OWNER_VENDOR_PUMP_ACTIVE, false)) {
            return true;
        }
        if (!preferences.contains(BASELINE_VENDOR_PUMP_MAIN)
                || !preferences.contains(BASELINE_VENDOR_PUMP_FLOW)) {
            return false;
        }
        final String main = preferences.getString(
                BASELINE_VENDOR_PUMP_MAIN, ABSENT_SETTING);
        final String flow = preferences.getString(
                BASELINE_VENDOR_PUMP_FLOW, ABSENT_SETTING);
        final RedmagicSettingsNamespace namespace = ownedNamespace(
                BASELINE_VENDOR_PUMP_NAMESPACE);
        final boolean success = writeVendorSettings(
                settingPut(namespace, VENDOR_PUMP_MAIN, "0")
                        + restoreSetting(namespace, VENDOR_PUMP_FLOW, flow)
                        + restoreSetting(
                                namespace,
                                VENDOR_PUMP_MAIN,
                                main),
                settingEquals(
                        namespace,
                        VENDOR_PUMP_FLOW,
                        expectedSetting(flow))
                        + settingEquals(
                                namespace,
                                VENDOR_PUMP_MAIN,
                                expectedSetting(main)));
        if (!success) {
            recordVendorRestoreFailure("pump");
            return false;
        }
        return preferences.edit()
                .remove(OWNER_VENDOR_PUMP_ACTIVE)
                .remove(BASELINE_VENDOR_PUMP_MAIN)
                .remove(BASELINE_VENDOR_PUMP_FLOW)
                .remove(BASELINE_VENDOR_PUMP_NAMESPACE)
                .commit();
    }

    private static boolean hasOwnedState() {
        final SharedPreferences preferences = preferences();
        return preferences.getBoolean(OWNER_VENDOR_FAN_ACTIVE, false)
                || preferences.getBoolean(OWNER_VENDOR_PUMP_ACTIVE, false);
    }

    private static boolean canControlHardware() {
        return ShellAccess.isReady();
    }

    private static RedmagicHardwareSettings.Snapshot readVendorSettings(
            final String first,
            final String second) {
        if (!isKnownVendorSetting(first) || !isKnownVendorSetting(second)) {
            return null;
        }
        try {
            return RedmagicHardwareSettings.read(
                    ShellAccess::run, first, second);
        } catch (IOException error) {
            Log.w(TAG, "vendor hardware settings read failed", error);
            CompatibilityDiagnostics.record(
                    "REDMAGIC-HW-VENDOR-READ-001",
                    "Could not read RedMagic hardware settings",
                    "shell=" + ShellAccess.statusLabel(),
                    error);
            return null;
        }
    }

    private static String settingFromOutput(
            final RedmagicHardwareSettings.Snapshot output,
            final RedmagicSettingsNamespace namespace,
            final String key) {
        if (output == null || namespace == null
                || !isKnownVendorSetting(key)) {
            return null;
        }
        final String value = output.value(namespace, key);
        return value == null
                ? null
                : (value.isEmpty() || "null".equals(value)
                        ? ABSENT_SETTING : value);
    }

    private static RedmagicSettingsNamespace ownedNamespace(
            final String preferenceKey) {
        final String stored = preferences().getString(
                preferenceKey, RedmagicSettingsNamespace.SYSTEM.shellName);
        return RedmagicSettingsNamespace.GLOBAL.shellName.equals(stored)
                ? RedmagicSettingsNamespace.GLOBAL
                : RedmagicSettingsNamespace.SYSTEM;
    }

    private static boolean writeVendorSettings(
            final String writes,
            final String verification) {
        try {
            final String output = ShellAccess.run(
                    writes + verification
                            + "printf 'write=ok\\n'");
            if (output.contains("write=ok")) {
                return true;
            }
        } catch (IOException error) {
            Log.w(TAG, "vendor hardware settings write failed", error);
            CompatibilityDiagnostics.record(
                    "REDMAGIC-HW-VENDOR-WRITE-001",
                    "A RedMagic vendor hardware request failed",
                    "shell=" + ShellAccess.statusLabel(),
                    error);
            return false;
        }
        CompatibilityDiagnostics.record(
                "REDMAGIC-HW-VENDOR-WRITE-001",
                "A RedMagic vendor hardware request failed",
                "shell=" + ShellAccess.statusLabel());
        return false;
    }

    private static String settingPut(
            final RedmagicSettingsNamespace namespace,
            final String key,
            final String value) {
        if (namespace == null || !isKnownVendorSetting(key)) {
            throw new IllegalArgumentException("unknown vendor setting");
        }
        return "/system/bin/settings put " + namespace.shellName
                + " " + key + " "
                + ShellCommandLine.quote(value) + " && ";
    }

    private static String restoreSetting(
            final RedmagicSettingsNamespace namespace,
            final String key,
            final String value) {
        if (namespace == null || !isKnownVendorSetting(key)) {
            throw new IllegalArgumentException("unknown vendor setting");
        }
        if (ABSENT_SETTING.equals(value)) {
            return "/system/bin/settings delete " + namespace.shellName
                    + " " + key + " && ";
        }
        return settingPut(namespace, key, value);
    }

    private static String settingEquals(
            final RedmagicSettingsNamespace namespace,
            final String key,
            final String value) {
        if (namespace == null || !isKnownVendorSetting(key)) {
            throw new IllegalArgumentException("unknown vendor setting");
        }
        return "[ \"$(/system/bin/settings get " + namespace.shellName
                + " " + key
                + ")\" = " + ShellCommandLine.quote(value) + " ] && ";
    }

    private static String expectedSetting(final String value) {
        return ABSENT_SETTING.equals(value) ? "null" : value;
    }

    private static boolean isKnownVendorSetting(final String key) {
        return RedmagicHardwareSettings.isControlSetting(key);
    }

    private static void recordVendorRestoreFailure(final String component) {
        CompatibilityDiagnostics.record(
                "REDMAGIC-HW-RESTORE-001",
                "Could not restore RedMagic vendor hardware state",
                "component=" + component
                        + " shell=" + ShellAccess.statusLabel());
    }

    private static SharedPreferences preferences() {
        if (sPreferences == null) {
            throw new IllegalStateException("hardware controller is not started");
        }
        return sPreferences;
    }

    private static void notifyListeners() {
        if (LISTENERS.isEmpty()) return;
        final RedmagicHardwareSnapshot snapshot = sSnapshot;
        MAIN.post(() -> {
            if (sSnapshot != snapshot) return;
            for (final Listener listener : LISTENERS) {
                listener.onHardwareStateChanged(snapshot);
            }
        });
    }

    private static void complete(
            final ResultCallback callback, final boolean success) {
        if (callback != null) {
            MAIN.post(() -> callback.onComplete(success));
        }
    }
}
