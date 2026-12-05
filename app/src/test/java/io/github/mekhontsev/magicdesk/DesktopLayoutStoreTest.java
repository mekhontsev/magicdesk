package io.github.mekhontsev.magicdesk;

import org.junit.After;
import org.junit.Test;
import java.util.Map;
import java.util.Set;
import static org.junit.Assert.*;

public final class DesktopLayoutStoreTest {
    @After public void restoreStorage() { DesktopStateStore.useStorageForTests(null); }

    @Test public void oldDirectoryResultCannotRemoveNewOrMovedItemsOrReplaceAUserPlacement() {
        DesktopStateStore.useStorageForTests(new DesktopStateStore.Storage() {
            String encoded = "";
            public String read() { return encoded; }
            public void write(String next) { encoded=next; }
        });
        var origin = new GlobalDesktopPlacement(0, 0, 1, 1);
        var moved = new GlobalDesktopPlacement(90, 90, 2, 2);
        String missing = DesktopLayoutStore.fileItemId("missing");
        String changed = DesktopLayoutStore.fileItemId("changed");
        String added = DesktopLayoutStore.fileItemId("added");
        String present = DesktopLayoutStore.fileItemId("present");
        String widget = "widget:4";
        DesktopLayoutStore.rememberDefaults(Map.of(missing,origin, changed,origin, present,origin, widget,origin));
        var observed = DesktopLayoutStore.snapshot();
        assertTrue(DesktopLayoutStore.put(changed, moved));
        assertTrue(DesktopLayoutStore.put(added, moved));
        DesktopLayoutStore.rememberDefaults(Map.of(added, origin));
        DesktopLayoutStore.pruneMissingFiles(observed, Set.of(present));
        assertEquals(Map.of(changed,moved, added,moved, present,origin, widget,origin), DesktopLayoutStore.snapshot());
    }
}
