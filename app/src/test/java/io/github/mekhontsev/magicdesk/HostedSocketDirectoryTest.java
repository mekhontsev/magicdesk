package io.github.mekhontsev.magicdesk;

import java.security.SecureRandom;
import org.junit.Test;
import static org.junit.Assert.*;

public final class HostedSocketDirectoryTest {
    @Test public void pathsUseAll128RandomBitsAndReserveTheTerminator() {
        String parent = "/data/user/10/io.github.mekhontsev.magicdesk.examplebuild/cache/w";
        String path = HostedSocketDirectory.create(parent, new SecureRandom());
        assertTrue(path.substring(parent.length() + 1).matches("[A-Za-z0-9_-]{22}"));
        assertEquals(path, HostedSocketDirectory.checked(path, "/wayland-2147483647"));
        assertThrows(IllegalArgumentException.class, () -> HostedSocketDirectory.checked(path + "\u00e9", "/wayland-2147483647"));
        assertEquals(path, HostedSocketDirectory.checked(path, "/wayland-0"));
    }
    @Test public void x11ChecksTheSelectedTemporaryDirectoryEvenWhenSeparateFromRuntime() {
        String suffix = "/.X11-unix/X65535";
        String exact = "/" + "x".repeat(106 - suffix.length());
        assertEquals(exact, HostedSocketDirectory.checked(exact, suffix));
        assertThrows(IllegalArgumentException.class, () -> HostedSocketDirectory.checked(exact + "a", suffix));
    }
}
