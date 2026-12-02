package io.github.mekhontsev.magicdesk;

import java.security.SecureRandom;

/**
 * Identifiers for hosted display sessions. Each becomes a directory under the app cache, and the
 * X11/Wayland sockets inside it must fit sun_path (107 bytes); a full UUID left too little room for
 * longer package names or secondary-user paths.
 */
final class HostedSessionIds {
    private static final SecureRandom RANDOM = new SecureRandom();

    private HostedSessionIds() { }

    /** {@code prefix} followed by 64 random bits as 16 lowercase hex digits. */
    static String create(String prefix) {
        return prefix + String.format(java.util.Locale.ROOT, "%016x", RANDOM.nextLong());
    }
}
