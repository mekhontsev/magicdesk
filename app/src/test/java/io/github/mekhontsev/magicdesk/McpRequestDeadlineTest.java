package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;

import org.junit.Test;

public final class McpRequestDeadlineTest {
    @Test public void trickledBytesCannotExtendTheRequestPastItsDeadline() throws Exception {
        try (ServerSocket server = new ServerSocket(0);
             Socket client = new Socket("127.0.0.1", server.getLocalPort());
             Socket accepted = server.accept()) {
            final OutputStream sender = client.getOutputStream();
            final Thread trickle = new Thread(() -> {
                try {
                    for (int i = 0; i < 40; i++) { sender.write('x'); sender.flush(); Thread.sleep(50); }
                } catch (Exception ignored) { }
            });
            trickle.start();
            final long started = System.nanoTime();
            final var input = new MagicDeskMcpHttpServer.DeadlineInputStream(accepted, started + 400_000_000L);
            assertThrows(SocketTimeoutException.class, () -> { while (input.read() >= 0) { } });
            final long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;
            assertTrue("deadline ignored: " + elapsedMillis, elapsedMillis < 1500);
            trickle.interrupt();
        }
    }
}
