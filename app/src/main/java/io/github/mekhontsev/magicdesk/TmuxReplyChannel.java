package io.github.mekhontsev.magicdesk;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.BiConsumer;

/** One non-PTY control client. No hooks, pipe-pane, polling, terminal resize or client keystrokes. */
final class TmuxReplyChannel implements AutoCloseable {
    private final TmuxPaneAddress pane;
    private final BiConsumer<TmuxReplyChannel, String> screen;
    private final String outputPrefix;
    private volatile CommandStream stream;
    private volatile boolean closed;
    private boolean attached, capturing, dirty;
    private String block;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private final StringBuilder reply = new StringBuilder();

    TmuxReplyChannel(TmuxPaneAddress pane, BiConsumer<TmuxReplyChannel, String> screen) {
        this.pane = pane;
        outputPrefix = "%output " + pane.pane() + " ";
        this.screen = screen;
    }

    // One reader owns protocol state. Only the input writer and close cross threads.
    void run(CommandStream channel, String command) throws IOException {
        stream = channel;
        if (closed) return;
        channel.writeLine(command);
        var input = new DataInputStream(channel.inputStream());
        while (!closed) {
            int kind = input.readUnsignedByte();
            byte[] bytes = ShellCommandOutput.readFrame(input, kind);
            if (kind == ShellCommandOutput.STDOUT) receive(bytes);
        }
    }

    void receive(byte[] bytes) throws IOException {
        for (byte b : bytes) {
            if (b == '\n') {
                String text = new String(line.toByteArray(), StandardCharsets.UTF_8);
                line.reset();
                accept(text);
            } else {
                if (line.size() >= 1024 * 1024) throw new IOException("Oversized tmux control line");
                line.write(b);
            }
        }
    }

    private void accept(String text) throws IOException {
        if (block != null) {
            if (text.equals("%error " + block)) throw new IOException("tmux command failed");
            if (!text.equals("%end " + block)) {
                if (reply.length() + text.length() > 1024 * 1024) throw new IOException("Oversized tmux pane");
                reply.append(text).append('\n');
                return;
            }
            block = null;
            // Only capture-pane returns content. Even a blank screen has at least one row.
            if (reply.length() > 0 && capturing) {
                screen.accept(this, reply.toString());
                capturing = false;
            }
            reply.setLength(0);
        } else if (text.startsWith("%begin ")) {
            block = text.substring(7);
        } else if (text.startsWith("%session-changed ")) {
            if (!text.startsWith("%session-changed " + pane.session() + " ")) throw new IOException("tmux session changed");
            attached = true;
            dirty = true;
        } else if (text.startsWith(outputPrefix) || text.startsWith("%layout-change ")
                || text.startsWith("%window-close ") || text.startsWith("%pane-exited ")) {
            dirty = true;
        } else if (text.startsWith("%exit")) {
            close();
        }
        if (attached && dirty && !capturing && !closed) {
            dirty = false;
            capturing = true;
            write(pane.capture());
        }
    }

    void send(ReplySequence.Input key) throws IOException {
        write(pane.key(key));
    }

    private synchronized void write(String command) throws IOException {
        if (!closed) stream.writeLine(command);
    }

    @Override public void close() {
        closed = true;
        var channel = stream;
        if (channel != null) channel.close();
    }
}
