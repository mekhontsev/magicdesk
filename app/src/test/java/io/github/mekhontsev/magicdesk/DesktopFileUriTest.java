package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import static org.junit.Assert.*;

public final class DesktopFileUriTest {
    @Test public void pathTokensPreserveIdentityAndRemainUrlSafe() {
        String path = "docs/\ufffd\ud83c\udf10.txt";
        String token = DesktopFileUri.encode(path);
        assertTrue(token.matches("[A-Za-z0-9_-]+"));
        assertEquals(path, DesktopFileUri.decode(token));
        assertEquals("YS9i", DesktopFileUri.encode("a/b"));
    }

    @Test public void invalidTextCannotAliasADifferentPath() {
        assertThrows(IllegalArgumentException.class, () -> DesktopFileUri.encode("a\ud800"));
        assertThrows(IllegalArgumentException.class, () -> DesktopFileUri.decode("_w"));
        assertThrows(IllegalArgumentException.class, () -> DesktopFileUri.decode("YS!9i"));
        assertThrows(IllegalArgumentException.class, () -> DesktopFileUri.decode(""));
    }
}
