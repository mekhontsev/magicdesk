package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Per-workspace tiling. Android's observed geometry, not command completion, confirms a split. */
final class TiledWindowLayoutPolicy implements WindowLayoutPolicy {
    private final Bounds area;
    // Slots survive a temporary absence. Tiles are the projection on visible windows.
    private final Map<Integer, Bounds> slots;
    private final Map<Integer, Bounds> tiles;
    private final boolean confirmed;

    TiledWindowLayoutPolicy() {
        this(null, Map.of(), Map.of(), false);
    }

    private TiledWindowLayoutPolicy(Bounds area, Map<Integer, Bounds> slots,
            Map<Integer, Bounds> tiles, boolean confirmed) {
        this.area = area;
        this.slots = slots;
        this.tiles = tiles;
        this.confirmed = confirmed;
    }

    @Override public Plan plan(Workspace workspace, Request request) {
        return switch (request.event()) {
            case RELEASE -> new FloatingWindowLayoutPolicy().plan(workspace, request);
            case REVEAL -> {
                workspace.requireWindow(request.taskId());
                yield Plan.EMPTY;
            }
            case PLACE -> new Plan(List.of(request.placement()));
            case OBSERVE -> observe(workspace);
        };
    }

    private Plan observe(Workspace workspace) {
        var current = new LinkedHashMap<Integer, Window>();
        var participating = new LinkedHashSet<Integer>();
        for (Window window : workspace.windows()) {
            if (window.manual()) continue;
            if (window.freeform() && !window.concealed() && window.bounds() != null) {
                current.put(window.taskId(), window);
            } else if (!slots.containsKey(window.taskId())) continue;
            participating.add(window.taskId());
        }
        boolean rebuild = !workspace.workArea().equals(area) || !participating.equals(slots.keySet());
        if (rebuild || !current.keySet().equals(tiles.keySet())) {
            // Focus changes reorder TaskInfo. Keep surviving occupants in their previous slots.
            var order = new LinkedHashSet<>(slots.keySet());
            order.retainAll(participating);
            order.addAll(participating);
            var nextSlots = rebuild ? grid(workspace.workArea(), List.copyOf(order)) : slots;
            order.retainAll(current.keySet());
            var visible = order.size() == nextSlots.size()
                    ? nextSlots : grid(workspace.workArea(), List.copyOf(order));
            return place(workspace.workArea(), current, nextSlots, visible);
        }
        Window changed = null;
        for (Window window : current.values()) {
            if (window.bounds().equals(tiles.get(window.taskId()))) continue;
            // A constrained or partially observed batch must not feed back into a new resize.
            if (!confirmed || changed != null) return Plan.EMPTY;
            changed = window;
        }
        if (changed == null) {
            if (confirmed) return Plan.EMPTY;
            return new Plan(List.of(), new TiledWindowLayoutPolicy(area, slots, tiles, true));
        }
        var resized = moveDivider(changed.taskId(), changed.bounds());
        return resized == null ? Plan.EMPTY
                : place(area, current, tiles.size() == slots.size() ? resized : slots, resized);
    }

    private static Plan place(Bounds area, Map<Integer, Window> current,
            Map<Integer, Bounds> slots, Map<Integer, Bounds> grid) {
        List<Placement> placements = new ArrayList<>();
        for (var entry : grid.entrySet()) {
            Window window = current.get(entry.getKey());
            if (!entry.getValue().equals(window.bounds()) || window.floatingBounds() == null) {
                placements.add(new Placement(window.taskId(), entry.getValue(), Retention.LAYOUT));
            }
        }
        return new Plan(placements, new TiledWindowLayoutPolicy(area, slots, grid, placements.isEmpty()));
    }

    private static Map<Integer, Bounds> grid(Bounds area, List<Integer> ids) {
        var result = new LinkedHashMap<Integer, Bounds>();
        boolean portrait = area.bottom() - area.top() > area.right() - area.left();
        int columns = (int) Math.ceil(Math.sqrt(ids.size()));
        int next = 0;
        for (int column = 0; column < columns; column++) {
            int rows = (ids.size() - next) / (columns - column);
            for (int row = 0; row < rows; row++) {
                int x = portrait ? row : column, y = portrait ? column : row;
                int nx = portrait ? rows : columns, ny = portrait ? columns : rows;
                result.put(ids.get(next++), new Bounds(
                        split(area.left(), area.right(), x, nx), split(area.top(), area.bottom(), y, ny),
                        split(area.left(), area.right(), x + 1, nx), split(area.top(), area.bottom(), y + 1, ny)));
            }
        }
        return result;
    }

    private static int split(int start, int end, int index, int count) {
        return start + (int) ((long) (end - start) * index / count);
    }

    // Follow a single internal edge through T-junctions, but not through a corner.
    private Map<Integer, Bounds> moveDivider(int id, Bounds actual) {
        Bounds old = tiles.get(id);
        int before = 0, after = 0;
        boolean vertical = false, found = false;
        for (int edge = 0; edge < 4; edge++) {
            if (edge(old, edge) == edge(actual, edge)) continue;
            if (found || edge(old, edge) == edge(area, edge)) return null;
            found = true;
            vertical = edge < 2;
            before = edge(old, edge);
            after = edge(actual, edge);
        }
        if (!found) return null;
        int low = vertical ? old.top() : old.left(), high = vertical ? old.bottom() : old.right();
        var result = new LinkedHashMap<>(tiles);
        boolean extended;
        do {
            extended = false;
            for (var entry : result.entrySet()) {
                Bounds b = entry.getValue();
                int start = vertical ? b.top() : b.left(), end = vertical ? b.bottom() : b.right();
                if (end <= low || start >= high) continue;
                int left = vertical ? b.left() : b.top(), right = vertical ? b.right() : b.bottom();
                if (left == before) left = after;
                else if (right == before) right = after;
                else continue;
                if (left >= right) return null;
                entry.setValue(vertical ? new Bounds(left, start, right, end) : new Bounds(start, left, end, right));
                extended |= start < low || end > high;
                low = Math.min(low, start);
                high = Math.max(high, end);
            }
        } while (extended);
        return result;
    }

    private static int edge(Bounds bounds, int index) {
        return switch (index) {
            case 0 -> bounds.left();
            case 1 -> bounds.right();
            case 2 -> bounds.top();
            default -> bounds.bottom();
        };
    }
}
