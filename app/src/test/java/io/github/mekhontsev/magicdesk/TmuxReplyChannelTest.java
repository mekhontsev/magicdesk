package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class TmuxReplyChannelTest {
    private final String server = "md-test-" + java.util.UUID.randomUUID();
    private final List<String> command = List.of("tmux", "-f", "/dev/null", "-L", server);
    private static final TmuxPaneAddress PANE = new TmuxPaneAddress("123.456.$0.456.%0.789.0");

    @Test public void acceptsOnlyLiveNumericPaneIdentityAndSendsLiteralBytes() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new TmuxPaneAddress("123.456.$0.456.%0.789.1"));
        assertThrows(IllegalArgumentException.class, () -> new TmuxPaneAddress(PANE.identity() + "; kill-server"));
        assertTrue(PANE.key(new ReplySequence.Text("я")).contains("-H d1 8f'"));
        assertTrue(PANE.key(new ReplySequence.Text("'")).contains("-H 27'"));
        assertTrue(PANE.key(ReplySequence.Key.ENTER).contains(" %0 Enter'"));
        var target = new TmuxReplyTarget(DesktopExecBackend.TERMUX, "pkg", 10234, null, PANE);
        assertEquals(target, TmuxReplyTarget.decode(new org.json.JSONObject(target.encode().toString())));
        var entry = new GuestEnvironmentCatalog.Entry("linux", java.util.UUID.randomUUID().toString(),
                "/source", "/store", DesktopExecBackend.APP);
        var guest = new TmuxReplyTarget(DesktopExecBackend.APP, "app:10800", 10800,
                new GuestEnvironmentCatalog.Account(entry, "1000:1000"), PANE);
        assertEquals(guest, TmuxReplyTarget.decode(guest.encode()));
    }

    private String tmux(String... args) throws Exception {
        var line = new ArrayList<>(command);
        line.addAll(List.of(args));
        var builder = new ProcessBuilder(line);
        builder.environment().remove("TMUX");
        return FixtureCommand.output(builder, 0, 5000).stripTrailing();
    }

    /** Termux host: exercise the actual packaged non-PTY relay and an isolated tmux server. */
    @Test public void detachedServerRetainsSizeAndIdentityAcrossControllerReplacement() throws Exception {
        var bridge = Path.of("build/generated/magicdeskNative/arm64-v8a/libmagicdesk_pty_bridge.so");
        String prefix = System.getenv("PREFIX");
        org.junit.Assume.assumeTrue(prefix != null && Files.isExecutable(Path.of(prefix, "bin/tmux"))
                && Files.isExecutable(bridge));
        tmux("new-session", "-d", "-s", "test", "-x", "100", "-y", "24", "cat");
        try {
            var pane = new TmuxPaneAddress(tmux("display-message", "-pt", "%0", TmuxPaneAddress.FORMAT));
            try (var client = new Client(bridge, prefix, pane)) {
                client.await("");
                assertEquals("100", tmux("display-message", "-pt", "%0", "#{pane_width}"));
                tmux("send-keys", "-t", "%0", "-l", "Test?");
                client.await("Test?");
            }
            // No control client. Simulate replacing the process: only the rule and pane survive.
            String savedPane = new TmuxReplyTarget(DesktopExecBackend.TERMUX, "pkg", 10234, null, pane)
                    .encode().toString();
            String savedRule = ConsoleAutoReplies.encodeRule(
                    new TerminalReplies.Rule("id", "Test\\?$", new ReplySequence("да{enter}"))).toString();
            var restored = TmuxReplyTarget.decode(new org.json.JSONObject(savedPane));
            var rule = ConsoleAutoReplies.decodeRule(new org.json.JSONObject(savedRule));
            tmux("split-window", "cat");
            tmux("new-window", "cat");
            try (var client = new Client(bridge, prefix, restored.address())) {
                var clock = new TerminalRepliesTest.Clock();
                var bot = new TerminalReplies(List.of(rule), clock, Runnable::run);
                bot.frame(client.await("Test?"));
                assertNull(clock.scheduled);
                tmux("send-keys", "-t", "%0", "C-u");
                bot.frame(client.await(""));
                tmux("send-keys", "-t", "%0", "-l", "Test?");
                bot.frame(client.await("Test?"));
                for (String screen : List.of("Test?да", "Test?да\nTest?да")) {
                    clock.tick();
                    client.channel.send(clock.sent.remove(0));
                    bot.frame(client.await(screen));
                }
                assertNull(clock.scheduled);
                bot.close();
                assertEquals("", tmux("capture-pane", "-pt", "%1"));
                assertEquals("", tmux("capture-pane", "-pt", "%2"));
                tmux("set-window-option", "-t", "@0", "synchronize-panes", "on");
                client.channel.send(new ReplySequence.Text("x"));
                client.stopped();
                assertEquals("", tmux("capture-pane", "-pt", "%1"));
                assertEquals("1", tmux("display-message", "-pt", "%0", "#{synchronize-panes}"));
            }
            tmux("set-window-option", "-t", "@0", "synchronize-panes", "off");
            try (var client = new Client(bridge, prefix, pane)) {
                client.await("Test?да\nTest?да");
                tmux("respawn-pane", "-k", "-t", "%0", "cat");
                client.channel.send(new ReplySequence.Text("x"));
                client.stopped();
                assertEquals("", tmux("capture-pane", "-pt", "%0"));
            }
            try (var stale = new Client(bridge, prefix, pane)) {
                stale.stopped();
                assertTrue(stale.screens.isEmpty());
            }
        } finally { tmux("kill-server"); }
    }

    @Test public void terminalProgramsReceiveTextAndApplicationModeKeys() throws Exception {
        var bridge = Path.of("build/generated/magicdeskNative/arm64-v8a/libmagicdesk_pty_bridge.so");
        String prefix = System.getenv("PREFIX");
        org.junit.Assume.assumeTrue(prefix != null && Files.isExecutable(Path.of(prefix, "bin/tmux"))
                && Files.isExecutable(bridge));
        tmux("new-session", "-d", "-s", "test", "-x", "100", "-y", "24",
                "stty raw -echo && printf '\\033[?1hREADY' && "
                + "printf ':%s' \"$(od -An -tx1 -N 15 | tr -d ' \\n')\" && "
                + "printf ':%s' \"$(head -c 4096 | wc -c | tr -d ' ')\" && cat");
        try {
            var pane = new TmuxPaneAddress(tmux("display-message", "-pt", "%0", TmuxPaneAddress.FORMAT));
            try (var client = new Client(bridge, prefix, pane)) {
                client.await("READY");
                var reply = new ReplySequence("abc{up:2}{ctrl+c:2}{esc}{tab}{enter:2}");
                for (var step : reply.steps) client.channel.send(step.input());
                String received = "READY:6162631b4f411b4f4103031b090d0d";
                client.await(received);
                var longReply = new ReplySequence("界".repeat(1365) + "x");
                assertEquals(1, longReply.steps.size());
                client.channel.send(longReply.steps.get(0).input());
                client.await(received + ":4096");
            }
        } finally { tmux("kill-server"); }
    }

    private final class Client implements CommandStream {
        final Process process;
        final LinkedBlockingQueue<String> screens = new LinkedBlockingQueue<>();
        final TmuxReplyChannel channel;
        final java.util.concurrent.CompletableFuture<Void> done;
        Client(Path bridge, String prefix, TmuxPaneAddress pane) throws Exception {
            var builder = new ProcessBuilder(bridge.toString(), "--pipe-shell", prefix + "/bin/bash");
            builder.environment().remove("TMUX");
            process = builder.start();
            channel = new TmuxReplyChannel(pane, (source, frame) -> screens.add(frame));
            done = java.util.concurrent.CompletableFuture.runAsync(() -> {
                try {
                    channel.run(this, pane.attach().replace("exec tmux ", "exec " + String.join(" ", command) + " "));
                } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
            });
        }
        String await(String expected) throws Exception {
            // EVENT_WAIT: the control client must receive the rendered frame, not just accept input.
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            String frame;
            while ((frame = screens.poll(until - System.nanoTime(), TimeUnit.NANOSECONDS)) != null)
                if (frame.stripTrailing().equals(expected)) return frame;
            if (done.isDone()) stopped();
            throw new AssertionError("Missing tmux frame: " + expected);
        }
        void stopped() throws Exception {
            // EVENT_WAIT: a replaced pane must retire the old controller.
            done.get(5, TimeUnit.SECONDS);
        }
        @Override public InputStream inputStream() { return process.getInputStream(); }
        @Override public void writeLine(String line) throws IOException {
            process.getOutputStream().write((line + "\n").getBytes(StandardCharsets.UTF_8));
            process.getOutputStream().flush();
        }
        @Override public void close() {
            try { process.getOutputStream().close(); } catch (IOException ignored) { }
        }
    }
}
