package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageButton;

/**
 * Network, volume, Bluetooth and mobile-signal tray icons, rendered from the shared
 * {@link SystemControls} model. That model owns every platform observation; these icons
 * only present it and open their Control Center pages. Only a status component that the
 * current layout shows observes it.
 */
final class TaskbarStatusIndicators implements SystemControls.Listener {
    private final Context mContext;
    private final SystemControls mControls;
    private ImageButton mNetworkButton;
    private ImageButton mVolumeButton;
    private ImageButton mBluetoothButton;
    private ImageButton mSignalButton;
    private Runnable mPresenceChanged;
    private Runnable mStateChanged;
    private SystemControls.Snapshot mSnapshot;
    private boolean mAttached;
    private boolean mDeferPresence;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final Runnable mDeferredPresence = () -> {
        if (mPresenceChanged != null) mPresenceChanged.run();
    };

    TaskbarStatusIndicators(Context context) {
        mContext = context;
        mControls = SystemControls.get(context);
    }

    /**
     * Shows an indicator's symbol, muted in every state while it reports a degraded state, such
     * as no network. The theme's panel button style colors its symbol otherwise, as any other's.
     */
    private static void indicate(ImageButton button, int icon, boolean degraded) {
        UiAppearance.icon(button, icon, degraded ? UiColor.MUTED : UiColor.TEXT);
        UiAppearance.componentContent(button, degraded ? UiColor.MUTED : null);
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

    static int networkIcon(SystemControls.Network network) {
        return switch (network) {
            case WIFI -> R.drawable.ic_network_wifi;
            case CELLULAR -> R.drawable.ic_network_cellular;
            case ETHERNET, OTHER -> R.drawable.ic_network_wired;
            case NONE -> R.drawable.ic_network_off;
        };
    }

    static int networkDescription(SystemControls.Network network) {
        return switch (network) {
            case WIFI -> R.string.network_status_wifi;
            case CELLULAR -> R.string.network_status_cellular;
            case ETHERNET -> R.string.network_status_ethernet;
            case OTHER -> R.string.network_status_connected;
            case NONE -> R.string.network_status_offline;
        };
    }

    /** Bluetooth stays out of the tray while off, as in Android's status bar. */
    boolean bluetoothVisible() {
        return mSnapshot != null && mSnapshot.bluetoothOn();
    }

    /** Signal appears only while a cellular radio serves a SIM. */
    boolean signalVisible() {
        return mSnapshot != null && mSnapshot.cellularPresent();
    }

    SystemControls.Snapshot snapshot() {
        return mSnapshot;
    }

    void attach(ImageButton network, ImageButton volume, ImageButton bluetooth,
            ImageButton signal, Runnable presenceChanged, Runnable stateChanged) {
        mNetworkButton = network;
        mVolumeButton = volume;
        mBluetoothButton = bluetooth;
        mSignalButton = signal;
        mPresenceChanged = presenceChanged;
        mStateChanged = stateChanged;
        if (mSnapshot != null) render();
    }

    /**
     * Observes the shared model while the status component is on a panel. The current state
     * arrives at once, within the caller's layout; a change of presence that it reports is
     * handled after that layout.
     */
    void show(boolean shown) {
        if (shown == mAttached) return;
        mAttached = shown;
        if (!shown) {
            mControls.removeListener(this);
            return;
        }
        mDeferPresence = true;
        try {
            mControls.addListener(this);
        } finally {
            mDeferPresence = false;
        }
    }

    void release() {
        show(false);
        mMain.removeCallbacks(mDeferredPresence);
        mNetworkButton = null;
        mVolumeButton = null;
        mBluetoothButton = null;
        mSignalButton = null;
        mPresenceChanged = null;
        mStateChanged = null;
    }

    void adjustVolume(int direction) {
        mControls.adjustVolume(direction);
    }

    @Override public void onSystemControlsChanged(SystemControls.Snapshot snapshot) {
        final boolean presence = mSnapshot == null || mSnapshot.bluetoothOn() != snapshot.bluetoothOn()
                || mSnapshot.cellularPresent() != snapshot.cellularPresent();
        mSnapshot = snapshot;
        render();
        if (mStateChanged != null) mStateChanged.run();
        if (!presence || mPresenceChanged == null) return;
        if (mDeferPresence) mMain.post(mDeferredPresence);
        else mPresenceChanged.run();
    }

    private void render() {
        final SystemControls.Snapshot state = mSnapshot;
        if (state == null) return;
        if (mNetworkButton != null) {
            String description = mContext.getString(networkDescription(state.network()));
            if (state.network() == SystemControls.Network.WIFI && state.wifiSsid() != null) {
                description = mContext.getString(R.string.network_status_wifi_named, state.wifiSsid());
            }
            indicate(mNetworkButton, networkIcon(state.network()),
                    state.network() == SystemControls.Network.NONE);
            mNetworkButton.setContentDescription(description);
            mNetworkButton.setTooltipText(description);
        }
        if (mBluetoothButton != null) {
            UiAppearance.icon(mBluetoothButton, R.drawable.ic_bluetooth, UiColor.TEXT);
            final String description = mContext.getString(R.string.bluetooth_status_on);
            mBluetoothButton.setContentDescription(description);
            mBluetoothButton.setTooltipText(description);
        }
        if (mSignalButton != null) {
            indicate(mSignalButton, signalIcon(state.signalLevel()), !state.signalMeasured());
            final String description = mContext.getString(signalDescription(state.signalMeasured(), state.signalLevel()),
                    state.signalLevel());
            mSignalButton.setContentDescription(description);
            mSignalButton.setTooltipText(description);
        }
        if (mVolumeButton != null) {
            UiAppearance.icon(mVolumeButton, state.muted() ? R.drawable.ic_volume_off : R.drawable.ic_volume, UiColor.TEXT);
            final String description = state.muted() ? mContext.getString(R.string.volume_status_muted)
                    : mContext.getString(R.string.volume_status_level,
                            Math.round(state.volume() * 100f / state.volumeMaximum()));
            mVolumeButton.setContentDescription(description);
            mVolumeButton.setTooltipText(description);
        }
    }
}
