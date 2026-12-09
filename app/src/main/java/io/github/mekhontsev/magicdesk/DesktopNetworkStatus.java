package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import java.util.function.Consumer;

/** The default route, observed only while a workspace control displays it. */
final class DesktopNetworkStatus {
    private final Context context;
    private final SharedUiObservation<Link> changes = new SharedUiObservation<>(this::observeNetwork);

    DesktopNetworkStatus(Context context) { this.context = context; }

    void observe(UiSubscriptions.Scope scope, Consumer<Link> listener) {
        changes.observe(scope, listener);
    }

    private void observeNetwork(UiSubscriptions.Scope scope, Consumer<Link> publish) {
        var manager = context.getSystemService(ConnectivityManager.class);
        if (manager == null) { publish.accept(Link.UNKNOWN); return; }
        var callback = new ConnectivityManager.NetworkCallback() {
            private Network current;
            @Override public void onAvailable(Network next) {
                current = next;
            }
            @Override public void onCapabilitiesChanged(Network source, NetworkCapabilities caps) {
                if (scope.isActive() && source.equals(current)) publish.accept(Link.from(caps));
            }
            @Override public void onLost(Network source) {
                if (scope.isActive() && source.equals(current)) { current = null; publish.accept(Link.OFFLINE); }
            }
        };
        try {
            scope.acquire(() -> manager.registerDefaultNetworkCallback(callback, new Handler(Looper.getMainLooper())),
                    () -> manager.unregisterNetworkCallback(callback));
            Network active = manager.getActiveNetwork();
            publish.accept(active == null ? Link.OFFLINE : Link.from(manager.getNetworkCapabilities(active)));
        } catch (RuntimeException unavailable) {
            android.util.Log.w("MagicDeskNetwork", "Default network observation unavailable", unavailable);
            publish.accept(Link.UNKNOWN);
        }
    }

    enum Link {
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
}
