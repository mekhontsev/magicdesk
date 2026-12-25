package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Keep the observation baseline and a bounded window of samples while the view is unavailable. */
final class GuestActivityStream implements ShellCommandOutput.Sink {
    // Twenty seconds at the observer's maximum 10 Hz, plus the preceding sample for the first delta.
    private static final int HISTORY = 201;
    private final byte[] line = new byte[512];
    private final ArrayDeque<String> history = new ArrayDeque<>();
    private String first;
    private boolean visible = true, scheduled;
    private Runnable completion;
    private final Executor ui;
    private final Consumer<String> display;
    private int length;

    GuestActivityStream(Executor ui, Consumer<String> display) {
        this.ui = ui;
        this.display = display;
    }

    @Override public void write(byte[] bytes, int offset, int count) throws IOException {
        for (int i = offset; i < offset + count; i++) {
            byte b = bytes[i];
            if (b != '\n') {
                if (length == line.length || b < 32 || b > 126) throw new IOException("Invalid activity stream");
                line[length++] = b;
                continue;
            }
            if (length < 2 || line[0] != '{' || line[length - 1] != '}') throw new IOException("Invalid activity frame");
            var frame = new String(line, 0, length, StandardCharsets.US_ASCII);
            length = 0;
            enqueue(frame);
        }
    }

    private void enqueue(String frame) {
        synchronized (this) {
            if (first == null) first = frame;
            else {
                if (history.size() == HISTORY) history.removeFirst();
                history.addLast(frame);
            }
            if (!visible || scheduled) return;
            scheduled = true;
        }
        ui.execute(this::deliver);
    }

    // Visibility, completion and delivery are serialized by the UI thread.
    void setVisible(boolean value) {
        synchronized (this) { visible = value; }
        if (value) deliver();
    }

    void finish(Runnable callback) {
        completion = callback;
        deliver();
    }

    private void deliver() {
        String batch;
        synchronized (this) {
            scheduled = false;
            if (!visible) return;
            batch = first;
            if (!history.isEmpty()) {
                history.addFirst(first);
                batch = String.join("\n", history);
                history.clear();
            }
            first = null;
        }
        if (batch != null) display.accept(batch);
        if (completion != null) {
            Runnable done = completion;
            completion = null;
            done.run();
        }
    }
}
