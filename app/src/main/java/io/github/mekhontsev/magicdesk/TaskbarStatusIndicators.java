package io.github.mekhontsev.magicdesk;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageButton;

/**
 * Network and volume tray icons. Both follow platform callbacks (default-network and volume
 * broadcasts); neither polls, and neither owns the settings it opens.
 */
final class TaskbarStatusIndicators {
    enum Network { NONE, WIFI, CELLULAR, ETHERNET, OTHER }

    private static final String VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION";
    private final Context mContext;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ConnectivityManager mConnectivity;
    private final AudioManager mAudio;
    private ImageButton mNetworkButton;
    private ImageButton mVolumeButton;
    private Network mNetwork = Network.NONE;
    private boolean mRegistered;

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

    void attach(ImageButton network, ImageButton volume) {
        mNetworkButton = network;
        mVolumeButton = volume;
        if (!mRegistered) {
            mRegistered = true;
            if (mConnectivity != null) {
                final android.net.Network active = mConnectivity.getActiveNetwork();
                setNetwork(classify(active == null ? null : mConnectivity.getNetworkCapabilities(active)));
                mConnectivity.registerDefaultNetworkCallback(mNetworkCallback);
            }
            // A protected system broadcast, registered the same way as the Desktop audio panel.
            mContext.registerReceiver(mVolumeReceiver, new IntentFilter(VOLUME_CHANGED_ACTION));
        }
        renderNetwork();
        renderVolume();
    }

    void release() {
        if (mRegistered) {
            mRegistered = false;
            if (mConnectivity != null) {
                try { mConnectivity.unregisterNetworkCallback(mNetworkCallback); }
                catch (IllegalArgumentException ignored) { /* Already unregistered by the platform. */ }
            }
            mContext.unregisterReceiver(mVolumeReceiver);
        }
        mMain.removeCallbacksAndMessages(null);
        mNetworkButton = null;
        mVolumeButton = null;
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
