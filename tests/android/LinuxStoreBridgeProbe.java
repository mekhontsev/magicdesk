package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;

/** Run the packaged User console against a private data directory and command listener. */
public final class LinuxStoreBridgeProbe extends ContextWrapper implements AutoCloseable {
    private final Path home;
    private final ApplicationInfo app = new ApplicationInfo();

    public LinuxStoreBridgeProbe(Path home) throws IOException {
        super(null);
        this.home = home;
        app.uid = android.os.Process.myUid();
        app.nativeLibraryDir = home.resolve("lib").toString();
        app.sourceDir = home.resolve("app.apk").toString();
        AutomationCommandRuntime.get(this).prepareLocal();
    }

    @Override public Context getApplicationContext() { return this; }
    @Override public SharedPreferences getSharedPreferences(String name, int mode) {
        // A fresh console sees the caller's defaults, not the installed app's preferences.
        return (SharedPreferences) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getBoolean")) return args[1];
                    throw new UnsupportedOperationException(name + ": " + method);
                });
    }
    @Override public android.content.pm.PackageManager getPackageManager() { return null; }
    @Override public String getSystemServiceName(Class<?> type) { return null; }
    @Override public ApplicationInfo getApplicationInfo() { return app; }
    @Override public File getDataDir() { return home.toFile(); }
    @Override public File getFilesDir() { return home.resolve("files").toFile(); }
    @Override public void close() { AutomationCommandRuntime.closeCurrent(); }

    public String scope(Path store) {
        return GuestLaunchSettings.scope(new CommandExecution(this, DesktopExecBackend.APP), store.toString());
    }

    public void run(int expected, String tool, String... args) throws IOException {
        var paths = RuntimeDataPaths.selected(app.uid, home);
        var command = ShellExecutionEnvironment.processBuilder(this,false,AndroidShell.path(this),paths.tools().resolve(tool).toString())
                .directory(getDataDir()).inheritIO();
        command.command().addAll(java.util.List.of(args));
        try {
            int code = command.start().waitFor();
            if (code != expected) throw new AssertionError(command.command() + ": expected " + expected + ", got " + code);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }
}
