package io.github.mekhontsev.magicdesk;

import java.util.List;
import java.util.Map;

/** Optional protocol endpoints, never a command channel or a host filesystem grant. */
public final class LinuxConnectionContract {
    public static final String ACTION = "io.github.mekhontsev.magicdesk.CONNECT_LINUX";
    public static final String VIEWER_CONNECTION = "viewerConnection";
    public static final String NEW_DISPLAY = "newDisplay";
    public static final String VIEWER_AVAILABLE = "viewerAvailable";
    public static final int FORMAT = 1;
    public static final String PIPEWIRE_PATH = "/tmp/magicdesk-audio/pipewire";
    public static final String PULSE_PATH = "/tmp/magicdesk-audio/pulse";
    public static final String WAYLAND_PATH = "/tmp/magicdesk-wayland/wayland-0";
    public static final String WEB_ENDPOINT = "/tmp/magicdesk-web.sock";
    public static final String CREDENTIALS = "/tmp/magicdesk-connection";
    public static final String XAUTHORITY = CREDENTIALS + "/Xauthority";
    public static final String WINDOW_SOCKET = "/tmp/magicdesk-window.sock";
    public static final String WINDOW_TOKEN_FILE = "window-token";

    public static String windowHelper(String protocol) {
        if (!"x11".equals(protocol) && !"wayland".equals(protocol))
            throw new IllegalArgumentException("Android windows require a graphics protocol");
        return "libmagicdesk_window_" + protocol + ".so";
    }

    public static List<String> launchArguments(int format, Map<String, String> endpoints) {
        return launchArguments(format, endpoints, null);
    }

    public static List<String> launchArguments(int format, Map<String, String> endpoints, String credentials) {
        if (format != FORMAT) throw new IllegalArgumentException("Unsupported Linux connection format");
        var arguments = new java.util.ArrayList<String>();
        if (endpoints.get("pipewire")!=null || endpoints.get("pulse")!=null) {
            String nativeEndpoint = endpoint(endpoints.get("pipewire"));
            String pulseEndpoint = endpoint(endpoints.get("pulse"));
            if (nativeEndpoint.equals(pulseEndpoint)) throw new IllegalArgumentException("Duplicate audio endpoints");
            arguments.addAll(List.of("--socket-path", PIPEWIRE_PATH, nativeEndpoint,
                "--socket-path", PULSE_PATH, pulseEndpoint,
                "--env", "PIPEWIRE_REMOTE=" + PIPEWIRE_PATH,
                "--env", "PULSE_SERVER=unix:" + PULSE_PATH));
        }
        if (endpoints.containsKey("internetEndpoint")) {
            arguments.addAll(List.of("--socket-path",WEB_ENDPOINT,endpoint(endpoints.get("internetEndpoint")),
                    "--env","MAGICDESK_WEB_ENDPOINT=" + WEB_ENDPOINT));
        }
        if (endpoints.containsKey("automationEndpoint") || endpoints.containsKey("automationToken")) {
            String token=endpoints.get("automationToken");
            if (token==null || !token.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid automation credential");
            arguments.addAll(List.of("--socket-path","/tmp/magicdesk-mcp.sock",endpoint(endpoints.get("automationEndpoint")),
                    "--env","MAGICDESK_AUTOMATION_SOCKET=/tmp/magicdesk-mcp.sock",
                    "--env","MAGICDESK_AUTOMATION_TOKEN="+token,"--env","MAGICDESK_AUTOMATION_HELPER="+SESSION_HELPER));
        }
        String protocol = endpoints.get("graphicsProtocol");
        boolean windows = endpoints.containsKey("windowEndpoint") || endpoints.containsKey("windowToken");
        if (windows) {
            String token = endpoints.get("windowToken");
            if (protocol == null || token == null || !token.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Incomplete Android window grant");
            arguments.addAll(List.of("--socket-path", WINDOW_SOCKET, endpoint(endpoints.get("windowEndpoint"))));
        }
        if (protocol != null) {
            String graphics = endpoint(endpoints.get("graphicsEndpoint"));
            switch (protocol) {
                case "wayland" -> arguments.addAll(List.of("--socket-path", WAYLAND_PATH, graphics,
                        "--env", "WAYLAND_DISPLAY=" + WAYLAND_PATH));
                case "x11" -> {
                    String display = endpoints.get("display");
                    if (display == null || !display.matches("[0-9]{1,5}") || Integer.parseInt(display) > 65535)
                        throw new IllegalArgumentException("Invalid X11 display");
                    String socket = "/tmp/.X11-unix/X" + display;
                    arguments.addAll(List.of("--socket-resource-path", socket, graphics,
                            "--socket-resource-abstract", socket, graphics,
                            "--env", "DISPLAY=:" + display,
                            "--env", "XAUTHORITY=" + XAUTHORITY));
                }
                default -> throw new IllegalArgumentException("Unsupported graphics protocol");
            }
        }
        if (windows || "x11".equals(protocol)) {
            if (credentials == null || !credentials.startsWith("/"))
                throw new IllegalArgumentException("Private connection credentials are required");
            arguments.addAll(List.of("--bind-ro-create", credentials, CREDENTIALS));
        }
        if (arguments.isEmpty()) throw new IllegalArgumentException("No Linux services granted");
        return List.copyOf(arguments);
    }
    public static final String HELPERS="/tmp/magicdesk-session-tools";
    public static final String SESSION_HELPER=HELPERS+"/libmagicdesk_linux_settings.so";

    private static String endpoint(String value) {
        if (value == null || !value.matches("magicdesk-[a-z0-9-]{16,80}"))
            throw new IllegalArgumentException("Invalid Linux connection endpoint");
        return value;
    }

    private LinuxConnectionContract() { }
}
