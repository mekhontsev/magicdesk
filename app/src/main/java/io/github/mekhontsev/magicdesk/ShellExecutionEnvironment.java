package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/** Stable Android shell environment shared by every MagicDesk exec transport. */
final class ShellExecutionEnvironment {
    private ShellExecutionEnvironment() {
    }

    static ProcessBuilder processBuilder(
            final android.content.Context context,
            final boolean interactive,
            final String... command) throws IOException {
        final String shell = AndroidShell.requireExecutable(context.getApplicationInfo().nativeLibraryDir);
        final ProcessBuilder builder = new ProcessBuilder(command);
        final int uid = android.system.Os.getuid();
        final RuntimeDataPaths paths = RuntimeDataPaths.selected(uid, context.getDataDir().toPath());
        RuntimeDataPaths.preparePrivilegedParent(uid);
        NativeShell.prepare(builder.environment(), paths, shell, uid, interactive, false);
        applyConsole(builder.environment(), paths);
        return builder;
    }

    static ProcessBuilder command(android.content.Context context, String command) throws IOException {
        return processBuilder(context, false, AndroidShell.path(context), "-c", command);
    }

    static void applyConsole(Map<String, String> environment, RuntimeDataPaths paths) {
        environment.put("SHROOT_LIBRARY", paths.linux().toString());
        CommandShellEnvironment.apply(environment);
        environment.put(FrameworkWindowGeometry.ENVIRONMENT_KEY,
                FrameworkWindowGeometry.enabled() ? "1" : "0");
    }

    static String prepareToolsDirectory() throws IOException {
        int uid = android.system.Os.getuid();
        RuntimeDataPaths.preparePrivilegedParent(uid);
        var paths = RuntimeDataPaths.privileged(uid);
        paths.prepare();
        return paths.tools().toString();
    }

    static String diagnostics(final int uid) {
        final RuntimeDataPaths paths = RuntimeDataPaths.privileged(uid);
        return "uid=" + uid
                + ", home=" + paths.home()
                + ", tools=" + paths.tools()
                + ", TERM=xterm-256color";
    }

}
