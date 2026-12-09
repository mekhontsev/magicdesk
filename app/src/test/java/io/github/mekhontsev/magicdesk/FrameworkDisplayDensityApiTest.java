package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import org.junit.Test;

public final class FrameworkDisplayDensityApiTest {
    public static final class Windows {
        int base = 160, physical = 160, target = -1, user, writes, clears, reads;
        boolean ignore;
        public int getInitialDisplayDensity(int display) { return display == 7 ? physical : -1; }
        public int getBaseDisplayDensity(int display) { reads++; return display == 7 ? base : -1; }
        public void setForcedDisplayDensityForUser(int display, int value, int user) {
            target = display; this.user = user; writes++; if (!ignore) base = value;
        }
        public void clearForcedDisplayDensityForUser(int display, int user) {
            target = display; this.user = user; clears++; if (!ignore) base = physical;
        }
    }

    @Test public void equalToNativeIsAValidExplicitSettingButResetStillClearsIt() throws Exception {
        Windows wm = new Windows();
        var api = new FrameworkDisplayDensityApi(wm, Windows.class);
        api.apply(7, 160);
        assertEquals(1, wm.writes);
        assertEquals(7, wm.target);
        assertEquals(-2, wm.user);
        assertEquals(1, wm.reads);
        api.apply(7, 0);
        assertEquals(1, wm.clears);
        assertEquals(2, wm.reads);
        api.apply(7, 240);
        assertEquals(240, api.read(7));
        api.apply(7, 0);
        assertEquals(160, api.read(7));
    }

    @Test public void phoneJournalDistinguishesSystemFromAnExplicitEqualDensity() {
        assertEquals(0, FrameworkDisplayDensityApi.savedOverride(null, 420, 420));
        assertEquals(420, FrameworkDisplayDensityApi.savedOverride("420", 420, 420));
        assertEquals(356, FrameworkDisplayDensityApi.savedOverride("356", 356, 420));
        assertThrows(IllegalStateException.class, () -> FrameworkDisplayDensityApi.savedOverride("", 356, 420));
    }

    @Test public void missingDisplayInvalidValueOrIgnoredWriteCannotConfirmSuccess() throws Exception {
        Windows wm = new Windows();
        var api = new FrameworkDisplayDensityApi(wm, Windows.class);
        assertThrows(IllegalStateException.class, () -> api.read(8));
        assertThrows(IllegalStateException.class, () -> api.apply(8, 0));
        assertThrows(IllegalArgumentException.class, () -> api.apply(7, -1));
        assertThrows(IllegalArgumentException.class, () -> api.apply(7, 71));
        assertThrows(IllegalArgumentException.class, () -> api.apply(-1, 160));
        assertEquals(0, wm.writes + wm.clears);
        wm.ignore = true;
        assertThrows(IllegalStateException.class, () -> api.apply(7, 240));
        wm.base = 240;
        assertThrows(IllegalStateException.class, () -> api.apply(7, 0));
    }
}
