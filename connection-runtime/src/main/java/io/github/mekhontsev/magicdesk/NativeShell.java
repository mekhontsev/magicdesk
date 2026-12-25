package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** APK-local shell and private programs. No command endpoint, privileged service or Linux store. */
public final class NativeShell {
    static final String EXEC_ROOT = "MAGICDESK_EXEC_ROOT";
    static final String LIBRARIES = "MAGICDESK_GUEST_LIBRARIES";
    private static final String SYSTEM_PATH = String.join(":",
            "/system/bin",
            "/system/xbin",
            "/product/bin",
            "/system_ext/bin",
            "/vendor/bin",
            "/vendor/xbin",
            "/odm/bin",
            "/apex/com.android.runtime/bin",
            "/apex/com.android.art/bin");

    private NativeShell() { }

    public static ProcessBuilder capsule(RuntimeDataPaths paths, String libraries, int rows, int columns,
            boolean full) throws IOException {
        String shell = AndroidShell.requireExecutable(libraries);
        var builder = new ProcessBuilder(libraries + "/libmagicdesk_pty_bridge.so", Integer.toString(rows),
                Integer.toString(columns), paths.home().toString(), shell);
        int uid = android.system.Os.getuid();
        prepare(builder.environment(), paths, shell, uid, true, full);
        var env = builder.environment();
        env.remove("SHROOT_LIBRARY");
        env.put("XDG_CONFIG_HOME", paths.home().resolve(".config").toString());
        env.put("XDG_DATA_HOME", paths.home().resolve(".local/share").toString());
        env.put("XDG_STATE_HOME", paths.home().resolve(".local/state").toString());
        return builder.directory(paths.home().toFile());
    }

    static void prepare(Map<String,String> env, RuntimeDataPaths paths, String shell,
            int uid, boolean interactive, boolean full) throws IOException {
        paths.prepare();
        paths.prepareNative();
        AndroidShell.installAliases(paths.tools(), shell);
        apply(env, uid, interactive, paths, shell);
        env.put(EXEC_ROOT, paths.root().toRealPath().toString());
        env.put(LIBRARIES, Path.of(shell).getParent().toString());
        configureLaunch(env, paths.prefix(), uid, full);
        if (interactive) prepareInteractiveShell(paths.config().resolve("shellrc"),uid);
    }

    static void configureLaunch(Map<String,String> env, Path prefix, int uid, boolean full) {
        env.remove("MAGICDESK_INTERPRETERS");
        try {
            String mappings = interpreters(prefix);
            if (!mappings.isEmpty()) env.put("MAGICDESK_INTERPRETERS", mappings);
            env.put("MAGICDESK_HOST", full ? "full" : uid >= 10000 || !mappings.isEmpty() ? "native" : "direct");
        } catch (IOException invalid) {
            // Fail closed for private executables, but retain the shell and tools to repair the manifest.
            env.put("MAGICDESK_HOST", "invalid");
        }
    }

    static void prepareInteractiveShell(Path target,int uid) throws IOException {
        ShellScriptFile.install(target, TerminalShellIntegration.androidPrompt(uid==0), false);
    }

    // A package selects PT_INTERP names, never shell code or Android paths.
    // Resolve the prefix once per session so transfers can change the owning UID.
    static String interpreters(Path prefix) throws IOException {
        Path file = prefix.resolve("etc/shroot/interpreters");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return "";
        byte[] bytes;
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = ByteStreams.readUpTo(in, 65537);
        }
        if (bytes.length > 65536) throw new IOException("Interpreter manifest too large: " + file);
        var names = new HashSet<String>();
        var pairs = new ArrayList<String>();
        for (String line : new String(bytes, java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            int tab = line.indexOf('\t');
            if (tab < 2 || line.charAt(0) != '/' || tab != line.lastIndexOf('\t') || line.indexOf('\0') >= 0
                    || line.indexOf('\r') >= 0 || tab + 1 == line.length() || !names.add(line.substring(0, tab))
                    || names.size() > 16) throw new IOException("Invalid interpreter manifest: " + file);
            Path loader = prefix.resolve(line.substring(tab + 1)).normalize();
            if (line.charAt(tab + 1) == '/' || loader.equals(prefix) || !loader.startsWith(prefix))
                throw new IOException("Expected a prefix-relative loader: " + file);
            pairs.add(line.substring(0, tab));
            pairs.add(loader.toString());
        }
        return String.join("\n", pairs);
    }

    static void apply(
            final Map<String, String> environment,
            final int uid,
            final boolean interactive,
            final RuntimeDataPaths paths,
            final String shell) {
        if (environment == null) {
            throw new IllegalArgumentException("missing process environment");
        }
        removeHostEnvironment(environment);
        AndroidShell.apply(environment, shell);
        environment.put("HOME", paths.home().toString());
        environment.put("PREFIX", paths.prefix().toString());
        environment.put("MAGICDESK_ROOT", paths.root().toString());
        environment.put("TMPDIR", paths.temporary().toString());
        environment.put("XDG_CONFIG_HOME", paths.config().toString());
        environment.put("XDG_DATA_HOME", paths.data().toString());
        environment.put("XDG_CACHE_HOME", paths.cache().toString());
        environment.put("XDG_STATE_HOME", paths.state().toString());
        environment.put("MAGICDESK_RUNTIME", paths.runtime().toString());
        environment.put("MAGICDESK_TOOLS", paths.tools().toString());
        environment.put("PATH", paths.tools() + ":" + SYSTEM_PATH + ":" + paths.prefix().resolve("bin"));
        environment.put("USER", uid == 0 ? "root" : uid == 2000 ? "shell" : "u" + uid / 100000 + "_a" + (uid % 100000 - 10000));
        environment.put("LOGNAME", environment.get("USER"));
        environment.put("LANG", "C.UTF-8");
        environment.put("LC_ALL", "C.UTF-8");
        environment.put("TERM", interactive ? "xterm-256color" : "dumb");
        if (interactive) {
            environment.put("COLORTERM", "truecolor");
            environment.put("ENV", paths.config() + "/shellrc");
        } else {
            environment.remove("COLORTERM");
            environment.remove("ENV");
        }
    }

    private static void removeHostEnvironment(
            final Map<String, String> environment) {
        final List<String> names = new ArrayList<>(environment.keySet());
        for (final String name : names) {
            if (name.startsWith("TERMUX_")
                    || name.startsWith("SHELL_CMD__")
                    || name.equals(EXEC_ROOT)
                    || name.equals(LIBRARIES)
                    || name.equals("MAGICDESK_HOST")
                    || name.equals("TMUX_TMPDIR")
                    || name.equals("PWD")
                    || name.equals("OLDPWD")
                    || name.equals("LD_PRELOAD")
                    || name.equals("LD_LIBRARY_PATH")) {
                environment.remove(name);
            }
        }
    }

}
