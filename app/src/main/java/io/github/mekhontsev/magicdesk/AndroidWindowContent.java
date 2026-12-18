package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import java.io.IOException;
import java.util.ArrayList;
import java.util.function.Consumer;

/** Serializes bounded transfers for one output. Drops never use the clipboard. */
final class AndroidWindowContent {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final Handler worker;
    private final int socket;
    private final AndroidWindowTarget grant;
    private final AndroidWindowConsent consent;
    private final Consumer<Boolean> result;
    private Transfer active;
    final AndroidWindowDrag drag;

    AndroidWindowContent(Handler worker, int socket, AndroidWindowTarget grant, AndroidWindowConsent consent,
            Consumer<Boolean> result, Consumer<Throwable> failed) {
        this.worker = worker;
        this.socket = socket;
        this.grant = grant;
        this.consent = consent;
        this.result = result;
        drag = new AndroidWindowDrag(worker, socket, grant, consent, failed);
    }

    void clipboardChanged(AndroidContentPayload content) throws IOException {
        cancelPaste();
        // Apps can attach a private URI to a plain-text representation.
        // Never dereference it or suppress independently supplied text.
        if (content.sensitive || content.truncated || content.text.isEmpty() || content.text.length() > 65536) {
            AndroidWindowFrames.content(socket, -1, true);
            return;
        }
        byte[] text = content.text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (var fd = io.github.mekhontsev.magicdesk.hosted.HostedDataSource.bytes(text)) {
            AndroidWindowFrames.content(socket, fd.getFd(), true);
        }
    }

    void request(int format, int length, ApplicationDisplay display, int taskId, boolean paste) throws IOException {
        if (active != null) throw new IOException("Overlapping window drops");
        String mime = switch (format) {
            case 1 -> "text/plain";
            case 2 -> HostedContentFormats.HTML;
            case 3 -> HostedContentFormats.PNG;
            case 4 -> consent.canTransferFiles() ? HostedContentFormats.FILES : null;
            default -> null;
        };
        if (display == null || mime == null || length < 0 || length > 1024 * 1024
                || paste && (format != 1 || WaylandSessions.find(consent.sessionId()) == null)) {
            result.accept(false);
            return;
        }
        var pair = ParcelFileDescriptor.createSocketPair();
        try (var writer = pair[1]) {
            AndroidWindowFrames.content(socket, writer.getFd(), false);
        } catch (IOException error) {
            pair[0].close();
            throw error;
        }
        var drop = active = new Transfer(display, taskId, pair[0], paste);
        // EVENT_WAIT: a silent sender or unanswered confirmation cancels only this transfer.
        worker.postDelayed(drop.timeout, paste ? 3000 : 30000);
        new Thread(() -> drop.read(mime, length), "AndroidWindowContent").start();
    }

    void cancel() {
        if (active != null) active.finish(false);
    }

    void cancelPaste() {
        if (active != null && active.paste) active.finish(false);
    }

    private final class Transfer {
        final ApplicationDisplay display;
        final int taskId;
        final ParcelFileDescriptor input;
        final ArrayList<GeneratedContentProvider.Export> exports = new ArrayList<>();
        final Runnable timeout = () -> finish(false);
        boolean reading = true;
        final boolean paste;
        AndroidWindowDelivery delivery;

        Transfer(ApplicationDisplay display, int taskId, ParcelFileDescriptor input, boolean paste) {
            this.display = display;
            this.taskId = taskId;
            this.input = input;
            this.paste = paste;
        }

        void read(String type, int length) {
            AndroidContentPayload content = null;
            try {
                var session = GraphicalSessions.find(consent.sessionId());
                if (session == null || !session.ready()) throw new IOException("Graphics session stopped");
                var payload = session.transfer(grant.context()).receiveDrop(type, input, length, exports);
                if (payload.isEmpty() || payload.text.length() + payload.htmlText.length() > 65536)
                    throw new IOException("Invalid inline content");
                if (!paste) delivery = AndroidWindowDelivery.prepare(grant, payload);
                content = payload;
            } catch (Exception | LinkageError error) {
                Log.w("AndroidWindows", "Cannot prepare window content", error);
            }
            var payload = content;
            if (!worker.post(() -> received(payload))) {
                releaseInput();
                discard();
            }
        }

        private void releaseInput() {
            reading = false;
            try { input.close(); } catch (IOException ignored) { }
        }

        private void received(AndroidContentPayload payload) {
            releaseInput();
            if (active != this) { discard(); return; }
            if (paste) {
                if (payload == null) { finish(false); return; }
                var identity = WaylandContentExchange.clipboardIdentity(consent.sessionId());
                finish(AndroidClipboardGateway.get(grant.context()).writeContent(payload,
                        identity + java.util.UUID.randomUUID()).successful);
                return;
            }
            if (delivery == null) { reject(); return; }
            MAIN.post(() -> consent.confirmDrop(this, grant.app(), delivery.preview(),
                    accepted -> worker.post(() -> confirmed(accepted))));
        }

        private void confirmed(boolean accepted) {
            if (active != this) return;
            if (!accepted) { finish(false); return; }
            try {
                delivery.deliver(display, taskId);
                finish(true);
            } catch (Exception | LinkageError failure) {
                Log.w("AndroidWindows", "Window drop rejected", failure);
                reject();
            }
        }

        private void reject() {
            MAIN.post(() -> consent.rejectedDrop(grant.app()));
            finish(false);
        }

        private void finish(boolean accepted) {
            if (active != this) return;
            active = null;
            worker.removeCallbacks(timeout);
            if (!paste) MAIN.post(() -> consent.dismissDrop(this));
            if (reading) {
                try { Os.shutdown(input.getFileDescriptor(), OsConstants.SHUT_RDWR); }
                catch (ErrnoException ignored) { }
            } else if (!accepted) discard();
            result.accept(accepted);
        }

        private void discard() {
            for (var file : exports) try { file.discard(); }
            catch (IOException error) { Log.w("AndroidWindows", "Cannot discard export", error); }
        }
    }
}
