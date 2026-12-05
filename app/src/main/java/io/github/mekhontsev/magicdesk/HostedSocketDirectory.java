package io.github.mekhontsev.magicdesk;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

final class HostedSocketDirectory {
    private HostedSocketDirectory() {}

    static String create(String parent, SecureRandom random) {
        byte[] id = new byte[16];
        random.nextBytes(id);
        return parent + "/" + Base64.getUrlEncoder().withoutPadding().encodeToString(id);
    }

    static String checked(String directory, String longestSuffix) {
        if ((directory + longestSuffix).getBytes(StandardCharsets.UTF_8).length >= 108)
            throw new IllegalArgumentException("Hosted display socket path exceeds the Unix socket path limit");
        return directory;
    }
}
