package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;

import org.junit.Test;

public final class McpRequestDeadlineTest {
    @Test public void remainingBudgetCapsSocketTimeoutAndExpiredBudgetRejectsAvailableData() throws Exception {
        try (ServerSocket server = new ServerSocket(0);
             Socket client = new Socket("127.0.0.1", server.getLocalPort());
             Socket accepted = server.accept()) {
            final OutputStream sender = client.getOutputStream();
            sender.write(new byte[] {1, 2});
            sender.flush();
            var input = new MagicDeskMcpHttpServer.DeadlineInputStream(accepted, System.nanoTime() + 10_000_000_000L);
            org.junit.Assert.assertEquals(1, input.read());
            assertTrue(accepted.getSoTimeout() > 0 && accepted.getSoTimeout() <= 10000);
            var expired = new MagicDeskMcpHttpServer.DeadlineInputStream(accepted, System.nanoTime() - 1);
            assertThrows(SocketTimeoutException.class, () -> expired.read(new byte[1]));
        }
    }
}
