package io.github.mekhontsev.magicdesk;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Same optional settings-helper contract for native Termux and explicitly entered Linux guests. */
final class LinuxAppearanceLaunch {
    private static final String SOCKET = "MAGICDESK_APPEARANCE_SOCKET";
    private final String helper;
    private final Map<String, String> environment;
    private final boolean guest;
    private volatile String admittedEndpoint;

    LinuxAppearanceLaunch(String nativeDirectory, boolean enabled, boolean guest, int scheme) {
        this.guest = guest;
        helper = nativeDirectory + "/libmagicdesk_linux_settings.so";
        if (!enabled) { environment = Map.of(); return; }
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        Map<String, String> values = new LinkedHashMap<>();
        values.put(SOCKET, "magicdesk-appearance-" + UUID.randomUUID());
        values.put("MAGICDESK_APPEARANCE_TOKEN", java.util.HexFormat.of().formatHex(secret));
        values.put("MAGICDESK_COLOR_SCHEME", Integer.toString(
                io.github.mekhontsev.magicdesk.hosted.HostedColorScheme.require(scheme)));
        environment = java.util.Collections.unmodifiableMap(values);
    }
    void configure(Map<String, String> target) { target.putAll(environment); }
    static void useExecutorAdmission(Map<String, String> server) {
        if (server.containsKey(SOCKET)) server.put(SOCKET, "");
    }
    void admit(CommandExecution commands, OperationResources resources, ExecutorSocketEndpoint.Sink sink) {
        if (environment.isEmpty()) return;
        var slot = resources.reserve();
        admittedEndpoint = "";
        try {
            var endpoint = new ExecutorSocketEndpoint(commands.uid, 5000, commands.endpointFactory(), sink,
                    LinuxAppearanceLaunch::unavailable);
            slot.attach(endpoint);
            admittedEndpoint = endpoint.name;
        } catch (java.io.IOException | RuntimeException error) {
            slot.close();
            unavailable(error);
        }
    }
    private static void unavailable(Throwable error) {
        android.util.Log.w("LinuxAppearance", "Settings endpoint unavailable; continuing without portal", error);
    }
    String exports() {
        if (environment.isEmpty()) return "";
        StringBuilder result = new StringBuilder(" MAGICDESK_APPEARANCE_HELPER=").append(q(helper));
        String endpoint = admittedEndpoint;
        environment.forEach((key, value) -> result.append(' ').append(key).append('=')
                .append(q(key.equals(SOCKET) && endpoint != null ? endpoint : value)));
        return result.toString();
    }
    String command(String command, String shell) {
        if (environment.isEmpty() || guest) return command;
        return "exec " + q(helper) + " -- " + q(shell) + " -c " + q(command);
    }
    private static String q(String value) { return ShellCommandLine.quote(value); }
}
