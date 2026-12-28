package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.WindowLayoutPolicy.*;
import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import org.junit.Test;

public class SavedWindowLayoutTest {
    private static final AppReference A = new AppProfile(0, 0).reference(AppLaunchTarget.packageDefault("test.first"));
    private static final AppReference B = new AppProfile(0, 0).reference(AppLaunchTarget.packageDefault("test.second"));
    private static final Bounds AREA = new Bounds(0, 40, 1000, 840);
    private static final Bounds LEFT = new Bounds(0, 40, 500, 840);
    private static final Bounds RIGHT = new Bounds(500, 40, 1000, 840);

    private static Window window(int taskId, Bounds b) { return new Window(taskId, true, false, b, null); }

    @Test public void rebindsOnlyUniqueVisibleWindowsByAppNotTaskNumber() throws Exception {
        var source = new Workspace(2, AREA, List.of(window(1, LEFT), window(2, RIGHT)), 2);
        var layout = SavedWindowLayout.capture(source, Map.of(1, A, 2, B));
        var state = new DesktopStateStore.State();
        state.layouts.put("tools", layout);
        var loaded = DesktopStateStore.decode(DesktopStateStore.encode(state)).layouts.get("tools");
        assertEquals(layout, loaded);
        var target = new Workspace(3, new Bounds(20, 10, 1620, 1010),
                List.of(window(1, AREA), window(9, AREA), window(3, AREA)), 3);
        var plan = loaded.restore(target, Map.of(1, B, 9, A, 3, A));
        assertEquals(List.of(new Placement(1, new Bounds(820, 10, 1620, 1010), Retention.LAYOUT)), plan.placements());
        assertThrows(IllegalArgumentException.class, () -> layout.restore(target, Map.of()));
    }

    @Test public void multipleWindowsAndHiddenTasksCannotBeReassigned() {
        var source = new Workspace(2, AREA, List.of(window(1, LEFT), window(2, RIGHT), window(3, AREA),
                new Window(4, true, true, AREA, null), new Window(5, false, false, AREA, null)), 2);
        assertThrows(IllegalArgumentException.class,
                () -> SavedWindowLayout.capture(source, Map.of(1, A, 2, A, 3, A, 4, B)));
        assertThrows(IllegalArgumentException.class,
                () -> SavedWindowLayout.capture(source, Map.of(4, A, 5, B)));
    }
}
