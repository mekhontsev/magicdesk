package io.github.mekhontsev.magicdesk;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

public final class ShellFrameworkInitializationTest {
    @Test public void unavailableLauncherDoesNotStartAnotherBackend() throws Exception {
        verify("""
                launcher.available = false;
                connection.connect();
                check(launcher.connections.isEmpty(), "unavailable launcher attempted a bind");
                launcher.available = true;
                connection.connect();
                check(launcher.connections.size() == 1, "available launcher was not used");
                """);
    }
    @Test public void settingAndIdentityAreVerifiedBeforePublishing() throws Exception {
        verify("""
                connection.connect();
                check(connection.connectedService() == null, "unverified service published");
                launcher.deliver(0, service);
                check(connection.connectedService() == service, "binding not published");
                check(service.toggle == 1 && service.error.isEmpty(), "wrong setting snapshot");
                check(service.geometry, "window geometry setting was not propagated");
                check(connection.scalePolicy() == PlatformWindowingDriver.ScalePolicy.REFLOW,
                        "geometry detection ignored the command process");
                check(reads == 1 && callbacks == 1, "repeated initialization");
                check(connection.snapshot(launcher.inspect()).uid == 2000, "wrong observed UID");
                check(service.uidReads == 1, "published identity was not taken from the verified handshake");
                connection.clear();
                check(connection.scalePolicy() == PlatformWindowingDriver.ScalePolicy.NONE,
                        "stale geometry after disconnect");
                """);
    }

    @Test public void capturedExecutorOnlyAcquiresABinderVerifiedForItsUid() throws Exception {
        verify("""
                connection.connect();
                launcher.deliver(0, service);
                var original = connection.requireConnectedUid(2000);
                connection.clear();
                try { connection.requireConnectedUid(2000); throw new AssertionError("disconnected service returned"); }
                catch (IOException expected) { }
                check(launcher.connections.size() == 1, "reading captured identity started a bind");
                connection.connect();
                var replacement = new IShellCommandService();
                replacement.identity = 0;
                launcher.deliver(1, replacement);
                try { connection.requireConnectedUid(2000); throw new AssertionError("different UID accepted"); }
                catch (IOException expected) { }
                check(original == service && connection.requireConnectedUid(0) == replacement, "wrong binder retained");
                check(service.uidReads == 1 && replacement.uidReads == 1, "extra Binder UID round trip");
                """);
    }

    @Test public void unknownSettingDoesNotDisableIndependentServices() throws Exception {
        verify("""
                rejectSetting = true;
                connection.connect();
                launcher.deliver(0, service);
                check(connection.connectedService() == service, "Settings failure disabled service");
                check(service.error.contains("settings denied"), "missing unknown reason");
                """);
    }

    @Test public void initializationFailureIsTerminalUntilExplicitRetry() throws Exception {
        verify("""
                rejectService = true;
                connection.connect();
                launcher.deliver(0, service);
                connection.connect();
                check(connection.connectedService() == null, "published uninitialized binding");
                check(launcher.connections.size() == 1 && launcher.closed == 1, "automatic failure loop");
                check(callbacks == 1, "failure not announced");
                connection.clear();
                connection.connect();
                check(launcher.connections.size() == 2, "explicit retry prevented");
                """);
    }

    @Test public void cancelledCallbacksCannotReplaceCurrentBinding() throws Exception {
        verify("""
                connection.connect();
                connection.clear();
                connection.connect();
                launcher.deliver(0, service);
                check(connection.connectedService() == null && reads == 0, "stale callback initialized service");
                launcher.deliver(1, service);
                launcher.connections.get(0).onServiceDisconnected(new ComponentName());
                check(connection.connectedService() == service, "stale disconnect cleared current service");
                check(launcher.closed == 1, "cancel did not release old binding");
                """);
    }

    @Test public void forcedShellRejectsRootService() throws Exception {
        verify("""
                forceShell = true;
                service.identity = 0;
                connection.connect();
                launcher.deliver(0, service);
                check(connection.connectedService() == null, "root accepted under forced shell policy");
                check(reads == 0, "framework initialized before identity validation");
                check(connection.snapshot(launcher.inspect()).uid == -1, "unverified UID reported");
                """);
    }

    @Test public void lateTransportErrorCannotTearDownNewOrPendingService() throws Exception {
        verify("""
                connection.connect();
                launcher.deliver(0, service);
                service.alive = false;
                handleServiceFailure(new RemoteException());
                check(launcher.closed == 1 && launcher.connections.size() == 2, "dead service not replaced");
                handleServiceFailure(new RemoteException());
                check(launcher.closed == 1 && launcher.connections.size() == 2, "pending bind cancelled");
                var fresh = new IShellCommandService();
                launcher.deliver(1, fresh);
                handleServiceFailure(new RemoteException());
                check(connection.connectedService() == fresh && launcher.closed == 1, "live service replaced");
                launcher.connections.get(1).onBindingDied(null);
                handleServiceFailure(new RemoteException());
                check(launcher.connections.size() == 3, "notification before RPC error prevented recovery");
                launcher.connections.get(2).onNullBinding(null);
                handleServiceFailure(new RemoteException());
                check(launcher.connections.size() == 3, "rejected bind was retried by stale RPC");
                """);
    }

    @Test public void terminalBindingsReleaseOwnershipAndIgnoreLateDelivery() throws Exception {
        verify("""
                for (boolean died : new boolean[] {false, true}) {
                    connection.connect();
                    int index = launcher.connections.size() - 1;
                    var attempt = launcher.connections.get(index);
                    if (died) attempt.onBindingDied(null); else attempt.onNullBinding(null);
                    launcher.deliver(index, service);
                    check(connection.connectedService() == null && !connection.isConnecting(), "revived");
                    check(launcher.closed == index + 1 && callbacks == index + 1, "incorrect release count");
                    check(connection.snapshot(launcher.inspect()).error.contains(died ? "died" : "rejected"),
                            "missing binding failure");
                    connection.clear();
                }
                """);
    }

    @Test public void staleApkBinderIsRejected() throws Exception {
        verify("""
                service.build = "old";
                connection.connect();
                launcher.deliver(0, service);
                check(connection.connectedService() == null && reads == 0, "old service accepted");
                """);
    }

    private static void verify(String scenario) throws Exception {
        final String source = Files.readString(Path.of(RuntimeSourceFixture.MAIN + "ShellServiceConnection.java"));
        RuntimeSourceFixture.verify("""
                static final Object appContext = new Object();
                static boolean rejectSetting, rejectService, forceShell;
                static int reads, callbacks;
                static class RemoteException extends Exception {}
                static class ComponentName {}
                interface IBinder { boolean pingBinder(); boolean isBinderAlive(); }
                interface ServiceConnection {
                    void onServiceConnected(ComponentName name, IBinder binder);
                    void onServiceDisconnected(ComponentName name);
                    default void onNullBinding(ComponentName name) {}
                    default void onBindingDied(ComponentName name) {}
                }
                static class Looper {
                    static final Looper main = new Looper();
                    static Looper myLooper() { return main; }
                    static Looper getMainLooper() { return main; }
                }
                static class SystemClock { static long uptimeMillis() { return 1; } }
                static class EventDrivenWaits {
                    enum Reason { SERVICE_BINDING }
                    static void await(Object lock, Reason reason, long timeout) throws InterruptedException {
                        throw new AssertionError("unexpected wait");
                    }
                }
                interface PlatformWindowingDriver { enum ScalePolicy { NONE, RETAIN, REFLOW } }
                static class IShellCommandService implements IBinder {
                    String build = "build";
                    int identity = 2000, toggle, uidReads;
                    boolean geometry, alive = true;
                    String error;
                    String sourceId() { return build; }
                    int uid() { uidReads++; return identity; }
                    public boolean pingBinder() { return true; }
                    public boolean isBinderAlive() { return alive; }
                    IBinder asBinder() { return this; }
                    String initializeFramework(int value, String failure, boolean windowGeometry) throws RemoteException {
                        check(connection.connectedService() == null, "binding published before initialization");
                        if (rejectService) throw new RemoteException();
                        toggle = value; error = failure; geometry = windowGeometry;
                        return "REFLOW";
                    }
                    static class Stub {
                        static IShellCommandService asInterface(IBinder binder) {
                            return (IShellCommandService) binder;
                        }
                    }
                }
                static class MagicDeskApplication {
                    static Object applicationContext() { return appContext; }
                }
                static class FrameworkWindowGeometry { static boolean enabled() { return true; } }
                static class FrameworkWindowingCompat {
                    static int readDesktopToggle(Object context) {
                        check(context == appContext, "Settings not read in app context");
                        reads++;
                        if (rejectSetting) throw new SecurityException("settings denied");
                        return 1;
                    }
                }
                static class RuntimeLimits {
                    static RuntimeLimits active() { return new RuntimeLimits(); }
                    void verifyServiceUid(int uid) {
                        if ((uid != 0 && uid != 2000) || (forceShell && uid != 2000))
                            throw new SecurityException("unexpected UID");
                    }
                }
                static class ShellAccess {
                    static String usefulMessage(Throwable error) { return String.valueOf(error.getMessage()); }
                    static class Snapshot {
                        final int backend, uid, version;
                        final boolean installed, running, permissionGranted;
                        final String error;
                        Snapshot(int b, boolean i, boolean r, boolean p, int u, int v, String e) {
                            backend=b; installed=i; running=r; permissionGranted=p; uid=u; version=v; error=e;
                        }
                    }
                }
                static class ShellServiceLauncher {
                    enum Service { COMMAND }
                    interface Binding { void close(boolean terminate); }
                    final List<ServiceConnection> connections = new ArrayList<>();
                    int closed;
                    boolean available = true;
                    static ShellServiceLauncher current() { return launcher; }
                    boolean canBind() { return available; }
                    long bindTimeoutMillis() { return 10000; }
                    Binding bind(Service service, String tag, ServiceConnection callback) {
                        connections.add(callback);
                        return terminate -> { check(terminate, "command binding detached"); closed++; };
                    }
                    ShellAccess.Snapshot inspect() { return new ShellAccess.Snapshot(0,true,true,true,0,13,""); }
                    void deliver(int index, IBinder service) {
                        connections.get(index).onServiceConnected(new ComponentName(), service);
                    }
                }
                static class BuildConfig { static final String SOURCE_ID = "build"; }
                static class Log { static void w(String tag, String message, Throwable error) {} }
                static final ShellServiceLauncher launcher = new ShellServiceLauncher();
                static final ShellServiceConnection connection = new ShellServiceConnection(() -> callbacks++);
                static final IShellCommandService service = new IShellCommandService();
                static final ShellServiceConnection SERVICE_CONNECTION = connection;
                static void clearService() { connection.clear(); }
                static void refresh() { connection.connect(); }
                static boolean isServiceTransportFailure(Throwable error) { return error instanceof RemoteException; }
                """
                + RuntimeSourceFixture.methods("ShellAccess", "handleServiceFailure")
                + source.substring(source.indexOf("final class ShellServiceConnection"))
                        .replaceFirst("final class ShellServiceConnection", "static final class ShellServiceConnection")
                + "public static void verify() throws Exception { " + scenario + " }");
    }
}
