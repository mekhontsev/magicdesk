package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class GuestCommandReplyTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void resultRequiresCompleteOutputAndSuccessfulExit() throws Exception {
        String text = "{\"name\":\"example\"}\n";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        for (int code : new int[]{0, 7}) for (boolean truncated : new boolean[]{false, true}) {
            var result = new BoundedProcessRunner.BinaryResult(code, bytes, "", truncated, false);
            if (code == 0 && !truncated) assertEquals(text, GuestCommandReply.text(result, "list"));
            else {
                var failure = assertThrows(IOException.class, () -> GuestCommandReply.text(result, "list"));
                assertTrue(failure.getMessage().contains(code != 0 ? "list failed (exit 7)" : "size limit"));
            }
        }
    }

    @Test(timeout = 15000) public void attachedReplyIsCappedAndProgressStaysOnParentStderr() throws Exception {
        Path stderr = temporary.newFile().toPath();
        var parent = Child.command("collect").redirectError(stderr.toFile()).start();
        var result = BoundedProcessRunner.runBinary(parent, 8000, 32, 0);
        assertEquals(0, result.exitCode);
        assertEquals("complete", new String(result.stdout, StandardCharsets.UTF_8));
        assertEquals("progress", Files.readString(stderr));
    }

    @Test(timeout = 20000) public void ownerShutdownCancelsAndWaitsForTheHelper() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(6000);
            var parent = Child.command("own", Integer.toString(server.getLocalPort())).start();
            try (Socket worker = server.accept()) {
                worker.setSoTimeout(6000);
                assertEquals(1, worker.getInputStream().read());
                parent.destroy();
                assertEquals("worker did not receive shutdown", 2, worker.getInputStream().read());
                assertTrue("owner exited before the worker could finish", parent.isAlive());
                worker.getOutputStream().write(3);
                assertTrue(parent.waitFor(6, TimeUnit.SECONDS));
            } finally {
                parent.destroyForcibly();
                assertTrue(parent.waitFor(3, TimeUnit.SECONDS));
            }
        }
    }

    public static final class Child {
        static ProcessBuilder command(String... args) throws Exception {
            var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", Path.of(Child.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                            + java.io.File.pathSeparator
                            + Path.of(BoundedProcessRunner.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
                    Child.class.getName()));
            command.addAll(Arrays.asList(args));
            return new ProcessBuilder(command);
        }

        public static void main(String[] args) throws Exception {
            switch (args[0]) {
                case "collect" -> {
                    var result = BoundedProcessRunner.runAttached(command("reply"), 5000, 17, 1000);
                    if (result.exitCode != 0 || result.stdout.length != 17 || !result.stdoutTruncated
                            || !result.stderr.isEmpty() || result.stderrTruncated) throw new AssertionError();
                    System.out.print("complete");
                }
                case "reply" -> {
                    if (System.in.read() != -1) throw new AssertionError("no EOF");
                    System.err.print("progress"); System.err.flush();
                    System.out.write(new byte[256 * 1024]);
                }
                case "own" -> BoundedProcessRunner.runAttached(command("hold", args[1]), 30000, 17, 5000);
                case "hold" -> {
                    var worker = new Socket("127.0.0.1", Integer.parseInt(args[1]));
                    worker.setSoTimeout(10000);
                    Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                        try {
                            worker.getOutputStream().write(2);
                            if (worker.getInputStream().read() != 3) throw new IOException("shutdown not acknowledged");
                        } catch (IOException failure) { throw new IllegalStateException(failure); }
                    }));
                    worker.getOutputStream().write(1);
                    // The helper waits for termination; the bound also cleans up a failed fixture.
                    new java.util.concurrent.CountDownLatch(1).await(10, TimeUnit.SECONDS);
                }
                default -> throw new AssertionError("unknown fixture");
            }
        }
    }
}
