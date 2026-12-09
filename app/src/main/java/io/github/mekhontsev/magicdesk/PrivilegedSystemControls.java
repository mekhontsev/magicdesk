package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Control Center operations performed by the privileged service. Framework clients use the
 * shell package identity so that Android's permission and app-op checks match UID 2000.
 * Only AOSP public and {@code @SystemApi} members are used; no vendor settings and no
 * command-output parsing. The Shell package holds the Bluetooth, Wi-Fi and telephony
 * permissions these calls require; a missing grant surfaces as the operation's failure.
 */
@SuppressLint("MissingPermission")
final class PrivilegedSystemControls {
    /** Android's profile connection attempts (page plus profile setup) finish well within this. */
    private static final long BLUETOOTH_CONNECTION_TIMEOUT_MILLIS = 20_000;
    private static final long BLUETOOTH_CONNECTION_SAMPLE_MILLIS = 500;
    private final Context mContext;
    private final FrameworkSystemControlsApi mApi = new FrameworkSystemControlsApi();

    PrivilegedSystemControls(Context shellContext) {
        mContext = shellContext;
    }

    Bundle read(int displayId) {
        String ssid = null;
        final WifiManager wifi = mContext.getSystemService(WifiManager.class);
        if (wifi != null && wifi.isWifiEnabled()) ssid = ssid(wifi.getConnectionInfo());
        Boolean mobileData = null;
        final TelephonyManager telephony = telephony();
        if (telephony != null) {
            try { mobileData = mApi.mobileData(telephony); }
            catch (ReflectiveOperationException | RuntimeException unavailable) { mobileData = null; }
        }
        float brightness = 0, minimum = 0, maximum = 0;
        try {
            final FrameworkDisplayBrightnessApi.Level level =
                    FrameworkRuntime.current().displayBrightness().read(displayId);
            if (level != null) {
                brightness = level.value();
                minimum = level.minimum();
                maximum = level.maximum();
            }
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            // An unknown range hides the brightness slider for this display.
        }
        return new SystemControlsContract.PrivilegedState(ssid, mobileData, brightness, minimum, maximum).toBundle();
    }

    void set(SystemControlsContract.Toggle toggle, boolean enabled) throws ReflectiveOperationException {
        switch (toggle) {
            case WIFI -> {
                final WifiManager wifi = require(mContext.getSystemService(WifiManager.class), "Wi-Fi");
                if (!wifi.setWifiEnabled(enabled)) throw new IllegalStateException("Android rejected the Wi-Fi change");
            }
            case BLUETOOTH -> {
                final BluetoothAdapter adapter = adapter();
                final boolean accepted = enabled ? adapter.enable() : adapter.disable();
                if (!accepted) throw new IllegalStateException("Android rejected the Bluetooth change");
            }
            case MOBILE_DATA -> mApi.setMobileData(require(telephony(), "Mobile data"), enabled);
            case AIRPLANE -> mApi.setAirplaneMode(
                    require(mContext.getSystemService(ConnectivityManager.class), "Airplane mode"), enabled);
            case BATTERY_SAVER -> {
                if (!mApi.setPowerSave(require(mContext.getSystemService(PowerManager.class), "Battery saver"), enabled)) {
                    throw new IllegalStateException(enabled
                            ? "Android does not allow battery saver while the device is charging"
                            : "Android rejected the battery saver change");
                }
            }
            case AUTO_ROTATE -> FrameworkPrivilegedProcessApi.putSystemSetting(Settings.System.ACCELEROMETER_ROTATION,
                    enabled ? "1" : "0");
            // Shell holds MANAGE_NOTIFICATIONS, which Android accepts in place of policy access.
            case DO_NOT_DISTURB -> require(mContext.getSystemService(NotificationManager.class), "Do not disturb")
                    .setInterruptionFilter(enabled ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                            : NotificationManager.INTERRUPTION_FILTER_ALL);
            case AUTO_BRIGHTNESS -> FrameworkPrivilegedProcessApi.putSystemSetting(Settings.System.SCREEN_BRIGHTNESS_MODE,
                    String.valueOf(enabled ? Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                            : Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL));
        }
    }

    /** Manual brightness in DisplayManager's linear units; automatic mode is turned off first. */
    void setBrightness(int displayId, float brightness) throws ReflectiveOperationException {
        FrameworkPrivilegedProcessApi.putSystemSetting(Settings.System.SCREEN_BRIGHTNESS_MODE,
                String.valueOf(Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL));
        FrameworkRuntime.current().displayBrightness().write(displayId, brightness);
    }

    /** In-range networks, strongest first; the connected network is always first. */
    List<Bundle> wifiNetworks(boolean scan) {
        final WifiManager wifi = require(mContext.getSystemService(WifiManager.class), "Wi-Fi");
        if (!wifi.isWifiEnabled()) return List.of();
        if (scan) wifi.startScan();
        final String connected = ssid(wifi.getConnectionInfo());
        final Map<String, Integer> saved = new LinkedHashMap<>();
        @SuppressWarnings("deprecation")
        final List<WifiConfiguration> configurations = wifi.getConfiguredNetworks();
        if (configurations != null) {
            for (WifiConfiguration configuration : configurations) {
                final String name = unquote(configuration.SSID);
                if (name != null) saved.putIfAbsent(name, configuration.networkId);
            }
        }
        final Map<String, SystemControlsContract.WifiNetwork> networks = new LinkedHashMap<>();
        for (ScanResult result : wifi.getScanResults()) {
            @SuppressWarnings("deprecation") final String name = result.SSID;
            if (name == null || name.isEmpty()) continue;
            final int level = level(result.level);
            final SystemControlsContract.WifiNetwork previous = networks.get(name);
            if (previous != null && previous.level() >= level) continue;
            networks.put(name, new SystemControlsContract.WifiNetwork(saved.getOrDefault(name, -1), name, level,
                    secure(result.capabilities), name.equals(connected)));
        }
        if (connected != null && !networks.containsKey(connected)) {
            networks.put(connected, new SystemControlsContract.WifiNetwork(saved.getOrDefault(connected, -1),
                    connected, level(wifi.getConnectionInfo().getRssi()), true, true));
        }
        final List<SystemControlsContract.WifiNetwork> ordered = new ArrayList<>(networks.values());
        ordered.sort(Comparator.comparing((SystemControlsContract.WifiNetwork n) -> !n.connected())
                .thenComparing(n -> -n.level()).thenComparing(SystemControlsContract.WifiNetwork::ssid));
        final List<Bundle> result = new ArrayList<>();
        for (var network : ordered) result.add(network.toBundle());
        return result;
    }

    void connectWifi(int networkId) throws ReflectiveOperationException {
        if (networkId < 0) throw new IllegalArgumentException("Only saved Wi-Fi networks can be connected here");
        mApi.connectWifi(require(mContext.getSystemService(WifiManager.class), "Wi-Fi"), networkId);
    }

    List<Bundle> bluetoothDevices() throws ReflectiveOperationException {
        final BluetoothAdapter adapter = adapter();
        if (!adapter.isEnabled()) return List.of();
        final Set<BluetoothDevice> bonded = adapter.getBondedDevices();
        final List<SystemControlsContract.BluetoothDeviceEntry> devices = new ArrayList<>();
        if (bonded != null) {
            for (BluetoothDevice device : bonded) {
                final BluetoothClass type = device.getBluetoothClass();
                String name = device.getAlias();
                if (name == null || name.isEmpty()) name = device.getName();
                if (name == null || name.isEmpty()) name = device.getAddress();
                devices.add(new SystemControlsContract.BluetoothDeviceEntry(device.getAddress(), name,
                        type == null ? 0 : type.getMajorDeviceClass(), mApi.deviceConnected(device)));
            }
        }
        devices.sort(Comparator.comparing((SystemControlsContract.BluetoothDeviceEntry d) -> !d.connected())
                .thenComparing(d -> d.name().toLowerCase(java.util.Locale.ROOT)));
        final List<Bundle> result = new ArrayList<>();
        for (var device : devices) result.add(device.toBundle());
        return result;
    }

    /**
     * Requests the change and waits, bounded, for the device to reach it. Bluetooth connection
     * state has no callback this receiver-less process can register, so the wait samples it.
     * Returns false when the device did not reach the requested state in time.
     */
    boolean setBluetoothDeviceConnected(String address, boolean connected) throws ReflectiveOperationException {
        final BluetoothAdapter adapter = adapter();
        if (!BluetoothAdapter.checkBluetoothAddress(address)) throw new IllegalArgumentException("Invalid Bluetooth address");
        final BluetoothDevice device = adapter.getRemoteDevice(address);
        if (device.getBondState() != BluetoothDevice.BOND_BONDED) {
            throw new IllegalStateException("Only paired Bluetooth devices can be connected here");
        }
        final int status = mApi.setDeviceConnected(device, connected);
        if (status != 0) throw new IllegalStateException("Android rejected the Bluetooth request (status " + status + ")");
        return BoundedStateAwaiter.awaitFramework(BoundedStateAwaiter.Reason.BLUETOOTH_CONNECTION,
                BLUETOOTH_CONNECTION_TIMEOUT_MILLIS, BLUETOOTH_CONNECTION_SAMPLE_MILLIS,
                () -> mApi.deviceConnected(device), state -> state == connected) == connected;
    }

    private BluetoothAdapter adapter() {
        final BluetoothManager manager = mContext.getSystemService(BluetoothManager.class);
        return require(manager == null ? null : manager.getAdapter(), "Bluetooth");
    }

    private TelephonyManager telephony() {
        final TelephonyManager telephony = mContext.getSystemService(TelephonyManager.class);
        if (telephony == null) return null;
        final int subscription = SubscriptionManager.getDefaultDataSubscriptionId();
        return SubscriptionManager.isValidSubscriptionId(subscription)
                ? telephony.createForSubscriptionId(subscription) : null;
    }

    /**
     * Android's fixed RSSI scale (-100..-55 dBm over five levels). The per-device
     * {@code calculateSignalLevel(int)} thresholds can report the maximum for weak networks.
     */
    @SuppressWarnings("deprecation")
    private static int level(int rssi) {
        return WifiManager.calculateSignalLevel(rssi, 5);
    }

    private static boolean secure(String capabilities) {
        if (capabilities == null) return false;
        // OWE (Enhanced Open) encrypts without a password, so it is not listed as secured.
        return capabilities.contains("WEP") || capabilities.contains("PSK") || capabilities.contains("SAE")
                || capabilities.contains("EAP");
    }

    @SuppressWarnings("deprecation")
    private static String ssid(WifiInfo info) {
        if (info == null || info.getNetworkId() < 0) return null;
        return unquote(info.getSSID());
    }

    private static String unquote(String value) {
        if (value == null || value.isEmpty() || WifiManager.UNKNOWN_SSID.equals(value)) return null;
        return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1, value.length() - 1) : null;
    }

    private static <T> T require(T value, String name) {
        if (value == null) throw new IllegalStateException(name + " is not available on this device");
        return value;
    }
}
