package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.function.Consumer;

/** Publish the bound listener only after its acceptor has taken ownership. */
final class TcpListener {
    private TcpListener() { }

    static ServerSocket open(InetSocketAddress address, int backlog, boolean reuse,
                             Consumer<ServerSocket> start) throws IOException {
        ServerSocket socket = new ServerSocket();
        try {
            if (reuse) socket.setReuseAddress(true);
            socket.bind(address, backlog);
            start.accept(socket);
            return socket;
        } catch (IOException | RuntimeException | Error failure) {
            try { socket.close(); }
            catch (IOException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }

    static Thread daemon(Runnable work, String name) {
        Thread thread = new Thread(work, name);
        thread.setDaemon(true);
        return thread;
    }
}
