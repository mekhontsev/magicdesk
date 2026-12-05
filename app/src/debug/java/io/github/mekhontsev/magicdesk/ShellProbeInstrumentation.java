package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

public final class ShellProbeInstrumentation extends Instrumentation {
    private static final long SERVICE_TIMEOUT_MILLIS = 60_000;
    private boolean mProbePhoneScreen;
    private boolean mProbeWaylandFd;
    private boolean mProbeUnixListener;
    private DesktopExecBackend mWaylandBackend;

    @Override
    public void onCreate(final Bundle arguments) {
        super.onCreate(arguments);
        mProbePhoneScreen = arguments != null
                && "true".equals(arguments.getString("phone_screen"));
        mProbeWaylandFd = arguments != null
            && "true".equals(arguments.getString("wayland_fd"));
        mProbeUnixListener = arguments != null
            && "true".equals(arguments.getString("unix_listener"));
        mWaylandBackend = DesktopExecBackend.parse(arguments == null ? "shell" : arguments.getString("wayland_executor", "shell"));
        start();
    }

    @Override
    public void onStart() {
        final Thread thread = new Thread(() -> {
            final Bundle result = new Bundle();
            try {
                if (mProbeUnixListener || mProbePhoneScreen || !mProbeWaylandFd || mWaylandBackend == DesktopExecBackend.SHELL) {
                    ShellAccess.initialize();
                    awaitShellService();
                }
                if (mProbeUnixListener) result.putString("unix_listener_probe", probeUnixListener());
                else if (mProbeWaylandFd) result.putString("wayland_fd_probe", probeWaylandFd());
                else {
                    result.putString("shell_probe", ShellAccess.probeCapabilities());
                }
                if (mProbePhoneScreen) {
                    result.putString(
                            "phone_screen_probe",
                            probePhoneScreen());
                }
                finish(Activity.RESULT_OK, result);
            } catch (IOException | InterruptedException | RuntimeException error) {
                if (error instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                final String message = error.getMessage() == null
                        ? error.getClass().getSimpleName() : error.getMessage();
                result.putString("shell_probe", "probe=failed | " + message);
                finish(Activity.RESULT_CANCELED, result);
            }
        }, "MagicDeskShellProbe");
        thread.setDaemon(true);
        thread.start();
    }

    private static void awaitShellService() throws InterruptedException, IOException {
        final Object lock = new Object();
        final ShellAccess.StateListener listener = snapshot -> {
            synchronized (lock) { lock.notifyAll(); }
        };
        ShellAccess.addStateListener(listener);
        try {
            synchronized (lock) {
                final long deadline = android.os.SystemClock.uptimeMillis() + SERVICE_TIMEOUT_MILLIS;
                while (!ShellAccess.isReady()) {
                    final long remaining = deadline - android.os.SystemClock.uptimeMillis();
                    if (remaining <= 0) throw new IOException(ShellAccess.currentSnapshot().error);
                    EventDrivenWaits.await(lock, EventDrivenWaits.Reason.SERVICE_BINDING, remaining);
                }
            }
        } finally {
            ShellAccess.removeStateListener(listener);
        }
    }

    private String probeUnixListener() throws IOException {
        var execution = new CommandExecution(getTargetContext(), DesktopExecBackend.SHELL);
        if (execution.uid == android.os.Process.myUid()) throw new IOException("Cross-UID listener test required");
        var completed = new java.util.concurrent.CompletableFuture<String>();
        var count = new java.util.concurrent.atomic.AtomicInteger();
        try (var endpoint = new ExecutorSocketEndpoint(execution.uid, 0, execution.endpointFactory(), descriptor -> {
            int i = count.getAndIncrement();
            var peer = descriptor.getFileDescriptor();
            try {
                // EVENT_WAIT: fixture request bytes; the socket receive deadline fails this probe.
                var poll = new android.system.StructPollfd();
                poll.fd = peer;
                poll.events = (short) android.system.OsConstants.POLLIN;
                if (android.system.Os.poll(new android.system.StructPollfd[]{poll}, 10000) != 1)
                    throw new IOException("Client request timeout");
                byte[] data = new byte[1];
                if (android.system.Os.read(peer, data, 0, 1) != 1 || data[0] != 'A' + i)
                    throw new IOException("Incorrect client bytes");
                data[0] = (byte) ('a' + i);
                if (android.system.Os.write(peer, data, 0, 1) != 1) throw new IOException("Incorrect server write");
                android.system.Os.getsockoptTimeval(peer, android.system.OsConstants.SOL_SOCKET,
                        android.system.OsConstants.SO_RCVTIMEO);
                int flags = android.system.Os.fcntlInt(peer, android.system.OsConstants.F_GETFL, 0);
                android.system.Os.fcntlInt(peer, android.system.OsConstants.F_SETFL,
                        flags | android.system.OsConstants.O_NONBLOCK);
            } catch (android.system.ErrnoException error) { throw new IOException(error); }
        }, completed::completeExceptionally)) {
            String command = "env -u LD_PRELOAD -u LD_LIBRARY_PATH CLASSPATH="
                    + ShellCommandLine.quote(getTargetContext().getApplicationInfo().sourceDir)
                    + " /system/bin/app_process -Xnoimage-dex2oat / " + ShellCommandLine.quote(ListenerPeer.class.getName())
                    + " " + endpoint.name + " " + execution.uid;
            try (var process = execution.start(command, "", "Unix listener probe", null, (code, output, error) -> {
                if (error != null) completed.completeExceptionally(error);
                else if (code != 0) completed.completeExceptionally(new IOException("Client exit " + code + ": " + output));
                else completed.complete(output);
            })) {
                // EVENT_WAIT: exact client process completion; timeout cancels this probe's process.
                completed.get(15, TimeUnit.SECONDS);
                if (count.get() != 2) throw new IOException("Expected two independent connections");
            } catch (java.util.concurrent.ExecutionException
                    | java.util.concurrent.TimeoutException | InterruptedException error) {
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new IOException("Unix listener transfer failed: " + error, error);
            }
        }
        return "passed | appUid=" + android.os.Process.myUid() + " | executorUid=" + execution.uid;
    }

    public static final class ListenerPeer {
        public static void main(String[] arguments) throws IOException {
            if (android.os.Process.myUid() != Integer.parseInt(arguments[1])) throw new IOException("Wrong executor UID");
            for (int i = 0; i < 2; i++) {
                try (var socket = new android.net.LocalSocket()) {
                    socket.connect(new android.net.LocalSocketAddress(arguments[0]));
                    socket.setSoTimeout(10000);
                    socket.getOutputStream().write('A' + i);
                    if (socket.getInputStream().read() != 'a' + i) throw new IOException("Incorrect server bytes");
                }
            }
        }
    }

    private String probeWaylandFd() throws IOException, InterruptedException {
        final CommandExecution execution = new CommandExecution(getTargetContext(), mWaylandBackend);
        if (execution.uid == android.os.Process.myUid()) throw new IOException("Cross-UID test requires distinct UIDs");
        final var pair = android.os.ParcelFileDescriptor.createSocketPair();
        final var completed = new java.util.concurrent.CompletableFuture<Void>();
        try (var input = pair[0];
             var launch = new io.github.mekhontsev.magicdesk.wayland.WaylandClientLaunch(getTargetContext(), pair[1], execution.uid)) {
            final String helper = getTargetContext().getApplicationInfo().nativeLibraryDir
                    + "/libmagicdesk_wayland_client.so";
            final String command = "env -u LD_PRELOAD -u LD_LIBRARY_PATH CLASSPATH="
                    + ShellCommandLine.quote(getTargetContext().getApplicationInfo().sourceDir) + " "
                    + String.join(" ", launch.arguments(execution.termux == null ? "com.android.shell" : execution.termux.packageName,
                            helper, "/system/bin/app_process", "-Xnoimage-dex2oat", "/", FdSink.class.getName(),
                            Integer.toString(execution.uid)).stream().map(ShellCommandLine::quote).toList());
            try (var client = execution.start(command, "", "Wayland FD cross-UID probe", null,
                    (exitCode, output, error) -> {
                        if (error != null) completed.completeExceptionally(error);
                        else if (exitCode != 0) completed.completeExceptionally(
                                new IOException("Client exit " + exitCode + ": " + output));
                        else completed.complete(null);
                    })) {
                // EVENT_WAIT: successful client exit and FD handoff; timeout fails this probe.
                completed.get(15, TimeUnit.SECONDS);
                launch.transferred().toCompletableFuture().get(15, TimeUnit.SECONDS);
                if (pair[1].getFileDescriptor().valid()) throw new IOException("Completion preceded FD cleanup");
                verifyClosedPeer(input.getFileDescriptor());
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) {
                throw new IOException("Cross-UID FD transfer failed: " + error, error);
            }
        } finally { pair[1].close(); }
        return "passed | appUid=" + android.os.Process.myUid() + " | clientUid=" + execution.uid;
    }

    static void verifyClosedPeer(java.io.FileDescriptor fd) throws IOException {
        // After client exit there must be one byte followed immediately by EOF. A live writer is a failure.
        try {
            int flags = android.system.Os.fcntlInt(fd, android.system.OsConstants.F_GETFL, 0);
            android.system.Os.fcntlInt(fd, android.system.OsConstants.F_SETFL, flags | android.system.OsConstants.O_NONBLOCK);
            byte[] data = new byte[2];
            if (android.system.Os.read(fd, data, 0, 2) != 1 || data[0] != 'W'
                    || android.system.Os.read(fd, data, 0, 1) != 0)
                throw new IOException("Incorrect client bytes or retained FD");
        } catch (android.system.ErrnoException error) { throw new IOException("Client FD did not reach EOF", error); }
    }

    public static final class FdSink {
        public static void main(String[] arguments) throws IOException {
            if (arguments.length != 1 || android.os.Process.myUid() != Integer.parseInt(arguments[0]))
                throw new SecurityException("Unexpected client identity after exec");
            int descriptor = Integer.parseInt(System.getenv("WAYLAND_SOCKET"));
            try (var output = new android.os.ParcelFileDescriptor.AutoCloseOutputStream(
                    android.os.ParcelFileDescriptor.adoptFd(descriptor))) {
                output.write('W');
            }
        }
    }

    private static String probePhoneScreen()
            throws IOException, InterruptedException {
        final int serviceUid = ShellAccess.connectAndGetUid();
        if (serviceUid != ShellAccess.SHELL_UID) {
            throw new IOException(
                    "The service must run as shell UID 2000; found UID "
                            + serviceUid);
        }

        final String restore = DisplayPowerCommands.resolveSupportedRestoreOperation(
                operation -> ShellAccess.executeCommand("/system/bin/cmd display " + operation).completeOutput());
        if (restore == null || ShellAccess.executeCommand("/system/bin/cmd display " + restore + " 0").exitCode != 0) {
            throw new IOException("phone-screen safe probe failed");
        }
        return "granted | uid=" + serviceUid;
    }
}
