package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.Looper;
import android.os.MessageQueue;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** One untrusted client stream, admitted once. Input, presentation and closure run on the same looper. */
final class AndroidWindowPeer {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int READ = MessageQueue.OnFileDescriptorEventListener.EVENT_INPUT;
    private final Handler worker;
    private final ParcelFileDescriptor socket;
    private final AndroidWindowConsent consent;
    private final AndroidWindowService service;
    // One bounded read per turn so a busy window cannot monopolize the session looper.
    private final ByteBuffer requests = ByteBuffer.allocate(32 * AndroidWindow.PACKET_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN);
    private static final int SECRET = 64, ACTIVATION = 256;
    private final ByteBuffer hello = ByteBuffer.allocate(SECRET + ACTIVATION);
    private byte[] token;
    private final Runnable deadline = () -> fail(new IOException("Android window startup timed out"));
    private AndroidWindow window;
    private boolean closed;

    AndroidWindowPeer(Handler worker, ParcelFileDescriptor socket, String id, AndroidWindowService service) {
        this.worker = worker;
        this.socket = socket;
        consent = new AndroidWindowConsent(id, this);
        this.service = service;
    }

    void start(byte[] token) {
        this.token = token;
        // All session clients share a looper. A stalled reader must never block the other windows.
        var descriptor = socket.getFileDescriptor();
        try {
            int flags = Os.fcntlInt(descriptor, OsConstants.F_GETFL, 0);
            Os.fcntlInt(descriptor, OsConstants.F_SETFL, flags | OsConstants.O_NONBLOCK);
        } catch (ErrnoException error) { fail(error); return; }
        // EVENT_WAIT: a partial or silent peer loses its admission slot.
        worker.postDelayed(deadline, 5000);
        Looper.myQueue().addOnFileDescriptorEventListener(socket.getFileDescriptor(), READ, (fd, events) -> {
            if (closed) return 0;
            if ((events & READ) == 0) { close(); return 0; }
            try {
                var target = this.token == null ? requests : hello;
                if (Os.read(fd, target) <= 0) close();
                else if (target == hello) {
                    if (!target.hasRemaining()) authenticate();
                } else {
                    if (window == null) throw new IOException("Unexpected request before authorization");
                    window.receive(requests);
                }
            } catch (ErrnoException error) {
                if (error.errno != OsConstants.EAGAIN) fail(error);
            } catch (Exception | LinkageError error) { fail(error); }
            return closed ? 0 : READ;
        });
    }

    private void authenticate() {
        if (!java.security.MessageDigest.isEqual(java.util.Arrays.copyOf(hello.array(), SECRET), token)) { close(); return; }
        java.util.Arrays.fill(hello.array(), 0, SECRET, (byte)0);
        token = null;
        worker.removeCallbacks(deadline);
        MAIN.post(consent::request);
    }

    void select(android.content.Context context, AppItem app) {
        worker.post(() -> {
            if (closed) return;
            try {
                var target = AndroidWindowTarget.resolve(context, app);
                var existing = service.hosting(target.task());
                if (existing != null) {
                    // This is a focus request, not a transfer of the earlier grant.
                    existing.activate(hello.array());
                    send(ByteBuffer.allocate(256));
                    close();
                    return;
                }
                MAIN.post(() -> consent.confirm(target));
            } catch (Exception | LinkageError error) { fail(error); }
        });
    }

    boolean hosts(TaskRepository.TaskEntry task) {
        return !closed && window != null && window.hosts(task);
    }

    private void activate(byte[] request) throws Exception {
        ByteBuffer message = ByteBuffer.allocate(16 + ACTIVATION).order(ByteOrder.LITTLE_ENDIAN);
        message.putInt(3).position(16);
        message.put(request, SECRET, ACTIVATION).flip();
        send(message);
    }

    private void send(ByteBuffer message) throws IOException, ErrnoException {
        int sent = Os.write(socket.getFileDescriptor(), message);
        if (message.hasRemaining()) {
            if (sent > 0) close(); // A partial message invalidates the stream.
            throw new IOException("Incomplete Android window message");
        }
    }

    void granted(AndroidWindowTarget grant) {
        worker.post(() -> {
            if (closed) return;
            try {
                window = new AndroidWindow(worker, socket.getFd(), grant, this::fail,
                        () -> worker.removeCallbacks(deadline));
                var title = ByteBuffer.allocate(256);
                byte[] text = grant.app().label.getBytes(StandardCharsets.UTF_8);
                title.put(text, 0, Math.min(255, text.length));
                title.clear();
                send(title);
                // EVENT_WAIT: the client must configure a window and Android must report the selected task.
                worker.postDelayed(deadline, 20000);
            } catch (Exception | LinkageError error) { fail(error); }
        });
    }

    void output(int displayId, boolean focused) {
        worker.post(() -> {
            if (closed || window == null) return;
            try { window.output(displayId, focused); }
            catch (Exception | LinkageError error) { fail(error); }
        });
    }

    void cancel() { worker.post(this::close); }
    void close() { fail(null); }
    private void fail(Throwable error) {
        if (closed) return;
        closed = true;
        worker.removeCallbacks(deadline);
        Looper.myQueue().removeOnFileDescriptorEventListener(socket.getFileDescriptor());
        try {
            if (window != null) window.close();
        } catch (RuntimeException cleanup) {
            if (error == null) error = cleanup;
            else error.addSuppressed(cleanup);
        } finally {
            try { socket.close(); } catch (IOException ignored) { }
            service.forget(this);
            Throwable failure = token == null ? error : null;
            if (failure != null) android.util.Log.w("AndroidWindows", "Window closed", failure);
            MAIN.post(() -> consent.finish(failure));
        }
    }
}
