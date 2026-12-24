package io.github.mekhontsev.magicdesk;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.Os;
import android.system.OsConstants;
import java.io.DataInputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;

/** Real admission and native rights; no USB hardware or USB permission required. */
public final class DeviceProviderQualification {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Unexpected device provider frame or FD");
    }

    private static DeviceProvider.Device device(String path) {
        return (readOnly, reply) -> {
            if (readOnly) { reply.send(-1, OsConstants.EACCES); return; }
            try (var fd = ParcelFileDescriptor.open(new File(path), ParcelFileDescriptor.MODE_READ_WRITE)) {
                reply.send(fd.getFd(), 0);
            }
        };
    }

    private static ByteBuffer frame() { return ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN); }
    private static void receive(LocalSocket socket, int op, int value, String path) throws Exception {
        var frame = frame();
        new DataInputStream(socket.getInputStream()).readFully(frame.array());
        check(frame.get() == op && frame.getInt() == value);
        var fds = socket.getAncillaryFileDescriptors();
        if (path == null) { check(fds == null || fds.length == 0); return; }
        check(fds != null && fds.length == 1);
        try {
            check(Os.fstat(fds[0]).st_rdev == Os.stat(path).st_rdev);
            check(Os.write(fds[0], new byte[]{1}, 0, 1) == 1);
        } finally { Os.close(fds[0]); }
    }

    public static String verify(Path cache) throws Exception {
        try (var provider = new DeviceProvider(() -> { });
             var endpoint = new ExecutorSocketEndpoint(Process.myUid(), 5000,
                     (name, uid, timeout, receiver) -> new UnixSocketEndpoint(name, uid, timeout, receiver, cache),
                     provider::serveClient, failure -> { throw new AssertionError(failure); });
             var socket = new LocalSocket()) {
            socket.connect(new LocalSocketAddress(endpoint.name));
            socket.setSoTimeout(5000);
            receive(socket, 3, 0, null);
            provider.update("a", device("/dev/null"));
            receive(socket, 1, 1, "/dev/null");
            provider.update("b", device("/dev/zero"));
            receive(socket, 1, 2, "/dev/zero");
            provider.update("a", null);
            provider.update("a", device("/dev/null"));
            receive(socket, 2, 1, null);
            receive(socket, 1, 3, "/dev/null");
            var out = socket.getOutputStream();
            out.write(frame().put((byte)5).putInt(1).array());
            receive(socket, 4, OsConstants.ENODEV, null);
            out.write(frame().put((byte)6).putInt(2).array());
            receive(socket, 4, OsConstants.EACCES, null);
            out.write(frame().put((byte)5).putInt(2).array());
            receive(socket, 4, 0, "/dev/zero");
            provider.close();
            check(socket.getInputStream().read() == -1);
        }
        return "device set, replacement, open modes, rights and provider shutdown";
    }
}
