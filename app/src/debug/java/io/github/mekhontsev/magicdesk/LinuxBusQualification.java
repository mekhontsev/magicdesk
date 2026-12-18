package io.github.mekhontsev.magicdesk;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.JSONObject;

/** Standalone app_process check of the public admission, subscription and event lifecycle. */
final class LinuxBusQualification {
    private static final String RULE = "type='signal',member='Changed'";
    private static final int LIMIT_MS = 2000;

    public static void main(String[] args) throws Exception {
        boolean stalled = args.length == 0 || !args[0].equals("--cursor-only");
        boolean cursor = args.length == 0 || !args[0].equals("--admission-only");
        var receiver = new AtomicReference<IUnixConnectionReceiver>();
        try (var launch = new LinuxAutomationLaunch(Process.myUid(), (name, uid, timeout, accepted) -> {
            receiver.set(accepted);
            return new IUnixEndpoint.Stub() {
                public String filesystemPath() { return ""; }
                public void acknowledge(long serial) { }
                public void close() { }
            };
        }, "display", "qualification")) {
            var config = new Bundle();
            launch.describe(config);
            byte[] token = config.getString("automationToken").getBytes(StandardCharsets.US_ASCII);
            var half = ParcelFileDescriptor.createSocketPair();
            try (var halfServer = half[0]; var halfPeer = half[1]) {
                if (stalled) {
                    new FileOutputStream(halfPeer.getFileDescriptor()).write(token, 0, 1);
                    var probe = new FileInputStream(halfServer.getFileDescriptor());
                    require(probe.available() == 1, "partial admission byte not queued");
                    receiver.get().accepted(1, ParcelFileDescriptor.dup(halfServer.getFileDescriptor()));
                    require(BoundedStateAwaiter.awaitIo(BoundedStateAwaiter.Reason.RUNTIME_READY, LIMIT_MS, 5,
                            probe::available, bytes -> bytes == 0) == 0, "admission worker did not start");
                }
                var pair = ParcelFileDescriptor.createSocketPair();
                try (var peer = new ExecutorSocketChannel(pair[1]); var dbus = new DbusAutomation()) {
                    receiver.get().accepted(2, pair[0]);
                    peer.readTimeout(LIMIT_MS);
                    var in = new DataInputStream(peer.input);
                    var out = new DataOutputStream(peer.output);
                    out.write(token);
                    require(in.readUnsignedByte() == 0, "second client was not admitted");
                    frame(out, 0, 3, "", "0", "1", "/tmp", "/bin/sh", "helper", ":1", "wayland", "bus");
                    String id = BoundedStateAwaiter.awaitIo(BoundedStateAwaiter.Reason.RUNTIME_READY, LIMIT_MS, 5, () -> {
                        try { var list = LinuxAutomationLaunch.targets();
                            return list.length() == 1 ? list.getJSONObject(0).getString("sessionId") : ""; }
                        catch (org.json.JSONException e) { throw new IOException(e); }
                    }, value -> !value.isEmpty());
                    require(!id.isEmpty(), "ready target not published");
                    if (cursor) {
                        FutureTask<Void> agent = background(() -> {
                            int add = match(in, 2);
                            frame(out, 0, 2, "Changed");
                            frame(out, add, 0, "");
                            frame(out, match(in, 3), 0, "");
                            return null;
                        });
                        var request = new JSONObject().put("sessionId", id).put("rule", RULE);
                        var subscription = dbus.execute("dbus.subscribe", request);
                        long after = subscription.getLong("sequence");
                        var events = dbus.execute("dbus.events", request.put("after", after).put("wait", false));
                        dbus.execute("dbus.release", request.put("subscriptionId", subscription.getString("subscriptionId")));
                        agent.get(LIMIT_MS, TimeUnit.MILLISECONDS);
                        require(after == 0 && events.getJSONArray("events").length() == 1
                                && events.getJSONArray("events").getJSONObject(0).getString("member").equals("Changed"),
                                "signal before AddMatch reply skipped; cursor=" + after);
                    }
                    if (args.length == 0) {
                        var target = LinuxAutomationLaunch.target(id);
                        checkWaitRelease(target.bus());
                        checkConsole(target, receiver, in, out);
                    }
                    launch.close();
                    require(LinuxAutomationLaunch.targets().length() == 0, "retired target still visible");
                }
            }
        }
        System.out.println("PASS guest bus admission and observation " + java.util.Arrays.toString(args));
    }

    private static void checkConsole(LinuxAutomationLaunch.Target target, AtomicReference<IUnixConnectionReceiver> receiver,
            DataInputStream agent, DataOutputStream replies) throws Exception {
        var pending = background(() -> new LinuxCommandStream(target));
        int size = agent.readInt();
        require(size > 32 && size < 4096, "invalid relay launch size");
        byte[] request = new byte[size];
        agent.readFully(request);
        var in = new DataInputStream(new ByteArrayInputStream(request));
        int id = in.readInt();
        require(in.readInt() == 6 && in.readInt() == 0 && in.readInt() > 0 && in.readInt() == 5,
                "expected one relay spawn");
        String[] argv = new String[5];
        for (int i = 0; i < argv.length; i++) {
            int length = in.readInt();
            require(length >= 0 && length <= in.available(), "invalid relay argument");
            argv[i] = new String(ByteStreams.readUpTo(in, length), StandardCharsets.UTF_8);
        }
        require("--pipe-unix".equals(argv[1]) && argv[3].length() == 64, "wrong relay command");
        frame(replies, id, 0, "");
        IUnixConnectionReceiver endpoint = receiver.get();
        var partial = ParcelFileDescriptor.createSocketPair();
        var invalid = ParcelFileDescriptor.createSocketPair();
        var valid = ParcelFileDescriptor.createSocketPair();
        try (var held = new ExecutorSocketChannel(partial[1]); var wrong = new ExecutorSocketChannel(invalid[1]);
                var peer = new ExecutorSocketChannel(valid[1]);
                var partialFd = partial[0]; var invalidFd = invalid[0]; var validFd = valid[0]) {
            var bad = new DataOutputStream(wrong.output);
            bad.writeByte(17); bad.writeInt(64); bad.write(new byte[64]); bad.flush();
            endpoint.accepted(1, ParcelFileDescriptor.dup(invalidFd.getFileDescriptor()));
            invalidFd.close();
            wrong.readTimeout(LIMIT_MS);
            require(wrong.input.read() == -1, "nonmatching command client was not released");
            held.output.write(17);
            endpoint.accepted(2, ParcelFileDescriptor.dup(partialFd.getFileDescriptor()));
            var hello = new DataOutputStream(peer.output);
            hello.writeByte(17); hello.writeInt(64); hello.write(argv[3].getBytes(StandardCharsets.US_ASCII));
            hello.writeByte('R'); hello.flush();
            endpoint.accepted(3, ParcelFileDescriptor.dup(validFd.getFileDescriptor()));
            validFd.close();
            try (var stream = pending.get(LIMIT_MS, TimeUnit.MILLISECONDS)) {
                require(stream.inputStream().read() == 'R', "command output lost at admission");
                stream.writeLine("echo");
                peer.readTimeout(LIMIT_MS);
                byte[] line = new byte[5];
                new DataInputStream(peer.input).readFully(line);
                require(java.util.Arrays.equals(line, "echo\n".getBytes(StandardCharsets.UTF_8)), "command input lost");
            }
            require(peer.input.read() == -1, "retained selected command channel after close");
        }
    }

    private static void checkWaitRelease(LinuxBusConnection bus) throws Exception {
        long current = bus.generation();
        require(!bus.awaitChange(current, SystemClock.uptimeMillis(), null), "expiry reported as an event");
        var waiting = new CountDownLatch(1);
        var released = new AtomicBoolean();
        var result = background(() -> {
            try { bus.awaitChange(current, SystemClock.uptimeMillis() + 10000, () -> {
                waiting.countDown(); return released.get();
            }); return false; }
            catch (IOException e) { return e.getMessage().equals("UI observation released"); }
        });
        require(waiting.await(LIMIT_MS, TimeUnit.MILLISECONDS), "event waiter not admitted");
        released.set(true);
        bus.wakeWaiters();
        require(result.get(LIMIT_MS, TimeUnit.MILLISECONDS), "release did not interrupt event wait");
    }

    private static <T> FutureTask<T> background(Callable<T> action) {
        var task = new FutureTask<>(action);
        var thread = new Thread(task, "qualification peer");
        thread.setDaemon(true); thread.start(); return task;
    }

    private static int match(DataInputStream in, int expected) throws IOException {
        int size = in.readInt();
        require(size == 20 + RULE.length(), "unexpected match frame size");
        int id = in.readInt();
        require(in.readInt() == expected && in.readInt() == 0 && in.readInt() > 0
                && in.readInt() == RULE.length(), "wrong match command");
        byte[] rule = new byte[RULE.length()]; in.readFully(rule);
        require(new String(rule, StandardCharsets.US_ASCII).equals(RULE), "wrong match rule");
        return id;
    }

    private static void frame(DataOutputStream peer, int id, int kind, String member, String... values) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var frame = new DataOutputStream(bytes);
        frame.writeInt(id); frame.writeInt(kind); frame.writeInt(0);
        for (String field : new String[]{"", "/", "test.Bus", member, "", ""}) string(frame, field);
        frame.writeInt(values.length);
        for (int i = 0; i < values.length; i++) { string(frame, i < 2 ? "u" : "s"); string(frame, values[i]); }
        peer.writeInt(bytes.size()); bytes.writeTo(peer); peer.flush();
    }

    private static void string(DataOutputStream frame, String text) throws IOException {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        frame.writeInt(data.length); frame.write(data);
    }

    private static void require(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
