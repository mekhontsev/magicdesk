package io.github.mekhontsev.magicdesk;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.widget.ImageButton;

/**
 * Network, volume, Bluetooth and mobile-signal tray icons. All follow platform callbacks
 * (default network, volume broadcast, the global Bluetooth setting and the default data
 * subscription's signal strength); none polls, and none owns the settings it opens.
 * Bluetooth and signal need no runtime permission: Bluetooth reports on or off, not
 * connected devices, and signal reports the 0-4 level of the default data SIM.
 */
final class TaskbarStatusIndicators {
    enum Network { NONE, WIFI, CELLULAR, ETHERNET, OTHER }

    private static final String VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION";
    private final Context mContext;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ConnectivityManager mConnectivity;
    private final AudioManager mAudio;
    private final TelephonyManager mTelephony;
    private ImageButton mNetworkButton;
    private ImageButton mVolumeButton;
    private ImageButton mBluetoothButton;
    private ImageButton mSignalButton;
    private Runnable mPresenceChanged;
    private Network mNetwork = Network.NONE;
    private boolean mBluetoothOn;
    private boolean mCellularPresent;
    private int mSignalLevel;
    private boolean mSignalMeasured;
    private boolean mSignalRegistered;
    private boolean mRegistered;

    private final ContentObserver mBluetoothObserver = new ContentObserver(mMain) {
        @Override public void onChange(boolean selfChange) { updateBluetooth(); }
    };

    private final SignalCallback mSignalCallback = new SignalCallback();

    private final class SignalCallback extends TelephonyCallback
            implements TelephonyCallback.SignalStrengthsListener {
        @Override public void onSignalStrengthsChanged(SignalStrength strength) {
            // Delivered on the main executor supplied at registration.
            // Some firmware omits the telephony feature declarations while its radio serves
            // a SIM, so a reported cell signal is evidence of a cellular radio as well.
            final boolean measured = strength != null && !strength.getCellSignalStrengths().isEmpty();
            setSignal(isSimReady() || measured, measured, strength == null ? 0 : strength.getLevel());
        }
    }

    private final ConnectivityManager.NetworkCallback mNetworkCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onCapabilitiesChanged(android.net.Network network, NetworkCapabilities capabilities) {
            final Network kind = classify(capabilities);
            mMain.post(() -> setNetwork(kind));
        }
        @Override public void onLost(android.net.Network network) { mMain.post(() -> setNetwork(Network.NONE)); }
    };

    private final BroadcastReceiver mVolumeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { renderVolume(); }
    };

    TaskbarStatusIndicators(Context context) {
        mContext = context;
        mConnectivity = context.getSystemService(ConnectivityManager.class);
        mAudio = context.getSystemService(AudioManager.class);
        mTelephony = dataSubscriptionTelephony(context.getSystemService(TelephonyManager.class));
    }

    /** Signal level descriptions and icons cover Android's 0-4 SignalStrength levels. */
    static int signalIcon(int level) {
        return switch (Math.max(0, Math.min(4, level))) {
            case 0 -> R.drawable.ic_signal_cellular_0;
            case 1 -> R.drawable.ic_signal_cellular_1;
            case 2 -> R.drawable.ic_signal_cellular_2;
            case 3 -> R.drawable.ic_signal_cellular_3;
            default -> R.drawable.ic_signal_cellular_4;
        };
    }

    /**
     * Android reports level 0 both without a measured cell and for a measured but very weak
     * one; only the first means there is no signal.
     */
    static int signalDescription(boolean measured, int level) {
        if (!measured) return R.string.signal_status_none;
        return level <= 0 ? R.string.signal_status_weak : R.string.signal_status_level;
    }

    /** Bluetooth stays out of the tray while off, as in Android's status bar. */
    boolean bluetoothVisible() {
        return mBluetoothOn;
    }

    /** Signal appears only while a cellular radio serves a SIM. */
    boolean signalVisible() {
        return mCellularPresent;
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

    static Network classify(NetworkCapabilities capabilities) {
        if (capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return Network.NONE;
        }
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return Network.ETHERNET;
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return Network.WIFI;
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return Network.CELLULAR;
        return Network.OTHER;
    }

    void attach(ImageButton network, ImageButton volume, ImageButton bluetooth,
            ImageButton signal, Runnable presenceChanged) {
        mNetworkButton = network;
        mVolumeButton = volume;
        mBluetoothButton = bluetooth;
        mSignalButton = signal;
        mPresenceChanged = presenceChanged;
        if (!mRegistered) {
            mRegistered = true;
            if (mConnectivity != null) {
                final android.net.Network active = mConnectivity.getActiveNetwork();
                setNetwork(classify(active == null ? null : mConnectivity.getNetworkCapabilities(active)));
                mConnectivity.registerDefaultNetworkCallback(mNetworkCallback);
            }
            // A protected system broadcast, registered the same way as the Desktop audio panel.
            mContext.registerReceiver(mVolumeReceiver, new IntentFilter(VOLUME_CHANGED_ACTION));
            mContext.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(Settings.Global.BLUETOOTH_ON), false, mBluetoothObserver);
            mBluetoothOn = readBluetoothOn();
            mCellularPresent = isSimReady();
            if (mTelephony != null) {
                try {
                    mTelephony.registerTelephonyCallback(mContext.getMainExecutor(), mSignalCallback);
                    mSignalRegistered = true;
                } catch (SecurityException | IllegalStateException | UnsupportedOperationException unavailable) {
                    // Without signal callbacks the indicator keeps its last known level.
                }
            }
        }
        renderNetwork();
        renderVolume();
        renderBluetooth();
        renderSignal();
    }

    void release() {
        if (mRegistered) {
            mRegistered = false;
            if (mConnectivity != null) {
                try { mConnectivity.unregisterNetworkCallback(mNetworkCallback); }
                catch (IllegalArgumentException ignored) { /* Already unregistered by the platform. */ }
            }
            mContext.unregisterReceiver(mVolumeReceiver);
            mContext.getContentResolver().unregisterContentObserver(mBluetoothObserver);
            if (mSignalRegistered) {
                mSignalRegistered = false;
                mTelephony.unregisterTelephonyCallback(mSignalCallback);
            }
        }
        mMain.removeCallbacksAndMessages(null);
        mNetworkButton = null;
        mVolumeButton = null;
        mBluetoothButton = null;
        mSignalButton = null;
        mPresenceChanged = null;
    }

    /** Wheel and arrow adjustments change media volume without showing Android's volume dialog. */
    void adjustVolume(int direction) {
        if (mAudio == null || direction == 0) return;
        mAudio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                direction > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
        renderVolume();
    }

    private void setNetwork(Network network) {
        mNetwork = network;
        renderNetwork();
    }

    private void renderNetwork() {
        if (mNetworkButton == null) return;
        final int icon = switch (mNetwork) {
            case WIFI -> R.drawable.ic_network_wifi;
            case CELLULAR -> R.drawable.ic_network_cellular;
            case ETHERNET, OTHER -> R.drawable.ic_network_wired;
            case NONE -> R.drawable.ic_network_off;
        };
        final String description = mContext.getString(switch (mNetwork) {
            case WIFI -> R.string.network_status_wifi;
            case CELLULAR -> R.string.network_status_cellular;
            case ETHERNET -> R.string.network_status_ethernet;
            case OTHER -> R.string.network_status_connected;
            case NONE -> R.string.network_status_offline;
        });
        UiAppearance.icon(mNetworkButton, icon, mNetwork == Network.NONE ? UiColor.MUTED : UiColor.TEXT);
        mNetworkButton.setContentDescription(description);
        mNetworkButton.setTooltipText(description);
    }

    private boolean readBluetoothOn() {
        return Settings.Global.getInt(mContext.getContentResolver(), Settings.Global.BLUETOOTH_ON, 0) != 0;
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

    private void updateBluetooth() {
        final boolean on = readBluetoothOn();
        if (on == mBluetoothOn) return;
        mBluetoothOn = on;
        renderBluetooth();
        notifyPresenceChanged();
    }

    private void setSignal(boolean cellularPresent, boolean measured, int level) {
        final boolean wasVisible = signalVisible();
        mCellularPresent = cellularPresent;
        mSignalMeasured = measured;
        mSignalLevel = Math.max(0, Math.min(4, level));
        renderSignal();
        if (wasVisible != signalVisible()) notifyPresenceChanged();
    }

    private void notifyPresenceChanged() {
        if (mPresenceChanged != null) mPresenceChanged.run();
    }

    private void renderBluetooth() {
        if (mBluetoothButton == null) return;
        UiAppearance.icon(mBluetoothButton, R.drawable.ic_bluetooth, UiColor.TEXT);
        final String description = mContext.getString(R.string.bluetooth_status_on);
        mBluetoothButton.setContentDescription(description);
        mBluetoothButton.setTooltipText(description);
    }

    private void renderSignal() {
        if (mSignalButton == null) return;
        UiAppearance.icon(mSignalButton, signalIcon(mSignalLevel),
                mSignalMeasured ? UiColor.TEXT : UiColor.MUTED);
        final String description = mContext.getString(signalDescription(mSignalMeasured, mSignalLevel), mSignalLevel);
        mSignalButton.setContentDescription(description);
        mSignalButton.setTooltipText(description);
    }

    private void renderVolume() {
        if (mVolumeButton == null || mAudio == null) return;
        final int volume = mAudio.getStreamVolume(AudioManager.STREAM_MUSIC);
        final int maximum = Math.max(1, mAudio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        final boolean muted = mAudio.isStreamMute(AudioManager.STREAM_MUSIC) || volume == 0;
        UiAppearance.icon(mVolumeButton, muted ? R.drawable.ic_volume_off : R.drawable.ic_volume, UiColor.TEXT);
        final String description = muted ? mContext.getString(R.string.volume_status_muted)
                : mContext.getString(R.string.volume_status_level, Math.round(volume * 100f / maximum));
        mVolumeButton.setContentDescription(description);
        mVolumeButton.setTooltipText(description);
    }
}
