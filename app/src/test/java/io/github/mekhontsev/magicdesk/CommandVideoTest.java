package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class CommandVideoTest {
    @Test public void changingDefaultsDoesNotRevokePreviouslyCapturedAdmission() throws Exception {
        String owner = "AutomationCommandRuntime";
        RuntimeSourceFixture.verify(RuntimeSourceFixture.nestedClass(owner, "PreparedCommands")
                + RuntimeSourceFixture.methods(owner, "prepare", "prepareLocal", "prepareShell") + """
            interface IBinder { }
            static class RemoteException extends Exception { }
            static class IShellCommandService implements IBinder {
                boolean fail;
                String advertised;
                IBinder asBinder() { return this; }
                int uid() { return 2000; }
                void openUnixEndpoint(String n, int u, int t, boolean packets, Object sink) { }
                void configureCommandEnvironment(String channel, String apk, String name) throws RemoteException {
                    if (fail) throw new RemoteException();
                    advertised = name;
                }
            }
            static class VideoProvider {
                interface Factory { void open(String n, int u, int t, Object sink); }
                static int created, closed;
                final String name = "provider-" + ++created;
                String name() { return name; }
                static VideoProvider local() { return new VideoProvider(); }
                static VideoProvider open(int uid, Factory factory) { return new VideoProvider(); }
                void close() { ++closed; }
            }
            static class VideoDecoding {
                static boolean on;
                static boolean enabled(Fixture context) { return on; }
            }
            static class CommandShellEnvironment {
                static String advertised;
                static void configureLocal(Fixture c, String channel, String name) { advertised = name; }
            }
            PreparedCommands mLocal, mShell;
            boolean mClosed;
            Fixture mContext = this;
            String sourceDir = "apk";
            Fixture getApplicationInfo() { return this; }
            String endpoint() { return "command"; }
            public static void verify() throws Exception {
                var runtime = new Fixture();
                var shell = new IShellCommandService();
                runtime.prepareShell(shell);
                runtime.prepareLocal();
                check(VideoProvider.created == 0, "disabled at startup");
                VideoDecoding.on = true;
                runtime.prepareLocal();
                runtime.prepareShell(shell);
                var app = CommandShellEnvironment.advertised;
                var remote = shell.advertised;
                check(app != null && remote != null && !app.equals(remote), "executor identity");
                VideoDecoding.on = false;
                runtime.prepareShell(shell);
                runtime.prepareLocal();
                check(shell.advertised == null && CommandShellEnvironment.advertised == null, "still offered");
                VideoDecoding.on = true;
                runtime.prepareLocal();
                runtime.prepareShell(shell);
                check(app.equals(CommandShellEnvironment.advertised) && remote.equals(shell.advertised)
                        && VideoProvider.closed == 0, "existing consoles lost admission");
                var next = new IShellCommandService();
                next.fail = true;
                try { runtime.prepareShell(next); throw new AssertionError("ignored configuration failure"); }
                catch (IOException expected) { }
                check(VideoProvider.closed == 1 && runtime.mShell.owner() == shell, "failed handoff");
                next.fail = false;
                runtime.prepareShell(next);
                check(!remote.equals(next.advertised) && VideoProvider.closed == 2, "stale service");
            }
            """);
    }
}
