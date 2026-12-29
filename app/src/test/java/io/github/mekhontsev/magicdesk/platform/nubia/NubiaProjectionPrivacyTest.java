package io.github.mekhontsev.magicdesk.platform.nubia;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.List;

import org.junit.Test;

public final class NubiaProjectionPrivacyTest {
    @Test public void acceptsOnlyRecognizedSettings() throws IOException {
        for (Object value : List.of("on", "turn_on", " TRUE ", "enabled", "1", true, 1)) {
            assertTrue(NubiaProjectionPrivacy.parsePrivacyValue(value));
        }
        for (Object value : List.of("off", "turn_off", " FALSE ", "disabled", "0", false, 0)) {
            assertFalse(NubiaProjectionPrivacy.parsePrivacyValue(value));
        }
        for (Object value : new Object[] {null, "", "unknown", -1, 2, 0.0}) {
            assertThrows(IOException.class, () -> NubiaProjectionPrivacy.parsePrivacyValue(value));
        }
    }
}
