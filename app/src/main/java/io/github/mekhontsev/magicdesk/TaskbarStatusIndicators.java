package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.widget.ImageButton;

/** Only components used by the current layout subscribe to Android state. */
final class TaskbarStatusIndicators {
    private final ImageButton network, volume;
    private final DesktopMediaVolume media;
    private final UiSubscriptions connectivity = new UiSubscriptions(), audio = new UiSubscriptions();
    private Link lastLink;

    TaskbarStatusIndicators(ImageButton network, ImageButton volume, DesktopMediaVolume media) {
        this.network = network;
        this.volume = volume;
        this.media = media;
        volume.setOnGenericMotionListener((view, event) -> {
            if (event.getActionMasked() != MotionEvent.ACTION_SCROLL) return false;
            float delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (delta == 0) return false;
            media.adjust(delta > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER);
            return true;
        });
    }

    void show(boolean showNetwork, boolean showVolume) {
        if (showNetwork) connectivity.start(this::observeNetwork);
        else connectivity.stop();
        if (showVolume) audio.start(scope -> media.observe(scope, this::renderVolume));
        else audio.stop();
    }

    void close() {
        ResourceCleanup.run(connectivity::stop, audio::stop);
    }

    private void observeNetwork(UiSubscriptions.Scope scope) {
        var manager = network.getContext().getSystemService(ConnectivityManager.class);
        if (manager == null) { render(Link.UNKNOWN); return; }
        var callback = new ConnectivityManager.NetworkCallback() {
            private Network current;
            @Override public void onAvailable(Network next) {
                current = next;
            }
            @Override public void onCapabilitiesChanged(Network source, NetworkCapabilities caps) {
                if (scope.isActive() && source.equals(current)) render(Link.from(caps));
            }
            @Override public void onLost(Network source) {
                if (scope.isActive() && source.equals(current)) { current = null; render(Link.OFFLINE); }
            }
        };
        try {
            scope.acquire(() -> manager.registerDefaultNetworkCallback(callback, new Handler(Looper.getMainLooper())),
                    () -> manager.unregisterNetworkCallback(callback));
            Network active = manager.getActiveNetwork();
            render(active == null ? Link.OFFLINE : Link.from(manager.getNetworkCapabilities(active)));
        } catch (RuntimeException unavailable) {
            android.util.Log.w("MagicDeskNetwork", "Default network observation unavailable", unavailable);
            render(Link.UNKNOWN);
        }
    }

    private enum Link {
        UNKNOWN(R.drawable.ic_network_off, R.string.state_unavailable),
        OFFLINE(R.drawable.ic_network_off, R.string.network_status_offline),
        WIFI(R.drawable.ic_network_wifi, R.string.network_status_wifi),
        CELLULAR(R.drawable.ic_network_cellular, R.string.network_status_cellular),
        ETHERNET(R.drawable.ic_network_wired, R.string.network_status_ethernet),
        OTHER(R.drawable.ic_desktop_web_link, R.string.network_status_connected);
        final int icon, label;
        Link(int icon, int label) { this.icon = icon; this.label = label; }
        static Link from(NetworkCapabilities caps) {
            if (caps == null) return UNKNOWN;
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return ETHERNET;
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return WIFI;
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return CELLULAR;
            return OTHER;
        }
    }

    private void render(Link state) {
        if (state == lastLink) return;
        lastLink = state;
        UiAppearance.icon(network, state.icon, state == Link.OFFLINE || state == Link.UNKNOWN ? UiColor.MUTED : UiColor.TEXT);
        describe(network, network.getContext().getString(state.label));
    }

    private void renderVolume(DesktopMediaVolume.Level level) {
        Context context = volume.getContext();
        boolean muted = level != null && (level.muted() || level.value() == 0);
        UiAppearance.icon(volume, muted ? R.drawable.ic_volume_off : R.drawable.ic_volume, UiColor.TEXT);
        describe(volume, level == null ? context.getString(R.string.audio_unavailable)
                : muted ? context.getString(R.string.volume_status_muted)
                : context.getString(R.string.volume_status_level, Math.round(level.value() * 100f / Math.max(1, level.max()))));
    }

    private static void describe(ImageButton button, String text) {
        button.setContentDescription(text);
        button.setTooltipText(text);
    }
}
