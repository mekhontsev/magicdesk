package io.github.mekhontsev.magicdesk.documents;

import android.os.ParcelFileDescriptor;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Counterpart to native/magicdesk_documents.h. File contents never traverse this protocol. */
final class LinuxTree {
    static final int STAT = 7, LIST = 8, READ = 9, WRITE = 10, APPEND = 11, READ_WRITE = 12,
            REPLACE = 13, CREATE = 14, MKDIR = 15, DELETE = 16, RENAME = 17, MOVE = 18;

    record Entry(long inode, long size, long modified, boolean directory) {
        static Entry read(DataInputStream input) throws IOException {
            return new Entry(input.readLong(), input.readLong(), input.readLong(), input.readBoolean());
        }
    }

    interface Visitor { void visit(String name, Entry entry); }

    private final GuestFileChannel channel;
    final Entry root;

    LinuxTree(GuestFileChannel channel) throws IOException {
        this.channel = channel;
        channel.awaitReady();
        root = channel.exchange(socket -> Entry.read(response(socket)));
        if (!root.directory()) throw new IOException("Expected a Linux directory");
    }

    private static void field(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > 4096 || value.indexOf('\0') >= 0)
            throw new IllegalArgumentException("Invalid document argument");
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static byte[] request(int op, LinuxDocumentId id, String argument) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeByte(op);
        field(out, id.path());
        if (argument != null) field(out, argument);
        return bytes.toByteArray();
    }

    private static void status(DataInputStream in) throws IOException {
        int error = in.readUnsignedByte();
        if (error != 0) throw new GuestFileChannel.Rejected("Linux file operation failed (errno " + error + ")", error);
    }

    private static DataInputStream response(GuestFileChannel.Connection socket) throws IOException {
        var in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 64));
        status(in);
        return in;
    }

    Entry metadata(int op, LinuxDocumentId id, String argument) throws IOException {
        byte[] request = request(op, id, argument);
        return channel.exchange(socket -> {
            socket.getOutputStream().write(request);
            var in = response(socket);
            return op == DELETE ? null : Entry.read(in);
        });
    }

    void list(LinuxDocumentId parent, Visitor visitor) throws IOException {
        byte[] request = request(LIST, parent, null);
        channel.exchange(socket -> {
            socket.getOutputStream().write(request);
            var in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 16384));
            status(in);
            for (int length; (length = in.readUnsignedByte()) != 0;) {
                byte[] raw = new byte[length];
                in.readFully(raw);
                Entry entry = Entry.read(in);
                String name = new String(raw, StandardCharsets.UTF_8);
                // SAF names are Unicode. Do not alias a non-UTF-8 Linux name to another entry.
                if (java.util.Arrays.equals(raw, name.getBytes(StandardCharsets.UTF_8))) visitor.visit(name, entry);
            }
            status(in);
            return null;
        });
    }

    static int openMode(String mode) {
        return switch (mode) {
            case "r" -> READ;
            case "w", "wt" -> WRITE;
            case "wa" -> APPEND;
            case "rw" -> READ_WRITE;
            case "rwt" -> REPLACE;
            default -> throw new IllegalArgumentException("Invalid document mode");
        };
    }

    ParcelFileDescriptor open(LinuxDocumentId id, int mode) throws IOException {
        byte[] request = request(mode, id, null);
        return channel.exchange(socket -> {
            socket.getOutputStream().write(request);
            return socket.receiveFile();
        });
    }
}
