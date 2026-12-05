package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.IOException;
import org.junit.Test;

public final class DisplayCaptureSourceTest {
    @Test public void onlyNumericLocalDisplayIdsCanAddressPhysicalCapture() throws Exception {
        String max = "18446744073709551615";
        assertEquals(max, DisplayCaptureSource.physicalIdFromSystem("local:" + max));
        assertEquals(max, DisplayCaptureSource.parse(DisplayCaptureSource.physical(17, max).commandArgument()).physicalDisplayId);
        for (String bad : new String[]{null, "", "local:", "wifi:42", "app-display:42",
                "local:-2", "local:12 wrong", "local:12\n"}) {
            assertThrows(IOException.class, () -> DisplayCaptureSource.physicalIdFromSystem(bad));
        }
    }
}
