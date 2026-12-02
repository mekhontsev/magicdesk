package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class HostedSessionIdsTest {
    private static final int SUN_PATH_LIMIT = 107;

    @Test public void socketPathsFitForLongerPackagesAndSecondaryUsers() {
        final String cache = "/data/user/10/io.github.mekhontsev.magicdesk.adbtest/cache";
        final String x11 = cache + "/x/" + HostedSessionIds.create("x11-") + "/.X11-unix/X65535";
        final String wayland = cache + "/w/" + HostedSessionIds.create("wayland-") + "/wayland-2147483647";
        assertTrue(x11, x11.length() <= SUN_PATH_LIMIT);
        assertTrue(wayland, wayland.length() <= SUN_PATH_LIMIT);
        assertTrue(HostedSessionIds.create("x11-").matches("x11-[0-9a-f]{16}"));
    }
}
