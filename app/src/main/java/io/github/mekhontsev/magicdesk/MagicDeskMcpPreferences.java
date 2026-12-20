package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;
import java.util.Base64;

/** Private MCP transport settings; the bearer token never enters diagnostics. */
final class MagicDeskMcpPreferences {
    static final String HOST = "127.0.0.1";
    static final int PORT = 8765;

    private static final String PREFERENCES = "magicdesk_mcp";
    private static final String ENABLED = "enabled";
    enum Scope {
        LOCAL, NETWORK, REMOTE;
        final String id = name().toLowerCase(java.util.Locale.ROOT);
        final String key = id + "_access";
    }
    private static final String REMOTE_PAIR = "remote_pair";
    private static final String REMOTE_ENABLED = "remote_enabled";
    private static final String TOKEN = "token";
    private static final String NETWORK_ENABLED = "network_enabled";
    private static final String NETWORK_INTERFACE = "network_interface";
    private static final String NETWORK_PORT = "network_port";
    private static final String NETWORK_TOKEN = "network_token";

    private MagicDeskMcpPreferences() {
    }

    static boolean isEnabled(final Context context) {
        return preferences(context).getBoolean(ENABLED, false);
    }

    static synchronized Values load(final Context context) {
        final SharedPreferences preferences = preferences(context);
        return new Values(
                preferences.getBoolean(ENABLED, false),
                access(context, Scope.LOCAL), access(context, Scope.NETWORK),
                storedToken(preferences, TOKEN),
                preferences.getBoolean(NETWORK_ENABLED, false),
                preferences.getString(NETWORK_INTERFACE, ""),
                preferences.getInt(NETWORK_PORT, PORT),
                storedToken(preferences, NETWORK_TOKEN),
                preferences.getBoolean(REMOTE_ENABLED, false),
                preferences.getString(REMOTE_PAIR, ""), access(context, Scope.REMOTE));
    }

    static String endpoint() {
        return "http://" + HOST + ':' + PORT + "/mcp";
    }

    private static String storedToken(SharedPreferences prefs, String key) {
        String value = prefs.getString(key, "");
        return value == null || value.length() < 32 ? "" : value;
    }

    static synchronized String localConnectionToken(Context context) {
        SharedPreferences prefs = preferences(context);
        String existing = storedToken(prefs, TOKEN);
        if (!existing.isEmpty()) return existing;
        String created = newToken();
        return prefs.edit().putString(TOKEN, created).commit() ? created : "";
    }

    static synchronized String activeToken(Context context, boolean network) {
        SharedPreferences prefs = preferences(context);
        if (!prefs.getBoolean(ENABLED, false) || network && !prefs.getBoolean(NETWORK_ENABLED, false)) return "";
        return storedToken(prefs, network ? NETWORK_TOKEN : TOKEN);
    }

    static synchronized McpAccessPolicy access(Context context, Scope scope) {
        SharedPreferences prefs = preferences(context);
        return new McpAccessPolicy(prefs.getStringSet(scope.key, java.util.Set.of()));
    }

    static synchronized boolean remoteActive(Context context, String pairing) {
        var prefs = preferences(context);
        return !pairing.isEmpty() && prefs.getBoolean(ENABLED, false)
                && prefs.getBoolean(REMOTE_ENABLED, false) && pairing.equals(prefs.getString(REMOTE_PAIR, ""));
    }

    static synchronized boolean pairRemote(Context context, String pairing) {
        var prefs = preferences(context);
        if (!prefs.getBoolean(ENABLED, false) || pairing.isBlank()) return false;
        return prefs.edit().putString(REMOTE_PAIR, pairing).putBoolean(REMOTE_ENABLED, true)
                .remove(Scope.REMOTE.key).commit();
    }

    static synchronized boolean setRemoteEnabled(Context context, boolean enabled) {
        var prefs = preferences(context);
        if (enabled && (!prefs.getBoolean(ENABLED, false) || prefs.getString(REMOTE_PAIR, "").isEmpty()))
            return false;
        return prefs.edit().putBoolean(REMOTE_ENABLED, enabled).commit();
    }

    static synchronized boolean unpairRemote(Context context) {
        return preferences(context).edit().remove(REMOTE_PAIR).remove(REMOTE_ENABLED)
                .remove(Scope.REMOTE.key).commit();
    }

    static synchronized boolean setEnabled(
            final Context context, final boolean enabled) {
        final SharedPreferences prefs = preferences(context);
        final SharedPreferences.Editor editor = prefs.edit().putBoolean(ENABLED, enabled);
        if (enabled && storedToken(prefs, TOKEN).isEmpty()) editor.putString(TOKEN, newToken());
        if (!enabled) {
            for (Scope scope : Scope.values()) editor.remove(scope.key);
            editor.remove(REMOTE_ENABLED);
            editor.putBoolean(NETWORK_ENABLED, false);
        }
        return editor.commit();
    }

    static synchronized boolean setAccess(final Context context, final Scope scope,
            final java.util.Set<String> permissions) {
        return preferences(context).edit()
                .putStringSet(scope.key,
                        new McpAccessPolicy(permissions).names()).commit();
    }

    static synchronized boolean regenerateToken(final Context context) {
        return preferences(context).edit()
                .putString(TOKEN, newToken())
                .commit();
    }

    static synchronized boolean configureNetwork(final Context context, final String network,
            final int port) {
        if (network == null || network.isBlank() || port < 1024 || port > 65535) {
            throw new IllegalArgumentException("Select an interface and port 1024-65535");
        }
        final SharedPreferences prefs = preferences(context);
        final SharedPreferences.Editor editor = prefs.edit()
                .putString(NETWORK_INTERFACE, network).putInt(NETWORK_PORT, port);
        if (storedToken(prefs, NETWORK_TOKEN).isEmpty()) {
            editor.putString(NETWORK_TOKEN, newToken());
        }
        return editor.commit();
    }

    static synchronized boolean setNetworkEnabled(final Context context, final boolean enabled) {
        final SharedPreferences prefs = preferences(context);
        if (enabled && (!prefs.getBoolean(ENABLED, false) || prefs.getString(NETWORK_INTERFACE, "").isEmpty()
                || storedToken(prefs, NETWORK_TOKEN).isEmpty())) return false;
        return prefs.edit().putBoolean(NETWORK_ENABLED, enabled).commit();
    }

    static synchronized boolean regenerateNetworkToken(final Context context) {
        return preferences(context).edit().putString(NETWORK_TOKEN, newToken()).commit();
    }

    private static SharedPreferences preferences(final Context context) {
        return context.getApplicationContext().getSharedPreferences(
                PREFERENCES, Context.MODE_PRIVATE);
    }

    private static String newToken() {
        final byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static final class Values {
        final boolean enabled;
        final McpAccessPolicy localAccess;
        final McpAccessPolicy networkAccess;
        final String token;
        final boolean networkEnabled;
        final String networkInterface;
        final int networkPort;
        final String networkToken;
        final boolean remoteEnabled;
        final String remotePair;
        final McpAccessPolicy remoteAccess;

        Values(
                final boolean enabled,
                final McpAccessPolicy localAccess,
                final McpAccessPolicy networkAccess,
                final String token,
                final boolean networkEnabled,
                final String networkInterface,
                final int networkPort,
                final String networkToken, boolean remoteEnabled, String remotePair, McpAccessPolicy remoteAccess) {
            this.enabled = enabled;
            this.localAccess = localAccess;
            this.networkAccess = networkAccess;
            this.token = token == null ? "" : token;
            this.networkEnabled = networkEnabled;
            this.networkInterface = networkInterface == null ? "" : networkInterface;
            this.networkPort = networkPort;
            this.networkToken = networkToken == null ? "" : networkToken;
            this.remoteEnabled = remoteEnabled;
            this.remotePair = remotePair;
            this.remoteAccess = remoteAccess;
        }
    }
}
