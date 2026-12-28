package io.github.mekhontsev.magicdesk.wayland;

import static org.junit.Assert.assertEquals;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class DedicatedWindowStateTest {
    private final List<String> replies = new ArrayList<>();
    private final IWaylandServer server = new IWaylandServer.Default() {
        @Override public void confirmFullscreen(long window, long serial, boolean actual) {
            replies.add("full:" + window + ":" + serial + ":" + actual);
        }
        @Override public void confirmMaximized(long window, long serial, boolean actual) {
            replies.add("max:" + window + ":" + serial + ":" + actual);
        }
    };

    private WaylandSession.Window state(boolean mapped, long full, boolean fullscreen, long max, boolean maximized) {
        return new WaylandSession.Window(8, 0, "", "", mapped, 800, 600, null,
                full, fullscreen, max, maximized, null);
    }

    @Test public void answersEachMappedRevisionOncePerOutput() throws Exception {
        var output = new DedicatedWindowState();
        output.apply(null, server);
        output.apply(state(true, 0, false, 0, false), server);
        output.apply(state(false, 1, true, 0, false), server);
        assertEquals(List.of(), replies);

        var initial = state(true, 1, true, 0, false);
        output.apply(initial, server);
        output.apply(initial, server);
        output.apply(state(true, 1, true, 1, true), server);
        output.apply(state(true, 2, false, 1, true), server);
        var restored = state(true, 2, false, 2, false);
        output.apply(restored, server);
        assertEquals(List.of("full:8:1:true", "max:8:1:true", "full:8:2:false", "max:8:2:false"), replies);

        replies.clear();
        new DedicatedWindowState().apply(restored, server);
        assertEquals(List.of("full:8:2:false", "max:8:2:false"), replies);
    }
}
