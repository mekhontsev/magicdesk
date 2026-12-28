package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static io.github.mekhontsev.magicdesk.WindowLayoutPolicy.*;

/** A named arrangement of open applications. It has no authority to launch or focus them. */
record SavedWindowLayout(Map<AppReference, RelativeWindowBounds> entries) {
    SavedWindowLayout {
        entries = Map.copyOf(entries);
        if (entries.isEmpty()) throw new IllegalArgumentException("no identifiable windows");
    }

    private static Map<AppReference, Window> unique(Workspace workspace, Map<Integer, AppReference> apps) {
        Map<AppReference, Window> windows = new HashMap<>();
        Set<AppReference> seen = new HashSet<>();
        for (var window : workspace.windows()) {
            AppReference app = apps.get(window.taskId());
            if (app == null || app.windowStateKey() == null) continue;
            if (!seen.add(app)) windows.remove(app);
            else if (window.freeform() && !window.concealed() && window.bounds() != null) windows.put(app, window);
        }
        return windows;
    }

    static SavedWindowLayout capture(Workspace workspace, Map<Integer, AppReference> apps) {
        var area = workspace.workArea();
        Map<AppReference, RelativeWindowBounds> entries = new HashMap<>();
        unique(workspace, apps).forEach((app, window) -> {
            var b = window.bounds();
            entries.put(app, RelativeWindowBounds.from(b.left(), b.top(), b.right(), b.bottom(),
                    area.left(), area.top(), area.right(), area.bottom()));
        });
        return new SavedWindowLayout(entries);
    }

    Plan restore(Workspace workspace, Map<Integer, AppReference> apps) {
        var area = workspace.workArea();
        var placements = new ArrayList<Placement>();
        unique(workspace, apps).forEach((app, window) -> {
            var relative = entries.get(app);
            if (relative == null) return;
            var b = relative.resolve(area.left(), area.top(), area.right(), area.bottom());
            placements.add(new Placement(window.taskId(), new Bounds(b[0], b[1], b[2], b[3]), Retention.LAYOUT));
        });
        if (placements.isEmpty()) throw new IllegalArgumentException("no matching open windows");
        // Retain floating origins until the user releases the arrangement.
        return new Plan(placements, new FloatingWindowLayoutPolicy());
    }
}
