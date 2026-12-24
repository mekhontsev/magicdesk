package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Installs the same Android-only CLI entry point in each explicitly launched shell environment. */
final class CommandShellEnvironment {
    static final String APK_ENV = "MAGICDESK_COMMAND_APK";
    static final String EXEC_ROOT = "MAGICDESK_EXEC_ROOT";
    private static volatile Values sValues;
    static final String BODY = "unset LD_PRELOAD LD_LIBRARY_PATH\n"
            + "export CLASSPATH=\"${" + APK_ENV + ":?Open a new MagicDesk console}\"\n"
            + "exec /system/bin/app_process / io.github.mekhontsev.magicdesk.MagicDeskCli \"$@\"\n";
    static final String CONNECT_BODY = "exec \"${MAGICDESK_COMMAND_BRIDGE:?Open a new MagicDesk console}\" \"$@\"\n";

    private CommandShellEnvironment() { }

    static void configure(String endpoint, String apk, android.content.pm.ApplicationInfo client) throws IOException {
        configure(endpoint, apk, client, Path.of(ShellExecutionEnvironment.prepareToolsDirectory()), null);
    }

    static void configureLocal(android.content.Context context, String endpoint) throws IOException {
        var paths = RuntimeDataPaths.selected(android.system.Os.getuid(), context.getDataDir().toPath());
        paths.prepare();
        configure(endpoint, context.getApplicationInfo().sourceDir, context.getApplicationInfo(),
                paths.tools(), paths.root().toRealPath());
    }

    private static void configure(String endpoint, String apk, android.content.pm.ApplicationInfo client,
            Path directory, Path appRoot) throws IOException {
        boolean interpreted = appRoot != null;
        String libraries=client.nativeLibraryDir;
        if (endpoint == null || !endpoint.contains(":") || apk == null || !apk.startsWith("/")) {
            throw new IllegalArgumentException("Invalid command environment");
        }
        final String shell = AndroidShell.path(libraries);
        AndroidShell.installAliases(directory, shell);
        ShellScriptFile.install(directory.resolve("magicdesk"), AndroidShell.script(shell, BODY), !interpreted);
        ShellScriptFile.install(directory.resolve("magicdesk-connect"), AndroidShell.script(shell, CONNECT_BODY), !interpreted);
        ShellScriptFile.install(directory.resolve(GuestLaunchPlan.TOOL), AndroidShell.script(shell, GuestRuntimeCommand.BODY), !interpreted);
        if (interpreted) {
            Path functions = directory.resolve("functions");
            Files.createDirectories(functions);
            for (String name : new String[]{"magicdesk", "magicdesk-connect", GuestLaunchPlan.TOOL}) {
                ShellScriptFile.install(functions.resolve(name), name + "() { \"$MAGICDESK_ANDROID_SHELL\" \"$MAGICDESK_TOOLS/"
                        + name + "\" \"$@\"; }\n", true);
            }
        }
        Files.deleteIfExists(directory.resolve("magicdesk-guest"));
        sValues = new Values(endpoint, apk, libraries, Integer.toString(client.uid),
                interpreted ? directory.resolve("functions").toString() : null, appRoot);
    }

    static void apply(Map<String, String> environment) {
        final Values values = sValues;
        // Never retain a channel inherited from an unrelated launcher or an older process.
        environment.remove(MagicDeskCli.ENDPOINT_ENV);
        environment.remove(APK_ENV);
        environment.remove("MAGICDESK_COMMAND_BUILD");
        environment.remove("MAGICDESK_COMMAND_UID");
        environment.remove("MAGICDESK_COMMAND_CLIENT");
        environment.remove("MAGICDESK_COMMAND_BRIDGE");
        environment.remove(GuestRuntimeCommand.LIBRARIES_ENV);
        environment.remove("MAGICDESK_CONSOLE");
        environment.remove(EXEC_ROOT);
        environment.remove("FPATH");
        if (values == null) return;
        environment.put(MagicDeskCli.ENDPOINT_ENV, values.endpoint);
        environment.put("MAGICDESK_COMMAND_BUILD", BuildConfig.SOURCE_ID);
        environment.put("MAGICDESK_COMMAND_UID", values.clientUid);
        environment.put("MAGICDESK_COMMAND_CLIENT", values.libraries + "/libmagicdesk_command_client.so");
        environment.put("MAGICDESK_COMMAND_BRIDGE", values.libraries + "/libmagicdesk_command_bridge.so");
        environment.put(APK_ENV, values.apk);
        environment.put(GuestRuntimeCommand.LIBRARIES_ENV, values.libraries);
        environment.put("MAGICDESK_CONSOLE", "1");
        if (values.appRoot != null) environment.put(EXEC_ROOT, values.appRoot.toString());
        if (values.functions != null) environment.put("FPATH", values.functions);
    }

    static String termuxSetup(String endpoint, String apk, String libraries) {
        // The script carries no authority: only this invocation inherits the private channel.
        return "unset MAGICDESK_CONSOLE " + EXEC_ROOT + "\nexport " + MagicDeskCli.ENDPOINT_ENV + "=" + ShellCommandLine.quote(endpoint) + "\n"
                + "export MAGICDESK_COMMAND_BUILD=" + ShellCommandLine.quote(BuildConfig.SOURCE_ID) + "\n"
                + "export MAGICDESK_COMMAND_CLIENT=" + ShellCommandLine.quote(libraries + "/libmagicdesk_command_client.so") + "\n"
                + "export MAGICDESK_COMMAND_BRIDGE=" + ShellCommandLine.quote(libraries + "/libmagicdesk_command_bridge.so") + "\n"
                + "export " + APK_ENV + "=" + ShellCommandLine.quote(apk) + "\n"
                + """
                (
                  bin="${HOME:?}/.local/libexec/magicdesk"
                  [[ -d $bin ]] || mkdir -p -- "$bin" || exit 1
                  tmp=
                  trap '[[ -z $tmp ]] || rm -f -- "$tmp"' EXIT
                  install_wrapper() {
                    local target="$bin/$1" current LC_ALL=C
                    # EOF before size+1 with no NUL: compare exact bytes, including trailing newlines.
                    if [[ -f $target && ! -L $target && -x $target ]] &&
                       ! IFS= read -r -d '' -n "$((${#2} + 1))" current < "$target" &&
                       [[ $current == "$2" ]]; then return 0; fi
                    tmp=$(mktemp -- "$bin/.command.XXXXXXXX") || return 1
                    printf '%s' "$2" > "$tmp" && chmod 700 "$tmp" && mv -fT -- "$tmp" "$target" || return 1
                    tmp=
                  }
                """
                + "  install_wrapper magicdesk " + ShellCommandLine.quote(AndroidShell.script(AndroidShell.path(libraries), BODY)) + " || exit 1\n"
                + "  install_wrapper magicdesk-connect " + ShellCommandLine.quote(AndroidShell.script(AndroidShell.path(libraries), CONNECT_BODY)) + "\n"
                + ") || exit 1\nexport PATH=\"${HOME:?}/.local/libexec/magicdesk:$PATH\"\n";
    }

    private record Values(String endpoint, String apk, String libraries, String clientUid, String functions, Path appRoot) { }
}
