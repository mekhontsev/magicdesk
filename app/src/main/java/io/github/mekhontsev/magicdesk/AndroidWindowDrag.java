package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PointF;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.view.DragAndDropPermissions;
import android.view.DragEvent;
import android.view.Window;
import android.view.WindowManager.LayoutParams;
import android.widget.ImageView;
import java.io.IOException;
import java.util.function.Consumer;

/** Joins one real Viewer gesture to one Android drag and one Linux drop.
 * Only the window worker injects events or writes the client socket. The
 * main thread owns Android's drag callbacks, URI grants and confirmation. */
final class AndroidWindowDrag {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final Handler worker;
    private final int socket;
    private final AndroidWindowTarget grant;
    private final AndroidWindowConsent consent;
    private final Consumer<Throwable> failed;
    private volatile AndroidWindowInput input;
    private volatile Drag current;
    private boolean closed;
    private int sequence;

    AndroidWindowDrag(Handler worker, int socket, AndroidWindowTarget grant,
            AndroidWindowConsent consent, Consumer<Throwable> failed) {
        this.worker = worker;
        this.socket = socket;
        this.grant = grant;
        this.consent = consent;
        this.failed = failed;
    }

    void bind(AndroidWindowInput next) {
        input = next;
        Drag old = current;
        if (old != null && old.source != next) MAIN.post(old::cancel);
    }

    void close() { closed = true; bind(null); }
    void lost() { if (current != null) current.cancel(); }

    boolean holding() {
        Drag drag = current;
        return drag != null && drag.source == input && drag.held;
    }

    boolean permits(int action, boolean focused) {
        Drag drag = current;
        if (drag == null || !drag.held || drag.source != input) return focused;
        return !drag.gate.routed() && (action == 2 || action == 3);
    }

    void response(int id, boolean accepted) {
        Drag drag = current;
        if (drag != null && drag.id == id) MAIN.post(() -> {
            if (accepted) drag.drop(); else drag.cancel();
        });
    }

    void focused() {
        Drag drag = current;
        if (drag != null) MAIN.post(drag::confirm);
    }

    boolean event(Activity receiver, Window window, ImageView target, DragEvent event) {
        try {
            if (event.getAction() == DragEvent.ACTION_DRAG_STARTED) {
                var source = input;
                var host = consent.visible();
                long gesture = source == null ? 0 : source.gesture();
                if (current != null || gesture == 0 || host == null
                        || host.hostedSurface() == null || event.getClipDescription() == null) return false;
                var drag = new Drag(host, source, gesture, window, target);
                if (!drag.surface.holdDrag(drag.release)) return false;
                current = drag;
                drag.start(event.getClipDescription().hasMimeType("text/*"));
                return true;
            }
            var drag = current;
            if (drag == null || !drag.held || target != drag.target) return false;
            switch (event.getAction()) {
                case DragEvent.ACTION_DRAG_ENTERED, DragEvent.ACTION_DRAG_LOCATION -> drag.entered();
                case DragEvent.ACTION_DROP -> { return drag.receive(receiver, event); }
                case DragEvent.ACTION_DRAG_ENDED -> drag.ended();
            }
            return true;
        } catch (RuntimeException error) {
            android.util.Log.w("AndroidWindows", "Drag unavailable", error);
            lost();
            return false;
        }
    }

    // Neither side alone can dispatch an Android drop. An early target
    // enter (e.g. dragging inside the app) is not evidence of a handoff.
    static final class Gate {
        private boolean released, requested, committed;
        private volatile boolean routed;

        boolean release() { released = true; return route(); }
        boolean request() { requested = true; return route(); }
        boolean routed() { return routed; }
        boolean committed() { return committed; }
        boolean enter() {
            if (!routed || committed) return false;
            committed = true;
            return true;
        }
        private boolean route() {
            if (routed || !released || !requested) return false;
            routed = true;
            return true;
        }
    }

    private final class Drag {
        final HostedViewerActivity host;
        final HostedSurfaceView surface;
        final AndroidWindowInput source;
        final long gesture;
        final Gate gate = new Gate();
        final Window window;
        final ImageView target;
        final int id;
        final Runnable timeout = this::cancel;
        final Consumer<PointF> release = this::released;
        volatile boolean held = true;
        boolean confirming;
        PointF point;
        int x, y;
        AndroidContentPayload payload;
        DragAndDropPermissions permissions;

        Drag(HostedViewerActivity host, AndroidWindowInput source, long gesture, Window window, ImageView target) {
            this.host = host;
            surface = host.hostedSurface();
            this.source = source;
            this.gesture = gesture;
            this.window = window;
            this.target = target;
            id = sequence = sequence == Integer.MAX_VALUE ? 1 : sequence + 1;
        }

        boolean live() { return current == this && input == source && consent.visible() == host; }

        void start(boolean text) {
            target.setImageResource(R.drawable.ic_file_copy);
            window.clearFlags(LayoutParams.FLAG_NOT_TOUCHABLE);
            // EVENT_WAIT: a missing release, drop, confirmation or read expires the transfer.
            MAIN.postDelayed(timeout, 30000);
            worker.post(() -> {
                if (closed || current != this || input != source) return;
                try { AndroidWindowFrames.exportDrag(socket, id, true, text, -1); }
                catch (IOException error) { failed.accept(error); }
            });
        }

        void released(PointF value) {
            if (value == null) { cancel(); return; }
            if (point != null) return;
            point = value;
            if (gate.release()) route();
        }

        void drop() {
            if (held && gate.request()) route();
        }

        private void route() {
            if (!live()) { cancel(); return; }
            int[] location = new int[2];
            target.getLocationOnScreen(location);
            x = location[0] + target.getWidth() / 2;
            y = location[1] + target.getHeight() / 2;
            inject(2);
        }

        void entered() {
            if (live() && gate.enter()) inject(3);
        }

        void inject(int action) {
            worker.post(() -> {
                if (current != this || input != source) return;
                try {
                    if (source.gesture() != gesture) MAIN.post(this::cancel);
                    else source.pointer(action, x, y);
                } catch (RemoteException error) { failed.accept(error); }
            });
        }

        boolean receive(Activity receiver, DragEvent event) {
            if (!gate.committed() || !live() || payload != null) return false;
            var data = AndroidContentPayload.fromClipData(event.getClipData(), AndroidContentPayload.Origin.DRAG);
            if (data.sensitive || data.truncated) return false;
            if (!data.uriItems.isEmpty()) {
                if (!consent.canTransferFiles()) return false;
                permissions = receiver.requestDragAndDropPermissions(event);
                if (permissions == null) return false;
                for (var item : data.uriItems) {
                    if (!"content".equals(item.uri.getScheme())
                            || receiver.checkUriPermission(item.uri, Process.myPid(), Process.myUid(),
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED)
                        return false;
                }
                // Do not also export an unreviewed alternate text or HTML representation.
                payload = AndroidContentPayload.drag(data.label, data.uriItems, HostedContentFormats.FILES);
            } else {
                if (data.text.isEmpty() || data.text.length() > 65536) return false;
                payload = AndroidContentPayload.text(data.label, data.text, false, AndroidContentPayload.Origin.DRAG);
            }
            return true;
        }

        void unpin() {
            if (!held) return;
            held = false;
            surface.endHeldDrag(release);
            window.addFlags(LayoutParams.FLAG_NOT_TOUCHABLE);
            target.setImageDrawable(null);
        }

        void ended() {
            unpin();
            if (payload == null) cancel();
            else confirm();
        }

        void confirm() {
            if (held || payload == null || confirming || !live() || !host.hasWindowFocus()) return;
            confirming = true;
            String preview = payload.text;
            if (!payload.uriItems.isEmpty()) {
                StringBuilder names = new StringBuilder();
                for (var item : payload.uriItems) names.append(item.uri.getLastPathSegment()).append('\n');
                preview = names.toString();
            }
            consent.confirmDrop(this, grant.app(), R.string.linux_window_export, preview, this::authorized);
        }

        void authorized(boolean allow) {
            if (!allow || !live()) { cancel(); return; }
            if (host instanceof X11Activity x11) {
                var exchange = x11.exchange();
                if (exchange != null) {
                    var owned = permissions;
                    permissions = null;
                    exchange.dropAt(payload, point, owned);
                }
                finish(null);
            } else new Thread(this::copy, "AndroidWindowExport").start();
        }

        void copy() {
            ParcelFileDescriptor result = null;
            try {
                var session = GraphicalSessions.find(consent.sessionId());
                if (session != null && session.ready() && current == this) {
                    String mime = payload.uriItems.isEmpty() ? "text/plain" : HostedContentFormats.FILES;
                    result = session.transfer(grant.context()).offer(payload).open(mime);
                }
            } catch (IOException | RuntimeException error) {
                android.util.Log.w("AndroidWindows", "Cannot export drop", error);
            }
            var owned = result;
            MAIN.post(() -> finish(owned));
        }

        void cancel() { finish(null); }

        void finish(ParcelFileDescriptor result) {
            if (current != this) { dispose(result); return; }
            current = null;
            MAIN.removeCallbacks(timeout);
            unpin();
            consent.dismissDrop(this);
            if (permissions != null) permissions.release();
            if (!worker.post(() -> {
                try {
                    if (closed) return;
                    if (input == source && source.gesture() == gesture) source.blur();
                    AndroidWindowFrames.exportDrag(socket, id, false, payload != null && payload.uriItems.isEmpty(),
                            result != null ? result.getFd() : -1);
                } catch (RemoteException | IOException error) { failed.accept(error); }
                finally { dispose(result); }
            })) dispose(result);
        }
    }

    private static void dispose(ParcelFileDescriptor result) {
        if (result != null) try { result.close(); } catch (IOException ignored) { }
    }
}
