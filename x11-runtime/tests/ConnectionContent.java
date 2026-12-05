package io.github.mekhontsev.magicdesk.x11;

import android.os.Handler;
import android.os.ParcelFileDescriptor;
import io.github.mekhontsev.magicdesk.hosted.HostedDataSource;
import io.github.mekhontsev.magicdesk.hosted.HostedRenderer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** On-device ART fixture; both peers speak through the production session's real socket. */
public final class ConnectionContent {
    private static int queued(ParcelFileDescriptor peer) throws Exception {
        try (var stream = new ParcelFileDescriptor.AutoCloseInputStream(peer.dup())) {
            return stream.available();
        }
    }

    public static void main(String[] args) {
        try { run(); }
        catch (Throwable failure) { failure.printStackTrace(System.err); System.exit(1); }
    }

    private static void run() throws Exception {
        var selection = new AtomicReference<X11DataExchange.Offer>();
        var listener = new X11Session.Listener() {
            public void onFrame(X11Session.Output o, int w, int h, boolean available) {}
            public void onDisconnected() {}
            public void onDataOffer(X11DataExchange.Offer offer) { selection.set(offer); }
        };
        var a = ParcelFileDescriptor.createSocketPair();
        var b = ParcelFileDescriptor.createSocketPair();
        try (var first = a[1]; var second = b[1]; var session = new X11Session(HostedRenderer.SOFTWARE, Runnable::run, listener)) {
            session.connect(a[0]);
            int handshake = queued(first);
            if (handshake <= 0) throw new AssertionError("No connection handshake");
            var old = session.dataExchange();
            old.receive(X11DataExchange.OFFER, 0, 0, 7, 0, 0, 0, 0, "",
                    HostedDataSource.bytes("text/plain".getBytes(StandardCharsets.US_ASCII)));
            var offer = selection.get();
            if (offer == null) throw new AssertionError("Offer not delivered");

            // Arrange replacement ahead of an already accepted send, without a scheduling delay.
            var field = X11Session.class.getDeclaredField("handler");
            field.setAccessible(true);
            var owner = (Handler)field.get(session);
            var release = new CountDownLatch(1);
            var replaced = new CompletableFuture<Void>();
            owner.post(() -> {
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Replacement not released");
                    session.connect(b[0]);
                    replaced.complete(null);
                } catch (Throwable e) { replaced.completeExceptionally(e); }
            });
            try { old.clipboardActive(false); } finally { release.countDown(); }
            replaced.get(5, TimeUnit.SECONDS);
            fence(owner);
            int received = queued(second);
            if (received != handshake) throw new AssertionError("Old command reached replacement peer: "
                    + received + " bytes vs " + handshake + " expected");
            try (var unused = offer.open("text/plain")) {
                throw new AssertionError("Old offer survived replacement");
            } catch (IOException expected) { }
            var current = session.dataExchange();
            current.clipboardActive(false);
            fence(owner);
            if (queued(second) <= handshake) throw new AssertionError("Current command not delivered");
            System.out.println("Old command and offer rejected; replacement peer received its own command");
        } finally {
            a[0].close();
            b[0].close();
        }
    }

    private static void fence(Handler owner) throws Exception {
        var drained = new CompletableFuture<Void>();
        if (!owner.post(() -> drained.complete(null))) throw new AssertionError("Session closed");
        drained.get(5, TimeUnit.SECONDS);
    }
}
