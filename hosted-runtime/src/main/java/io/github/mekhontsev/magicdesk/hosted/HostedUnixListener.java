package io.github.mekhontsev.magicdesk.hosted;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.Closeable;
import java.io.IOException;

/** Owns a named listener whose blocked accept must end on session cancellation. */
public final class HostedUnixListener implements Closeable {
    private final LocalServerSocket listener;
    private boolean closed;

    public HostedUnixListener(String name) throws IOException { listener = new LocalServerSocket(name); }
    public LocalSocket accept() throws IOException { return listener.accept(); }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        // close alone drops the Java FD, but a blocked accept retains the kernel socket.
        try { Os.shutdown(listener.getFileDescriptor(), OsConstants.SHUT_RDWR); } catch (ErrnoException ignored) { }
        try { listener.close(); } catch (IOException ignored) { }
    }
}
