package io.github.mekhontsev.magicdesk;

import android.app.NotificationManager;
import android.app.UiModeManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Shared system status and quick controls for the tray and Control Center. This is a process
 * service, not a Desktop feature: it observes platform callbacks and broadcasts only while a
 * client is subscribed, and never polls. Each operation uses the most direct path the current
 * runtime allows: an ordinary app API, then the privileged service, otherwise Android's own
 * settings panel. It never silently elevates or switches identity.
 */
final class SystemControls {
    private static final String TAG = "MagicDeskControls";
    private static final String VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION";

    enum Network { NONE, WIFI, CELLULAR, ETHERNET, OTHER }

    /** How a control can be changed in the current runtime. */
    enum Access { DIRECT, SYSTEM_SETTINGS, UNAVAILABLE }

    enum Control { WIFI, BLUETOOTH, MOBILE_DATA, AIRPLANE, DO_NOT_DISTURB, FLASHLIGHT, AUTO_ROTATE, DARK_MODE,
        BATTERY_SAVER, BRIGHTNESS }

    record Snapshot(Network network, boolean wifiEnabled, String wifiSsid, boolean bluetoothOn,
            boolean cellularPresent, boolean signalMeasured, int signalLevel, String operator, Boolean mobileData,
            boolean airplane, boolean doNotDisturb, boolean flashlightAvailable, boolean flashlightOn,
            boolean autoRotate, boolean darkMode, boolean batterySaver, int batteryPercent, boolean charging,
            boolean plugged, float batteryTemperature, int volume, int volumeMaximum, boolean muted,
            boolean brightnessKnown, float brightness, boolean autoBrightness) {
        boolean isOn(Control control) {
            return switch (control) {
                case WIFI -> wifiEnabled;
                case BLUETOOTH -> bluetoothOn;
                case MOBILE_DATA -> Boolean.TRUE.equals(mobileData);
                case AIRPLANE -> airplane;
                case DO_NOT_DISTURB -> doNotDisturb;
                case FLASHLIGHT -> flashlightOn;
                case AUTO_ROTATE -> autoRotate;
                case DARK_MODE -> darkMode;
                case BATTERY_SAVER -> batterySaver;
                case BRIGHTNESS -> autoBrightness;
            };
        }
    }

    interface Listener { void onSystemControlsChanged(Snapshot snapshot); }

    private static SystemControls sInstance;

    private final Context mContext;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ExecutorService mWorker = Executors.newSingleThreadExecutor(r -> new Thread(r, "MagicDeskControls"));
    private final ExecutorService mDeviceWorker =
            Executors.newSingleThreadExecutor(r -> new Thread(r, "MagicDeskControlsDevices"));
    private final List<Listener> mListeners = new ArrayList<>();
    private final ConnectivityManager mConnectivity;
    private final AudioManager mAudio;
    private final WifiManager mWifi;
    private final NotificationManager mNotifications;
    private final PowerManager mPower;
    private final CameraManager mCamera;
    private final UiModeManager mUiMode;
    private TelephonyManager mTelephony;
    private String mTorchCamera;

    private Network mNetwork = Network.NONE;
    private String mWifiSsid;
    private boolean mCellularPresent;
    private boolean mSignalMeasured;
    private int mSignalLevel;
    private Boolean mMobileData;
    private boolean mFlashlightOn;
    private Intent mBattery;
    private Boolean mDarkModeOverride;
    private boolean mBrightnessKnown;
    private float mBrightnessPosition;
    private float mBrightnessMinimum;
    private float mBrightnessMaximum;
    private int mBrightnessDisplay = android.view.Display.DEFAULT_DISPLAY;
    private boolean mObserving;
    private boolean mSignalRegistered;
    private boolean mTorchRegistered;

    private final ContentObserver mSettingsObserver = new ContentObserver(mMain) {
        @Override public void onChange(boolean selfChange) { refreshPrivileged(); }
    };

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) mBattery = intent;
            // The night-mode change applies with the next configuration; until then keep the request.
            if (Intent.ACTION_CONFIGURATION_CHANGED.equals(intent.getAction())) mDarkModeOverride = null;
            notifyChanged();
        }
    };

    private final SignalCallback mSignalCallback = new SignalCallback();

    private final class SignalCallback extends TelephonyCallback implements TelephonyCallback.SignalStrengthsListener {
        @Override public void onSignalStrengthsChanged(SignalStrength strength) {
            // Some firmware omits the telephony feature declarations while its radio serves a SIM,
            // so a reported cell signal is evidence of a cellular radio as well.
            final boolean measured = strength != null && !strength.getCellSignalStrengths().isEmpty();
            mCellularPresent = isSimReady() || measured;
            mSignalMeasured = measured;
            mSignalLevel = strength == null ? 0 : Math.max(0, Math.min(4, strength.getLevel()));
            notifyChanged();
        }
    }

    private final ConnectivityManager.NetworkCallback mNetworkCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onCapabilitiesChanged(android.net.Network network, NetworkCapabilities capabilities) {
            final Network kind = classify(capabilities);
            mMain.post(() -> { if (kind != mNetwork) { mNetwork = kind; refreshPrivileged(); } });
        }
        @Override public void onLost(android.net.Network network) {
            mMain.post(() -> { mNetwork = Network.NONE; refreshPrivileged(); });
        }
    };

    private final CameraManager.TorchCallback mTorchCallback = new CameraManager.TorchCallback() {
        @Override public void onTorchModeChanged(String cameraId, boolean enabled) {
            if (cameraId.equals(mTorchCamera)) { mFlashlightOn = enabled; notifyChanged(); }
        }
    };

    static synchronized SystemControls get(Context context) {
        if (sInstance == null) sInstance = new SystemControls(context.getApplicationContext());
        return sInstance;
    }

    private SystemControls(Context context) {
        mContext = context;
        mConnectivity = context.getSystemService(ConnectivityManager.class);
        mAudio = context.getSystemService(AudioManager.class);
        mWifi = context.getSystemService(WifiManager.class);
        mNotifications = context.getSystemService(NotificationManager.class);
        mPower = context.getSystemService(PowerManager.class);
        mCamera = context.getSystemService(CameraManager.class);
        mUiMode = context.getSystemService(UiModeManager.class);
    }

    static Network classify(NetworkCapabilities capabilities) {
        if (capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return Network.NONE;
        }
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return Network.ETHERNET;
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return Network.WIFI;
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return Network.CELLULAR;
        return Network.OTHER;
    }

    /** Subscribes on the main thread; observation starts with the first listener. */
    void addListener(Listener listener) {
        if (!mListeners.contains(listener)) mListeners.add(listener);
        if (!mObserving) start();
        listener.onSystemControlsChanged(snapshot());
    }

    void removeListener(Listener listener) {
        mListeners.remove(listener);
        if (mListeners.isEmpty() && mObserving) stop();
    }

    /** Brightness and its slider follow this display; displays without a brightness range hide it. */
    void setBrightnessDisplay(int displayId) {
        if (mBrightnessDisplay == displayId) return;
        mBrightnessDisplay = displayId;
        refreshPrivileged();
    }

    private void start() {
        mObserving = true;
        mTelephony = dataSubscriptionTelephony(mContext.getSystemService(TelephonyManager.class));
        if (mConnectivity != null) {
            final android.net.Network active = mConnectivity.getActiveNetwork();
            mNetwork = classify(active == null ? null : mConnectivity.getNetworkCapabilities(active));
            mConnectivity.registerDefaultNetworkCallback(mNetworkCallback);
        }
        final IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(VOLUME_CHANGED_ACTION);
        filter.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        filter.addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED);
        filter.addAction(Intent.ACTION_CONFIGURATION_CHANGED);
        filter.addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED);
        // System broadcasts; the sticky battery intent is returned immediately.
        mBattery = mContext.registerReceiver(mReceiver, filter, Context.RECEIVER_EXPORTED);
        final var resolver = mContext.getContentResolver();
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.BLUETOOTH_ON), false, mSettingsObserver);
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON), false, mSettingsObserver);
        resolver.registerContentObserver(Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false, mSettingsObserver);
        resolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, mSettingsObserver);
        resolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE), false, mSettingsObserver);
        mCellularPresent = isSimReady();
        if (mTelephony != null) {
            try {
                mTelephony.registerTelephonyCallback(mContext.getMainExecutor(), mSignalCallback);
                mSignalRegistered = true;
            } catch (SecurityException | IllegalStateException | UnsupportedOperationException unavailable) {
                // Without signal callbacks the indicator keeps its last known level.
            }
        }
        mTorchCamera = torchCamera();
        if (mCamera != null && mTorchCamera != null) {
            mCamera.registerTorchCallback(mContext.getMainExecutor(), mTorchCallback);
            mTorchRegistered = true;
        }
        refreshPrivileged();
    }

    private void stop() {
        mObserving = false;
        if (mConnectivity != null) {
            try { mConnectivity.unregisterNetworkCallback(mNetworkCallback); }
            catch (IllegalArgumentException ignored) { /* Already unregistered by the platform. */ }
        }
        mContext.unregisterReceiver(mReceiver);
        mContext.getContentResolver().unregisterContentObserver(mSettingsObserver);
        if (mSignalRegistered) {
            mSignalRegistered = false;
            mTelephony.unregisterTelephonyCallback(mSignalCallback);
        }
        if (mTorchRegistered) {
            mTorchRegistered = false;
            mCamera.unregisterTorchCallback(mTorchCallback);
        }
        mMain.removeCallbacksAndMessages(null);
    }

    /** Re-reads the state only the privileged identity sees (SSID, mobile data, linear brightness). */
    void refreshPrivileged() {
        notifyChanged();
        if (!privileged()) {
            final int setting = Settings.System.getInt(mContext.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, -1);
            mBrightnessKnown = setting >= 0 && mBrightnessDisplay == android.view.Display.DEFAULT_DISPLAY;
            mBrightnessPosition = mBrightnessKnown ? BrightnessCurve.fromSetting(setting) : 0;
            mMobileData = readMobileDataPublic();
            notifyChanged();
            return;
        }
        final int display = mBrightnessDisplay;
        mWorker.execute(() -> {
            try {
                final SystemControlsContract.PrivilegedState state = ShellAccess.readSystemControls(display);
                mMain.post(() -> {
                    mWifiSsid = state.wifiSsid();
                    mMobileData = state.mobileData() != null ? state.mobileData() : readMobileDataPublic();
                    mBrightnessKnown = state.brightnessKnown();
                    mBrightnessMinimum = state.brightnessMinimum();
                    mBrightnessMaximum = state.brightnessMaximum();
                    mBrightnessPosition = BrightnessCurve.toPosition(state.brightness(),
                            state.brightnessMinimum(), state.brightnessMaximum());
                    notifyChanged();
                });
            } catch (IOException error) {
                Log.w(TAG, "privileged control state unavailable", error);
            }
        });
    }

    Snapshot snapshot() {
        final var resolver = mContext.getContentResolver();
        final int level = mBattery == null ? -1 : mBattery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        final int scale = mBattery == null ? 100 : mBattery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        final int status = mBattery == null ? BatteryManager.BATTERY_STATUS_UNKNOWN
                : mBattery.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
        final int plugged = mBattery == null ? 0 : mBattery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        final int temperature = mBattery == null ? Integer.MIN_VALUE
                : mBattery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        final int volume = mAudio == null ? 0 : mAudio.getStreamVolume(AudioManager.STREAM_MUSIC);
        final int maximum = mAudio == null ? 1 : Math.max(1, mAudio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        final boolean muted = mAudio == null || mAudio.isStreamMute(AudioManager.STREAM_MUSIC) || volume == 0;
        final int filter = mNotifications == null ? NotificationManager.INTERRUPTION_FILTER_UNKNOWN
                : mNotifications.getCurrentInterruptionFilter();
        final boolean wifiEnabled = mWifi != null && mWifi.isWifiEnabled();
        return new Snapshot(mNetwork, wifiEnabled, wifiEnabled && mNetwork == Network.WIFI ? mWifiSsid : null,
                Settings.Global.getInt(resolver, Settings.Global.BLUETOOTH_ON, 0) != 0,
                mCellularPresent, mSignalMeasured, mSignalLevel, operator(), mMobileData,
                Settings.Global.getInt(resolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0,
                filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN,
                mTorchCamera != null, mFlashlightOn,
                Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0) != 0,
                darkMode(), mPower != null && mPower.isPowerSaveMode(),
                level < 0 || scale <= 0 ? -1 : Math.max(0, Math.min(100, Math.round(level * 100f / scale))),
                status == BatteryManager.BATTERY_STATUS_CHARGING, plugged != 0,
                temperature == Integer.MIN_VALUE ? Float.NaN : temperature / 10f,
                volume, maximum, muted, mBrightnessKnown, mBrightnessPosition,
                Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
                        == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC);
    }

    Access access(Control control) {
        return access(control, privileged(), Settings.System.canWrite(mContext), mTorchCamera != null, mCellularPresent);
    }

    /**
     * Do not disturb and the flashlight use ordinary app APIs; brightness and rotation also
     * accept the user's Modify system settings grant; every radio and system mode needs the
     * privileged service. Anything else opens Android's settings instead.
     */
    static Access access(Control control, boolean privileged, boolean canWriteSettings, boolean torch,
            boolean cellular) {
        return switch (control) {
            case DO_NOT_DISTURB -> Access.DIRECT;
            case FLASHLIGHT -> torch ? Access.DIRECT : Access.UNAVAILABLE;
            case BRIGHTNESS, AUTO_ROTATE -> privileged || canWriteSettings ? Access.DIRECT : Access.SYSTEM_SETTINGS;
            case MOBILE_DATA -> !cellular ? Access.UNAVAILABLE : privileged ? Access.DIRECT : Access.SYSTEM_SETTINGS;
            case WIFI, BLUETOOTH, AIRPLANE, DARK_MODE, BATTERY_SAVER -> privileged ? Access.DIRECT : Access.SYSTEM_SETTINGS;
        };
    }

    boolean privileged() {
        return RuntimeCapabilities.current(mContext).missing(RuntimeCapabilities.Service.SHELL).isEmpty();
    }

    /** Android's own settings page for a control the current runtime cannot change directly. */
    static Intent settingsIntent(Control control) {
        return new Intent(switch (control) {
            case WIFI -> Settings.Panel.ACTION_WIFI;
            case BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS;
            case MOBILE_DATA -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY;
            case AIRPLANE -> Settings.ACTION_AIRPLANE_MODE_SETTINGS;
            case DO_NOT_DISTURB -> Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS;
            case BATTERY_SAVER -> Settings.ACTION_BATTERY_SAVER_SETTINGS;
            case DARK_MODE, AUTO_ROTATE, FLASHLIGHT -> Settings.ACTION_DISPLAY_SETTINGS;
            case BRIGHTNESS -> Settings.ACTION_MANAGE_WRITE_SETTINGS;
        }).setData(control == Control.BRIGHTNESS || control == Control.AUTO_ROTATE
                ? android.net.Uri.parse("package:" + BuildConfig.APPLICATION_ID) : null)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /**
     * Changes a switch. {@code done} runs on the main thread with null on success or an error
     * message. Callers check {@link #access} first and open {@link #settingsIntent} otherwise.
     */
    void set(Control control, boolean enabled, Consumer<String> done) {
        if (access(control) != Access.DIRECT) {
            done.accept(mContext.getString(R.string.control_center_not_direct));
            return;
        }
        switch (control) {
            case DO_NOT_DISTURB -> {
                final int filter = enabled ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                        : NotificationManager.INTERRUPTION_FILTER_ALL;
                boolean accepted = DesktopNotificationListenerService.requestDoNotDisturb(filter);
                if (!accepted && mNotifications != null && mNotifications.isNotificationPolicyAccessGranted()) {
                    mNotifications.setInterruptionFilter(filter);
                    accepted = true;
                }
                if (!accepted && privileged()) {
                    runPrivileged(() -> ShellAccess.setSystemControl(SystemControlsContract.Toggle.DO_NOT_DISTURB, enabled),
                            done);
                    return;
                }
                done.accept(accepted ? null : mContext.getString(R.string.control_center_dnd_unavailable));
                notifyChanged();
            }
            case FLASHLIGHT -> {
                try {
                    mCamera.setTorchMode(mTorchCamera, enabled);
                    done.accept(null);
                } catch (Exception error) {
                    done.accept(mContext.getString(R.string.control_center_flashlight_busy));
                }
            }
            case BRIGHTNESS -> runPrivilegedOrSettings(SystemControlsContract.Toggle.AUTO_BRIGHTNESS, enabled,
                    Settings.System.SCREEN_BRIGHTNESS_MODE, enabled ? Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                            : Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL, done);
            case AUTO_ROTATE -> runPrivilegedOrSettings(SystemControlsContract.Toggle.AUTO_ROTATE, enabled,
                    Settings.System.ACCELEROMETER_ROTATION, enabled ? 1 : 0, done);
            case DARK_MODE -> {
                mDarkModeOverride = enabled;
                runPrivileged(() -> ShellAccess.setSystemNightMode(enabled ? SystemNightMode.DARK : SystemNightMode.LIGHT), done);
            }
            case WIFI -> runPrivileged(() -> ShellAccess.setSystemControl(SystemControlsContract.Toggle.WIFI, enabled), done);
            case BLUETOOTH -> runPrivileged(() -> ShellAccess.setSystemControl(SystemControlsContract.Toggle.BLUETOOTH, enabled), done);
            case MOBILE_DATA -> runPrivileged(() -> ShellAccess.setSystemControl(SystemControlsContract.Toggle.MOBILE_DATA, enabled), done);
            case AIRPLANE -> runPrivileged(() -> ShellAccess.setSystemControl(SystemControlsContract.Toggle.AIRPLANE, enabled), done);
            case BATTERY_SAVER -> {
                // Android refuses battery saver while plugged in; explain instead of failing.
                if (enabled && snapshot().plugged()) {
                    done.accept(mContext.getString(R.string.control_saver_charging));
                    return;
                }
                runPrivileged(() -> ShellAccess.setSystemControl(SystemControlsContract.Toggle.BATTERY_SAVER, enabled), done);
            }
        }
    }

    /** Slider position in 0..1 (perceptual); applies manual brightness. */
    void setBrightness(float position, Consumer<String> done) {
        if (access(Control.BRIGHTNESS) != Access.DIRECT) {
            done.accept(mContext.getString(R.string.control_center_not_direct));
            return;
        }
        mBrightnessPosition = Math.max(0, Math.min(1, position));
        if (privileged() && mBrightnessKnown) {
            final int display = mBrightnessDisplay;
            final float linear = BrightnessCurve.toLinear(mBrightnessPosition, mBrightnessMinimum, mBrightnessMaximum);
            runPrivileged(() -> ShellAccess.setDisplayBrightness(display, linear), done);
            return;
        }
        final var resolver = mContext.getContentResolver();
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, BrightnessCurve.toSetting(mBrightnessPosition));
        done.accept(null);
    }

    void setVolume(int volume) {
        if (mAudio == null) return;
        mAudio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(0, volume), 0);
        notifyChanged();
    }

    /** Wheel and arrow adjustments change media volume without showing Android's volume dialog. */
    void adjustVolume(int direction) {
        if (mAudio == null || direction == 0) return;
        mAudio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                direction > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
        notifyChanged();
    }

    void toggleMute() {
        if (mAudio == null) return;
        mAudio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
        notifyChanged();
    }

    void wifiNetworks(boolean scan, Consumer<List<SystemControlsContract.WifiNetwork>> result, Consumer<String> failed) {
        mWorker.execute(() -> {
            try {
                final var networks = ShellAccess.readWifiNetworks(scan);
                mMain.post(() -> result.accept(networks));
            } catch (IOException error) {
                mMain.post(() -> failed.accept(ShellAccess.usefulMessage(error)));
            }
        });
    }

    void connectWifi(int networkId, Consumer<String> done) {
        runPrivileged(() -> ShellAccess.connectWifiNetwork(networkId), done);
    }

    void bluetoothDevices(Consumer<List<SystemControlsContract.BluetoothDeviceEntry>> result, Consumer<String> failed) {
        mWorker.execute(() -> {
            try {
                final var devices = ShellAccess.readBluetoothDevices();
                mMain.post(() -> result.accept(devices));
            } catch (IOException error) {
                mMain.post(() -> failed.accept(ShellAccess.usefulMessage(error)));
            }
        });
    }

    /**
     * Connection attempts wait for their outcome, so they run beside the switch worker rather
     * than delaying other controls. {@code done} receives null once the device reached the state.
     */
    void setBluetoothDeviceConnected(String address, boolean connected, Consumer<String> done) {
        mDeviceWorker.execute(() -> {
            String failure;
            try {
                failure = ShellAccess.setBluetoothDeviceConnected(address, connected) ? null
                        : mContext.getString(connected ? R.string.control_bluetooth_connect_failed
                                : R.string.control_bluetooth_disconnect_failed);
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, "Bluetooth connection change failed", error);
                failure = ShellAccess.usefulMessage(error);
            }
            final String message = failure;
            mMain.post(() -> done.accept(message));
        });
    }

    private interface PrivilegedOperation { void run() throws IOException; }

    private void runPrivileged(PrivilegedOperation operation, Consumer<String> done) {
        mWorker.execute(() -> {
            String failure = null;
            try { operation.run(); }
            catch (IOException | RuntimeException error) {
                Log.w(TAG, "control operation failed", error);
                failure = ShellAccess.usefulMessage(error);
            }
            final String message = failure;
            mMain.post(() -> {
                if (message != null) mDarkModeOverride = null;
                done.accept(message);
                refreshPrivileged();
            });
        });
    }

    private void runPrivilegedOrSettings(SystemControlsContract.Toggle toggle, boolean enabled, String setting, int value,
            Consumer<String> done) {
        if (privileged()) {
            runPrivileged(() -> ShellAccess.setSystemControl(toggle, enabled), done);
            return;
        }
        try {
            Settings.System.putInt(mContext.getContentResolver(), setting, value);
            done.accept(null);
        } catch (SecurityException error) {
            done.accept(mContext.getString(R.string.control_center_not_direct));
        }
        notifyChanged();
    }

    private boolean darkMode() {
        if (mDarkModeOverride != null) return mDarkModeOverride;
        if (mUiMode != null) {
            final int mode = mUiMode.getNightMode();
            if (mode == UiModeManager.MODE_NIGHT_YES) return true;
            if (mode == UiModeManager.MODE_NIGHT_NO) return false;
        }
        return (mContext.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private Boolean readMobileDataPublic() {
        if (mTelephony == null || !mCellularPresent) return null;
        try { return mTelephony.isDataEnabled(); }
        catch (SecurityException | UnsupportedOperationException unavailable) { return null; }
    }

    private String operator() {
        if (mTelephony == null) return null;
        try {
            final CharSequence name = mTelephony.getSimOperatorName();
            return name == null || name.length() == 0 ? null : name.toString();
        } catch (UnsupportedOperationException undeclared) {
            return null;
        }
    }

    private boolean isSimReady() {
        if (mTelephony == null) return false;
        try {
            return mTelephony.getSimState() == TelephonyManager.SIM_STATE_READY;
        } catch (UnsupportedOperationException undeclared) {
            // Unknown, not absent: the signal callback can still report a serving radio.
            return false;
        }
    }

    private String torchCamera() {
        if (mCamera == null) return null;
        try {
            for (String id : mCamera.getCameraIdList()) {
                final CameraCharacteristics characteristics = mCamera.getCameraCharacteristics(id);
                final Boolean flash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (Boolean.TRUE.equals(flash)) return id;
            }
        } catch (Exception unavailable) {
            Log.w(TAG, "camera flash unavailable", unavailable);
        }
        return null;
    }

    private static TelephonyManager dataSubscriptionTelephony(TelephonyManager telephony) {
        if (telephony == null) return null;
        final int subscription = SubscriptionManager.getDefaultDataSubscriptionId();
        if (!SubscriptionManager.isValidSubscriptionId(subscription)) return telephony;
        try {
            return telephony.createForSubscriptionId(subscription);
        } catch (UnsupportedOperationException unsupported) {
            return telephony;
        }
    }

    private void notifyChanged() {
        if (mListeners.isEmpty()) return;
        final Snapshot snapshot = snapshot();
        for (Listener listener : new ArrayList<>(mListeners)) listener.onSystemControlsChanged(snapshot);
    }
}
