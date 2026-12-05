package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertTrue;
import java.util.Set;
import org.junit.Test;

public final class DiagnosticsActivityManifestTest {
    @Test public void externalDisplayConfigurationDoesNotRestartSelfTest() throws Exception {
        var activity = TestManifest.component("activity", ".DiagnosticsActivity");
        var handled = Set.of(TestManifest.attribute(activity, "configChanges").split("\\|"));
        assertTrue(handled.containsAll(Set.of("orientation", "screenSize", "smallestScreenSize",
                "keyboard", "keyboardHidden", "navigation", "screenLayout")));
    }
}
