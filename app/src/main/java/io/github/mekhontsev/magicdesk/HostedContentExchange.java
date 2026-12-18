package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.ClipDescription;
import android.os.Handler;
import android.os.Looper;
import android.view.DragAndDropPermissions;
import android.view.DragEvent;
import android.view.View;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Android clipboard focus, drag gestures and temporary URI grants for a hosted surface. */
final class HostedContentExchange implements AutoCloseable, View.OnDragListener, HostedContentBackend.Listener {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long DROP_DEADLINE_MILLIS = 30_000;
    private static final String DRAG_ID = "io.github.mekhontsev.magicdesk.hosted.drag";
    // Android has one global drag; localState is delivered only to its source ViewRoot.
    // Other hosts match this short-lived offer by the ClipDescription token.
    private static Outgoing activeDrag;
    private final Activity activity;
    private final HostedSurfaceView surface;
    private final HostedContentBackend backend;
    private final ThreadPoolExecutor io = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(8), r -> new Thread(r, "HostedContent"));
    private Future<?> clipboardRead;
    private Future<?> dragRead;
    private HostedContentBackend.DragOffer pendingDrag;
    private final String identity;
    private AutoCloseable clipboardObserver;
    private boolean focused, closed;
    private long clipboardRevision;
    private Outgoing outgoing;
    private Incoming incoming;

    private static final class Outgoing {
        final HostedContentExchange source;
        final HostedContentBackend.DragOffer offer;
        final AndroidContentPayload content;
        final String id = UUID.randomUUID().toString();
        boolean hostedTarget, completed;
        Outgoing(HostedContentExchange source, HostedContentBackend.DragOffer offer, AndroidContentPayload content) {
            this.source = source; this.offer = offer; this.content = content;
        }
        void complete(boolean success) {
            if (completed) return;
            completed = true;
            if (source.outgoing == this) source.outgoing = null;
            if (activeDrag == this) activeDrag = null;
            source.cleanup(source.surface::endContentDrag, () -> offer.finish(success));
        }
    }

    private final class Incoming implements HostedContentBackend.Content {
        final Outgoing local;
        final CompletableFuture<AndroidContentPayload> available = new CompletableFuture<>();
        final Runnable deadline = () -> finishIncoming(this, false);
        DragAndDropPermissions permissions;
        final HostedContentBackend.Drop target;
        boolean entered, dropped, finished;
        float lastX = Float.NaN, lastY = Float.NaN;
        Incoming(AndroidContentPayload content) {
            local = null;
            available.complete(content);
            target = backend.createDrop(List.of(), content, this, null);
        }
        Incoming(DragEvent event) {
            var extras = event.getClipDescription() == null ? null : event.getClipDescription().getExtras();
            local = activeDrag != null && extras != null && activeDrag.id.equals(extras.getString(DRAG_ID))
                    ? activeDrag : null;
            if (local != null) available.complete(local.content);
            target = backend.createDrop(dragTypes(event.getClipDescription()), local == null ? null : local.content,
                    this, local == null ? null : local.offer);
        }
        @Override public AndroidContentPayload read() throws IOException {
            // EVENT_WAIT: Android DROP grants the payload; expiry cancels this read.
            try { return available.get(DROP_DEADLINE_MILLIS, TimeUnit.MILLISECONDS); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException(); }
            catch (java.util.concurrent.ExecutionException error) { throw new IOException("Drop cancelled", error.getCause()); }
            catch (java.util.concurrent.TimeoutException error) { throw new IOException("Drop data deadline expired", error); }
        }
    }

    HostedContentExchange(Activity activity, HostedSurfaceView surface, HostedContentBackend backend) {
        this.activity = activity; this.surface = surface; this.backend = backend;
        identity = backend.clipboardIdentity();
        backend.listen(this);
        surface.setOnDragListener(this);
        // Window-focus callbacks can follow the first click. Import the Android
        // selection before that click can copy/paste inside the guest, never after it.
        surface.beforeInteraction(() -> focus(true));
    }

    void focus(boolean value) {
        if (!closed) setFocused(value);
    }

    private void setFocused(boolean value) {
        if (focused == value) return;
        focused = value;
        cancelClipboardRead();
        clipboardRevision++;
        if (clipboardObserver != null) {
            try { clipboardObserver.close(); } catch (Exception error) { report(error); }
            clipboardObserver = null;
        }
        if (focused) {
            backend.focus(true);
            clipboardObserver = AndroidClipboardGateway.get(activity).observe(() -> publishClipboard(true));
            publishClipboard(false);
        } else backend.focus(false);
    }

    private void publishClipboard(boolean changed) {
        if (!focused || closed) return;
        var read = AndroidClipboardGateway.get(activity).readContent();
        if (read.metadata.access == AndroidClipboardGateway.Access.EMPTY) {
            clipboardRevision++;
            cancelClipboardRead();
            try { backend.publishClipboard(AndroidContentPayload.empty(AndroidContentPayload.Origin.CLIPBOARD), changed); }
            catch (RuntimeException error) { report(error); }
            return;
        }
        if (read.content == null || read.metadata.access != AndroidClipboardGateway.Access.AVAILABLE) return;
        if (read.source.startsWith(identity)) return;
        clipboardRevision++;
        cancelClipboardRead();
        try { backend.publishClipboard(read.content, changed); }
        catch (RuntimeException error) { report(error); }
    }

    @Override public void clipboardOffered(HostedContentBackend.Content offer) {
        if (closed || !focused) return;
        cancelClipboardRead();
        long revision = ++clipboardRevision;
        try { clipboardRead = io.submit(() -> {
            try {
                AndroidContentPayload result = offer.read();
                MAIN.post(() -> {
                    if (!closed && focused && clipboardRevision == revision && !result.isEmpty()) {
                        var write = AndroidClipboardGateway.get(activity).writeContent(result, identity + UUID.randomUUID());
                        if (!write.successful) report(new IOException(write.error));
                    }
                });
            } catch (IOException | RuntimeException error) { report(error); }
        }); } catch (RejectedExecutionException error) { report(error); }
    }

    @Override public void dragOffered(HostedContentBackend.DragOffer offer) {
        if (!closed && activeDrag == null && surface.canStartContentDrag()) {
            cancelDragRead();
            pendingDrag = offer;
            try { dragRead = io.submit(() -> {
                try {
                    AndroidContentPayload result = offer.read();
                    AndroidContentPayload transport = dragPayload(result);
                    MAIN.post(() -> startOutgoing(offer, result, transport));
                } catch (IOException | RuntimeException error) { report(error); }
            }); } catch (RejectedExecutionException error) { report(error); }
        }
    }

    private void cancelClipboardRead() {
        if (clipboardRead != null) { clipboardRead.cancel(true); clipboardRead = null; io.purge(); }
    }

    private void cancelDragRead() {
        pendingDrag = null;
        if (dragRead != null) { dragRead.cancel(true); dragRead = null; io.purge(); }
    }

    private void startOutgoing(HostedContentBackend.DragOffer offer, AndroidContentPayload payload, AndroidContentPayload transport) {
        if (closed || pendingDrag != offer) return;
        pendingDrag = null;
        if (activeDrag != null || payload.isEmpty() || !surface.canStartContentDrag()) return;
        Outgoing next = new Outgoing(this, offer, payload);
        outgoing = next;
        activeDrag = next;
        boolean started = false;
        try {
            started = startAndroidDrag(next, transport);
            if (!started) next.complete(false);
            else if (!next.completed) offer.begin();
        } catch (RuntimeException error) {
            report(error);
            if (started && outgoing == next) dragCancelled();
            else next.complete(false);
        }
    }

    private boolean startAndroidDrag(Outgoing next, AndroidContentPayload transport) {
        surface.beginContentDrag();
        android.widget.TextView preview = new android.widget.TextView(activity);
        var payload = next.content;
        preview.setText(payload.uriItems.isEmpty() ? "Text" : payload.uriItems.size() == 1 ? "File" : "Files");
        preview.setTextColor(android.graphics.Color.WHITE);
        preview.setBackgroundColor(0xcc333333);
        int padding = Math.round(12 * activity.getResources().getDisplayMetrics().density);
        preview.setPadding(padding, padding / 2, padding, padding / 2);
        preview.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        preview.layout(0, 0, preview.getMeasuredWidth(), preview.getMeasuredHeight());
        var clip = transport.toClipData();
        var metadata = clip.getDescription().getExtras();
        metadata = metadata == null ? new android.os.PersistableBundle() : new android.os.PersistableBundle(metadata);
        metadata.putString(DRAG_ID, next.id);
        clip.getDescription().setExtras(metadata);
        return surface.startDragAndDrop(clip, new View.DragShadowBuilder(preview), next,
                View.DRAG_FLAG_GLOBAL | View.DRAG_FLAG_GLOBAL_URI_READ);
    }

    @Override public boolean onDrag(View view, DragEvent event) {
        if (closed) return false;
        Incoming value = incoming;
        try { return handleDrag(value, event); }
        catch (RuntimeException error) {
            report(error);
            if (value != null) finishIncoming(value, false);
            return false;
        }
    }

    private boolean handleDrag(Incoming value, DragEvent event) {
        switch (event.getAction()) {
            case DragEvent.ACTION_DRAG_STARTED:
                if (value != null) finishIncoming(value, false);
                Incoming next = new Incoming(event);
                if (next.target == null) return false;
                incoming = next;
                return true;
            case DragEvent.ACTION_DRAG_ENTERED:
                if (value == null) return false;
                enter(value);
                return true;
            case DragEvent.ACTION_DRAG_LOCATION:
                if (value == null) return false;
                if (!value.entered) enter(value);
                if (!value.finished) point(value, event);
                return true;
            case DragEvent.ACTION_DRAG_EXITED:
                if (value != null && value.entered) {
                    value.entered = false;
                    value.target.leave();
                }
                return true;
            case DragEvent.ACTION_DROP:
                if (value == null || value.dropped || event.getClipData() == null) return false;
                if (!value.entered) enter(value);
                if (value.finished) return false;
                value.permissions = activity.requestDragAndDropPermissions(event);
                AndroidContentPayload payload = AndroidContentPayload.fromClipData(event.getClipData(), AndroidContentPayload.Origin.DRAG);
                if (payload.isEmpty() || payload.truncated) { finishIncoming(value, false); return false; }
                value.dropped = true;
                if (value.local != null) value.local.hostedTarget = true;
                value.available.complete(payload);
                // EVENT_WAIT: backend transfer completion; expiry releases grants and cancels the drop.
                if (!MAIN.postDelayed(value.deadline, DROP_DEADLINE_MILLIS)) { finishIncoming(value, false); return false; }
                point(value, event);
                if (value.finished) return false;
                value.target.drop();
                return true;
            case DragEvent.ACTION_DRAG_ENDED:
                if (value != null && !value.dropped) finishIncoming(value, false);
                if (outgoing != null && !outgoing.hostedTarget) outgoing.complete(event.getResult());
                return true;
            default: return true;
        }
    }

    // The global gesture ended on a private display. Adopt its grant
    // until the ordinary backend finishes reading the selected target.
    void dropAt(AndroidContentPayload payload, android.graphics.PointF point, DragAndDropPermissions grant) {
        Incoming value = null;
        try {
            if (closed || incoming != null) return;
            value = new Incoming(payload);
            if (value.target == null) return;
            incoming = value;
            value.permissions = grant;
            grant = null;
            value.dropped = true;
            // EVENT_WAIT: same bounded grant lifetime as a direct Android drop.
            if (!MAIN.postDelayed(value.deadline, DROP_DEADLINE_MILLIS)) { finishIncoming(value, false); return; }
            enter(value);
            if (!value.finished) value.target.move(point.x, point.y);
            if (!value.finished) value.target.drop();
        } catch (RuntimeException error) {
            report(error);
            if (value != null && value.target != null) finishIncoming(value, false);
        } finally {
            if (grant != null) grant.release();
        }
    }

    private void enter(Incoming value) {
        value.entered = true;
        value.lastX = value.lastY = Float.NaN;
        value.target.enter();
    }

    private void point(Incoming value, DragEvent event) {
        android.graphics.PointF point = surface.contentPoint(event.getX(), event.getY());
        // DROP commonly repeats the last LOCATION; do not renegotiate it.
        if (value.lastX == point.x && value.lastY == point.y) return;
        value.lastX = point.x;
        value.lastY = point.y;
        value.target.move(point.x, point.y);
    }

    @Override public void dropFinished(HostedContentBackend.Drop drop, boolean accepted) {
        if (incoming != null && incoming.target == drop) finishIncoming(incoming, accepted);
    }

    @Override public void dragCancelled() {
        cancelDragRead();
        final Outgoing value = outgoing;
        if (value != null) cleanup(surface::cancelDragAndDrop, () -> value.complete(false));
    }

    private void finishIncoming(Incoming value, boolean success) {
        if (value.finished) return;
        value.finished = true;
        if (incoming == value) incoming = null;
        MAIN.removeCallbacks(value.deadline);
        value.available.completeExceptionally(new IOException("Drag ended"));
        final var grant = value.permissions;
        value.permissions = null;
        cleanup(value.target::close, () -> { if (grant != null) grant.release(); },
                () -> { if (value.local != null && value.dropped) value.local.complete(success); });
    }

    private static List<String> dragTypes(ClipDescription description) {
        if (description == null) return List.of();
        List<String> types = new ArrayList<>();
        for (int i = 0; i < description.getMimeTypeCount(); i++) types.add(description.getMimeType(i));
        return List.copyOf(types);
    }

    private void report(Exception error) {
        if (!Thread.currentThread().isInterrupted()) android.util.Log.w("MagicDesk", "Hosted content transfer", error);
    }

    private void cleanup(Runnable... actions) {
        try { ResourceCleanup.run(actions); }
        catch (RuntimeException error) { report(error); }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        cleanup(() -> setFocused(false), this::dragCancelled,
                () -> { if (incoming != null) finishIncoming(incoming, false); },
                () -> surface.setOnDragListener(null), () -> surface.beforeInteraction(null),
                backend::close, io::shutdownNow);
    }

    private AndroidContentPayload dragPayload(AndroidContentPayload payload) throws IOException {
        // ClipData is broadcast to windows through Binder; retain large inline content
        // for local hosts and give other applications a readable document instead.
        if ((long) payload.text.length() + payload.htmlText.length() <= 32 * 1024) return payload;
        boolean html = !payload.htmlText.isEmpty();
        byte[] bytes = (html ? payload.htmlText : payload.text).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        android.net.Uri uri = GeneratedContentProvider.publish(activity, html ? "selection.html" : "selection.txt", out -> out.write(bytes));
        List<AndroidContentPayload.UriItem> items = new ArrayList<>(payload.uriItems);
        items.add(new AndroidContentPayload.UriItem(uri, html ? "text/html" : "text/plain"));
        return AndroidContentPayload.uris(payload.label, items, List.of(), payload.origin);
    }
}
