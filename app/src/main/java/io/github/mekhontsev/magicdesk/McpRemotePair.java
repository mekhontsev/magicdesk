package io.github.mekhontsev.magicdesk;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;

/** A single SSH destination and the verifier for an independent MCP credential. */
final class McpRemotePair {
    final String user, host, hostKey;
    final int port, forward;
    private final byte[] verifier;

    McpRemotePair(String invitation) {
        String[] parts = invitation.split(":", -1);
        if (parts.length != 7 || !parts[0].equals("mdssh1")
                || !parts[1].matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}")
                || !parts[2].matches("[a-zA-Z0-9][a-zA-Z0-9.-]{0,252}")
                || !parts[3].matches("[0-9]{1,5}") || !parts[4].matches("[0-9]{1,5}"))
            throw new IllegalArgumentException();
        user = parts[1];
        host = parts[2];
        port = Integer.parseInt(parts[3]);
        forward = Integer.parseInt(parts[4]);
        if (port < 1 || port > 65535 || forward < 1024 || forward > 65535)
            throw new IllegalArgumentException();
        byte[] key = Base64.getDecoder().decode(parts[5]);
        var wire = java.nio.ByteBuffer.wrap(key);
        if (key.length != 51 || wire.getInt() != 11
                || !new String(key, 4, 11, StandardCharsets.US_ASCII).equals("ssh-ed25519")
                || wire.getInt(15) != 32)
            throw new IllegalArgumentException();
        hostKey = "ssh-ed25519 " + parts[5];
        verifier = Base64.getUrlDecoder().decode(parts[6]);
        if (verifier.length != 32 || !Base64.getUrlEncoder().withoutPadding().encodeToString(verifier).equals(parts[6]))
            throw new IllegalArgumentException();
    }

    String endpoint() { return user + "@" + host + ":" + port + " (127.0.0.1:" + forward + ")"; }

    boolean authorized(String header) {
        if (header == null || !header.startsWith("Bearer ") || header.length() != 50) return false;
        try {
            byte[] token = header.substring(7).getBytes(StandardCharsets.UTF_8);
            return MessageDigest.isEqual(verifier, MessageDigest.getInstance("SHA-256").digest(token));
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
