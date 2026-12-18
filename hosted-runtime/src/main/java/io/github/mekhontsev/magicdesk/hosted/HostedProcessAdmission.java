package io.github.mekhontsev.magicdesk.hosted;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import io.github.mekhontsev.magicdesk.Hex;
import java.util.concurrent.atomic.AtomicBoolean;

/** A one-shot transfer or a multi-phase server handshake. Routing is never authentication. */
public final class HostedProcessAdmission {
    public final String token;
    private final int uid;
    private final byte[] expected;
    private final boolean single;
    private final AtomicBoolean closed = new AtomicBoolean();

    public static HostedProcessAdmission transfer(int uid) {
        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);
        return new HostedProcessAdmission(uid, Hex.encode(nonce), true);
    }

    public static HostedProcessAdmission server(int uid, String token) {
        return new HostedProcessAdmission(uid, token, false);
    }

    private HostedProcessAdmission(int uid, String token, boolean single) {
        if (uid < 0 || token == null || token.isEmpty()) throw new IllegalArgumentException("Missing process identity");
        this.uid = uid;
        this.token = token;
        this.expected = token.getBytes(StandardCharsets.UTF_8);
        this.single = single;
    }

    boolean routes(String nonce) {
        return !closed.get() && nonce != null && nonce.length() == token.length()
                && MessageDigest.isEqual(expected, nonce.getBytes(StandardCharsets.UTF_8));
    }

    boolean expects(int peerUid) {
        return peerUid == uid && !closed.get();
    }

    boolean accept(int peerUid, String nonce) {
        return expects(peerUid) && routes(nonce) && (!single || closed.compareAndSet(false, true));
    }

    void close() { closed.set(true); }
}
