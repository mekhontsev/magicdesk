package io.github.mekhontsev.magicdesk;

import android.bluetooth.BluetoothDevice;
import android.net.ConnectivityManager;
import android.net.wifi.WifiManager;
import android.os.PowerManager;
import android.telephony.TelephonyManager;

import java.lang.reflect.Method;

/**
 * The only reflection owner for the {@code @SystemApi} members used by Control Center.
 * Each member is resolved on first use, so a release without one fails that control only.
 */
final class FrameworkSystemControlsApi {
    /** {@code TelephonyManager.DATA_ENABLED_REASON_USER}, the reason Settings and SystemUI use. */
    private static final int DATA_ENABLED_REASON_USER = 0;

    private Method mWifiConnect;
    private Method mSetDataEnabled;
    private Method mIsDataEnabled;
    private Method mSetAirplaneMode;
    private Method mSetPowerSave;
    private Method mDeviceConnected;
    private Method mDeviceConnect;
    private Method mDeviceDisconnect;

    void connectWifi(WifiManager wifi, int networkId) throws ReflectiveOperationException {
        if (mWifiConnect == null) {
            mWifiConnect = WifiManager.class.getMethod("connect", int.class,
                    Class.forName("android.net.wifi.WifiManager$ActionListener"));
        }
        mWifiConnect.invoke(wifi, networkId, null);
    }

    void setMobileData(TelephonyManager telephony, boolean enabled) throws ReflectiveOperationException {
        if (mSetDataEnabled == null) {
            mSetDataEnabled = TelephonyManager.class.getMethod("setDataEnabledForReason", int.class, boolean.class);
        }
        mSetDataEnabled.invoke(telephony, DATA_ENABLED_REASON_USER, enabled);
    }

    boolean mobileData(TelephonyManager telephony) throws ReflectiveOperationException {
        if (mIsDataEnabled == null) {
            mIsDataEnabled = TelephonyManager.class.getMethod("isDataEnabledForReason", int.class);
        }
        return (Boolean) mIsDataEnabled.invoke(telephony, DATA_ENABLED_REASON_USER);
    }

    void setAirplaneMode(ConnectivityManager connectivity, boolean enabled) throws ReflectiveOperationException {
        if (mSetAirplaneMode == null) {
            mSetAirplaneMode = ConnectivityManager.class.getMethod("setAirplaneMode", boolean.class);
        }
        mSetAirplaneMode.invoke(connectivity, enabled);
    }

    /** Android refuses battery saver while the device is plugged in; that is reported as false. */
    boolean setPowerSave(PowerManager power, boolean enabled) throws ReflectiveOperationException {
        if (mSetPowerSave == null) {
            mSetPowerSave = PowerManager.class.getMethod("setPowerSaveModeEnabled", boolean.class);
        }
        return (Boolean) mSetPowerSave.invoke(power, enabled);
    }

    boolean deviceConnected(BluetoothDevice device) throws ReflectiveOperationException {
        if (mDeviceConnected == null) mDeviceConnected = BluetoothDevice.class.getMethod("isConnected");
        return (Boolean) mDeviceConnected.invoke(device);
    }

    /** Returns Android's BluetoothStatusCodes value; 0 means the request was accepted. */
    int setDeviceConnected(BluetoothDevice device, boolean connected) throws ReflectiveOperationException {
        if (connected) {
            if (mDeviceConnect == null) mDeviceConnect = BluetoothDevice.class.getMethod("connect");
            return (Integer) mDeviceConnect.invoke(device);
        }
        if (mDeviceDisconnect == null) mDeviceDisconnect = BluetoothDevice.class.getMethod("disconnect");
        return (Integer) mDeviceDisconnect.invoke(device);
    }
}
