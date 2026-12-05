package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class AppUpdateWorkerConnectionTest {
    @Test public void onlyLosingTheSubmissionReplyLeavesTheInstallIndeterminate() throws Exception {
        RuntimeSourceFixture.verify("""
                static class ComponentName {}
                interface IBinder {}
                interface ServiceConnection {
                    void onServiceConnected(ComponentName name, IBinder binder);
                    void onServiceDisconnected(ComponentName name);
                    void onNullBinding(ComponentName name);
                    void onBindingDied(ComponentName name);
                }
                enum Outcome { ACCEPT, DISCONNECT, NULL_BINDING, DEAD_BINDING, NULL_BINDER,
                    IDENTITY_LOST, DISCONNECT_DURING_IDENTITY, STALE_BUILD, REJECT, LOST_REPLY, TIMEOUT }
                static Outcome outcome;
                static int submissions, closes, waits;
                static boolean terminated;
                static final String build = "current";
                static class BuildConfig { static final String SOURCE_ID = build; }
                static class Looper {
                    static Looper myLooper() { return null; }
                    static Looper getMainLooper() { return new Looper(); }
                }
                static class ParcelFileDescriptor {}
                static class RemoteException extends Exception {}
                static class SystemClock { static long now; static long uptimeMillis() { return now; } }
                static class RuntimeLimits {
                    static RuntimeLimits active() { return new RuntimeLimits(); }
                    void verifyServiceUid(int uid) { check(uid == 2000, "identity"); }
                }
                static class EventDrivenWaits {
                    enum Reason { APP_UPDATE_HANDOFF }
                    static void await(Object lock, Reason reason, long remaining) throws InterruptedException {
                        waits++;
                        check(outcome == Outcome.TIMEOUT && waits == 1, "wait for known terminal result");
                        SystemClock.now += remaining;
                    }
                }
                static class AppUpdatePowerState { Object toBundle() { return this; } }
                static class ShellAccess { static String usefulMessage(Throwable e) { return e.toString(); } }
                static class IAppUpdateWorker implements IBinder {
                    static class Stub {
                        static IAppUpdateWorker asInterface(IBinder binder) { return (IAppUpdateWorker) binder; }
                    }
                    String sourceId() throws RemoteException {
                        if (outcome == Outcome.IDENTITY_LOST) throw new RemoteException();
                        return outcome == Outcome.STALE_BUILD ? "old" : build;
                    }
                    int uid() {
                        if (outcome == Outcome.DISCONNECT_DURING_IDENTITY) callback.onServiceDisconnected(null);
                        return 2000;
                    }
                    void begin(int id, int user, String update, ParcelFileDescriptor fd, Object power)
                            throws RemoteException {
                        submissions++;
                        if (outcome == Outcome.LOST_REPLY) throw new RemoteException();
                        if (outcome == Outcome.REJECT) throw new IllegalStateException("rejected");
                    }
                }
                static ServiceConnection callback;
                static class ShellServiceLauncher {
                    enum Service { UPDATE }
                    interface Binding { void close(boolean terminate); }
                    static ShellServiceLauncher current() { return new ShellServiceLauncher(); }
                    long bindTimeoutMillis() { return 1000; }
                    Binding bind(Service service, String tag, ServiceConnection connection) {
                        callback = connection;
                        var worker = new IAppUpdateWorker();
                        if (outcome != Outcome.TIMEOUT) {
                            if (outcome == Outcome.DISCONNECT) {
                                connection.onServiceConnected(null, worker);
                                connection.onServiceDisconnected(null);
                            } else if (outcome == Outcome.NULL_BINDING) connection.onNullBinding(null);
                            else if (outcome == Outcome.DEAD_BINDING) connection.onBindingDied(null);
                            else if (outcome == Outcome.NULL_BINDER) connection.onServiceConnected(null, null);
                            connection.onServiceConnected(null, worker);
                        }
                        return terminate -> { closes++; terminated = terminate; };
                    }
                }
                """ + "static " + RuntimeSourceFixture.nestedClass("OneShotServiceBinding", "OneShotServiceBinding")
                + "static " + RuntimeSourceFixture.nestedClass("AppUpdateWorkerConnection", "AppUpdateWorkerConnection")
                        .replace("android.os.RemoteException", "RemoteException") + """
                public static void verify() throws Exception {
                    for (Outcome expected : Outcome.values()) {
                        outcome = expected;
                        submissions = closes = waits = 0;
                        try {
                            AppUpdateWorkerConnection.begin(1, 0, "id", new ParcelFileDescriptor(), new AppUpdatePowerState());
                            check(expected == Outcome.ACCEPT, "unexpected success: " + expected);
                        } catch (AppUpdateWorkerConnection.HandoffException e) {
                            check(expected != Outcome.ACCEPT && e.mayHaveStarted == (expected == Outcome.LOST_REPLY),
                                    "wrong submission state: " + expected);
                        }
                        boolean attempted = expected == Outcome.ACCEPT || expected == Outcome.REJECT
                                || expected == Outcome.LOST_REPLY;
                        check(submissions == (attempted ? 1 : 0), "stale or duplicate submission: " + expected);
                        check(closes == 1 && terminated == (expected != Outcome.ACCEPT && expected != Outcome.LOST_REPLY),
                                "incorrect binding ownership: " + expected);
                        check(waits == (expected == Outcome.TIMEOUT ? 1 : 0), "unexpected wait: " + expected);
                    }
                }
                """);
    }
}
