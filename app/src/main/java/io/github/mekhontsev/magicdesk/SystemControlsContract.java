package io.github.mekhontsev.magicdesk;

import android.os.Bundle;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Binder values shared by the app-side Control Center and the privileged service. */
final class SystemControlsContract {
    /** Switches the privileged service changes directly. */
    enum Toggle { WIFI, BLUETOOTH, MOBILE_DATA, AIRPLANE, BATTERY_SAVER, AUTO_ROTATE, AUTO_BRIGHTNESS, DO_NOT_DISTURB }

    /** State only the privileged identity can read: SSID needs location access, brightness a hidden API. */
    record PrivilegedState(String wifiSsid, Boolean mobileData, float brightness, float brightnessMinimum,
            float brightnessMaximum) {
        boolean brightnessKnown() { return brightnessMaximum > brightnessMinimum; }

        Bundle toBundle() {
            final Bundle value = new Bundle();
            value.putString("wifiSsid", wifiSsid);
            if (mobileData != null) value.putBoolean("mobileData", mobileData);
            value.putFloat("brightness", brightness);
            value.putFloat("brightnessMinimum", brightnessMinimum);
            value.putFloat("brightnessMaximum", brightnessMaximum);
            return value;
        }

        static PrivilegedState fromBundle(Bundle value) {
            return new PrivilegedState(value.getString("wifiSsid"),
                    value.containsKey("mobileData") ? value.getBoolean("mobileData") : null,
                    value.getFloat("brightness"), value.getFloat("brightnessMinimum"),
                    value.getFloat("brightnessMaximum"));
        }
    }

    /** networkId is Android's saved-network id, or -1 for a network that is not saved. */
    record WifiNetwork(int networkId, String ssid, int level, boolean secure, boolean connected) {
        boolean saved() { return networkId >= 0; }

        Bundle toBundle() {
            final Bundle value = new Bundle();
            value.putInt("networkId", networkId);
            value.putString("ssid", ssid);
            value.putInt("level", level);
            value.putBoolean("secure", secure);
            value.putBoolean("connected", connected);
            return value;
        }

        static WifiNetwork fromBundle(Bundle value) {
            return new WifiNetwork(value.getInt("networkId", -1), value.getString("ssid", ""),
                    value.getInt("level"), value.getBoolean("secure"), value.getBoolean("connected"));
        }
    }

    /** A bonded device; majorClass is BluetoothClass.Device.Major, or 0 when unknown. */
    record BluetoothDeviceEntry(String address, String name, int majorClass, boolean connected) {
        Bundle toBundle() {
            final Bundle value = new Bundle();
            value.putString("address", address);
            value.putString("name", name);
            value.putInt("majorClass", majorClass);
            value.putBoolean("connected", connected);
            return value;
        }

        static BluetoothDeviceEntry fromBundle(Bundle value) {
            return new BluetoothDeviceEntry(value.getString("address", ""), value.getString("name", ""),
                    value.getInt("majorClass"), value.getBoolean("connected"));
        }
    }

    static Toggle toggle(String name) {
        return Toggle.valueOf(name.toUpperCase(Locale.ROOT));
    }

    static List<WifiNetwork> wifiNetworks(List<Bundle> values) {
        final List<WifiNetwork> result = new ArrayList<>();
        if (values != null) for (Bundle value : values) result.add(WifiNetwork.fromBundle(value));
        return result;
    }

    static List<BluetoothDeviceEntry> bluetoothDevices(List<Bundle> values) {
        final List<BluetoothDeviceEntry> result = new ArrayList<>();
        if (values != null) for (Bundle value : values) result.add(BluetoothDeviceEntry.fromBundle(value));
        return result;
    }

    private SystemControlsContract() { }
}
