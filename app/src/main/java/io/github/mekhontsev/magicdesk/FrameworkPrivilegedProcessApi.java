package io.github.mekhontsev.magicdesk;

import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.AttributionSource;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.UserHandle;

/** App context for an app_process, without starting the APK's application/runtime. */
final class FrameworkPrivilegedProcessApi {
    private FrameworkPrivilegedProcessApi() { }

    static Bundle attachService(int userId, String token, Bundle request) throws ReflectiveOperationException {
        final String authority = ShellServiceProvider.AUTHORITY;
        return callExternalProvider(authority, userId, "attach", token, request);
    }

    /**
     * Writes a Settings.System value from this app_process. Its ContentResolver cannot acquire
     * the settings provider because Android has no application record for the process; this
     * uses the same external provider acquisition and PUT call as the {@code settings} command.
     */
    static void putSystemSetting(String name, String value) throws ReflectiveOperationException {
        final int userId = FrameworkUserApi.userId(android.os.Process.myUserHandle());
        final Bundle extras = new Bundle();
        extras.putString("value", value);
        extras.putInt("_user", userId);
        callExternalProvider("settings", userId, "PUT_system", name, extras);
    }

    private static Bundle callExternalProvider(String authority, int userId, String method, String argument,
            Bundle extras) throws ReflectiveOperationException {
        final Class<?> managerApi = Class.forName("android.app.IActivityManager");
        final Object manager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        final Binder reference = new Binder();
        // An app_process has no AMS application record. Use the same acquisition boundary as cmd content.
        final Object holder = managerApi.getMethod("getContentProviderExternal", String.class,
                int.class, IBinder.class, String.class).invoke(manager, authority, userId, reference, "MagicDesk service");
        if (holder == null) throw new IllegalStateException(authority + " provider unavailable");
        try {
            final Object provider = holder.getClass().getField("provider").get(holder);
            final AttributionSource caller = new AttributionSource.Builder(android.os.Process.myUid())
                    .setPackageName(android.os.Process.myUid() == 2000 ? "com.android.shell" : "root").build();
            return (Bundle) Class.forName("android.content.IContentProvider")
                    .getMethod("call", AttributionSource.class, String.class, String.class, String.class, Bundle.class)
                    .invoke(provider, caller, authority, method, argument, extras);
        } finally {
            managerApi.getMethod("removeContentProviderExternalAsUser", String.class, IBinder.class, int.class)
                    .invoke(manager, authority, reference, userId);
        }
    }

    static Context createContext(int userId) throws ReflectiveOperationException {
        return createContext(userId, BuildConfig.APPLICATION_ID);
    }

    static Context createShellContext(int userId) throws ReflectiveOperationException {
        return createContext(userId, "com.android.shell");
    }

    /**
     * The shell package's application context inside this already-initialized process. A package
     * context would keep this process's op package, which Android's package-ownership checks
     * (Wi-Fi, telephony, Bluetooth attribution) reject for UID 2000; an application context
     * declares com.android.shell as both package and op package.
     */
    static Context shellApplicationContext(Context processContext)
            throws ReflectiveOperationException, android.content.pm.PackageManager.NameNotFoundException {
        final Context packageContext = processContext.createPackageContext("com.android.shell",
                Context.CONTEXT_IGNORE_SECURITY);
        final var packageInfo = packageContext.getClass().getDeclaredField("mPackageInfo");
        packageInfo.setAccessible(true);
        final Object loadedApk = packageInfo.get(packageContext);
        final Class<?> threadClass = Class.forName("android.app.ActivityThread");
        final Object thread = threadClass.getMethod("currentActivityThread").invoke(null);
        if (thread == null) throw new IllegalStateException("process has no ActivityThread");
        final var create = Class.forName("android.app.ContextImpl").getDeclaredMethod("createAppContext",
                threadClass, loadedApk.getClass());
        create.setAccessible(true);
        return (Context) create.invoke(null, thread, loadedApk);
    }

    private static boolean sMainlineModules;

    /**
     * Registers the service managers that mainline framework modules (Bluetooth, telephony,
     * media, statsd) need. Android does this while binding an application; an app_process has
     * to do it once before using those clients.
     */
    static synchronized void initializeMainlineModules() throws ReflectiveOperationException {
        if (sMainlineModules) return;
        try {
            Class.forName("android.app.ActivityThread").getMethod("initializeMainlineModules").invoke(null);
        } catch (java.lang.reflect.InvocationTargetException error) {
            // Another owner in this process already registered them.
            if (!(error.getCause() instanceof IllegalStateException)) throw error;
        }
        sMainlineModules = true;
    }

    private static Context createContext(int userId, String packageName) throws ReflectiveOperationException {
        if (userId < 0) throw new IllegalArgumentException("invalid Android user");
        final Class<?> threadClass = Class.forName("android.app.ActivityThread");
        final Object thread = threadClass.getMethod("systemMain").invoke(null);
        final Context system = (Context) threadClass.getMethod("getSystemContext").invoke(thread);
        final UserHandle user = (UserHandle) UserHandle.class.getMethod("of", int.class).invoke(null, userId);
        final Context context = (Context) Context.class.getMethod("createPackageContextAsUser",
                String.class, int.class, UserHandle.class).invoke(system, packageName,
                Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY, user);
        final var packageInfo = context.getClass().getDeclaredField("mPackageInfo");
        packageInfo.setAccessible(true);
        final Object loadedApk = packageInfo.get(context);
        final var makeApplication = loadedApk.getClass().getDeclaredMethod("makeApplication", boolean.class, Instrumentation.class);
        makeApplication.setAccessible(true);
        // forceDefaultAppClass avoids MagicDeskApplication.onCreate and its HOME recovery.
        final Application app = (Application) makeApplication.invoke(loadedApk, true, null);
        final var initialApp = threadClass.getDeclaredField("mInitialApplication");
        initialApp.setAccessible(true);
        initialApp.set(thread, app);
        return app;
    }
}
