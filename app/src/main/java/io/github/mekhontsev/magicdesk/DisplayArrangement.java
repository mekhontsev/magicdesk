package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Relative placement of displays in one global pixel plane, like a desktop OS display
 * arrangement. Keys are stable display profile keys; runtime display IDs never enter it.
 * Displays share an edge only when they touch along a segment longer than zero, so
 * diagonal corners never connect.
 */
final class DisplayArrangement {
    enum Edge { LEFT, TOP, RIGHT, BOTTOM }

    record Size(String key, int width, int height) { }

    record Position(int x, int y) { }

    record Screen(String key, int x, int y, int width, int height) {
        int right() { return x + width; }
        int bottom() { return y + height; }

        boolean overlaps(final Screen other) {
            return x < other.right() && other.x < right() && y < other.bottom() && other.y < bottom();
        }
    }

    /** A segment of one display's edge, in that display's local pixels, touching a neighbor. */
    record Span(Edge edge, int start, int end, String neighbor) {
        boolean contains(final int along) { return along >= start && along < end; }
    }

    /** Where a pointer leaving through an edge enters the neighboring display. */
    record Crossing(String key, Edge arrivalEdge, int x, int y) { }

    private final Map<String, Screen> mScreens;

    private DisplayArrangement(final Map<String, Screen> screens) {
        mScreens = Collections.unmodifiableMap(screens);
    }

    static DisplayArrangement of(final List<Screen> screens) {
        final Map<String, Screen> map = new LinkedHashMap<>();
        for (final Screen screen : screens) map.put(screen.key(), screen);
        return new DisplayArrangement(map);
    }

    /**
     * Applies saved positions to the live displays. A display without a saved position, or
     * whose saved rectangle now overlaps an already placed display (for example after a
     * resolution change), is appended to the right of the arrangement, top aligned.
     */
    static DisplayArrangement resolve(final List<Size> live, final Map<String, Position> saved) {
        final Map<String, Screen> placed = new LinkedHashMap<>();
        final List<Size> pending = new ArrayList<>();
        for (final Size size : live) {
            final Position position = saved.get(size.key());
            if (position == null) {
                pending.add(size);
                continue;
            }
            final Screen screen = new Screen(size.key(), position.x(), position.y(),
                    size.width(), size.height());
            if (placed.values().stream().anyMatch(screen::overlaps)) {
                pending.add(size);
            } else {
                placed.put(size.key(), screen);
            }
        }
        for (final Size size : pending) {
            int x = 0;
            int y = 0;
            if (!placed.isEmpty()) {
                x = Integer.MIN_VALUE;
                y = Integer.MAX_VALUE;
                for (final Screen screen : placed.values()) {
                    x = Math.max(x, screen.right());
                    y = Math.min(y, screen.y());
                }
            }
            placed.put(size.key(), new Screen(size.key(), x, y, size.width(), size.height()));
        }
        final Map<String, Screen> ordered = new LinkedHashMap<>();
        for (final Size size : live) ordered.put(size.key(), placed.get(size.key()));
        return new DisplayArrangement(ordered);
    }

    Screen screen(final String key) {
        return mScreens.get(key);
    }

    List<Screen> screens() {
        return List.copyOf(mScreens.values());
    }

    Map<String, Position> positions() {
        final Map<String, Position> result = new LinkedHashMap<>();
        for (final Screen screen : mScreens.values()) {
            result.put(screen.key(), new Position(screen.x(), screen.y()));
        }
        return result;
    }

    /** Edge segments of {@code key} that touch another display. */
    List<Span> spans(final String key) {
        final Screen a = mScreens.get(key);
        final List<Span> spans = new ArrayList<>();
        if (a == null) return spans;
        for (final Screen b : mScreens.values()) {
            if (b.key().equals(key)) continue;
            final int verticalStart = Math.max(a.y(), b.y());
            final int verticalEnd = Math.min(a.bottom(), b.bottom());
            if (verticalEnd > verticalStart) {
                if (a.right() == b.x()) {
                    spans.add(new Span(Edge.RIGHT, verticalStart - a.y(), verticalEnd - a.y(), b.key()));
                } else if (b.right() == a.x()) {
                    spans.add(new Span(Edge.LEFT, verticalStart - a.y(), verticalEnd - a.y(), b.key()));
                }
            }
            final int horizontalStart = Math.max(a.x(), b.x());
            final int horizontalEnd = Math.min(a.right(), b.right());
            if (horizontalEnd > horizontalStart) {
                if (a.bottom() == b.y()) {
                    spans.add(new Span(Edge.BOTTOM, horizontalStart - a.x(), horizontalEnd - a.x(), b.key()));
                } else if (b.bottom() == a.y()) {
                    spans.add(new Span(Edge.TOP, horizontalStart - a.x(), horizontalEnd - a.x(), b.key()));
                }
            }
        }
        return spans;
    }

    /**
     * Maps a pointer leaving {@code key} through {@code edge} at local coordinate {@code along}
     * (y for LEFT/RIGHT, x for TOP/BOTTOM) to its entry point on the neighbor, or null.
     */
    Crossing cross(final String key, final Edge edge, final int along) {
        final Screen a = mScreens.get(key);
        if (a == null) return null;
        for (final Span span : spans(key)) {
            if (span.edge() != edge || !span.contains(along)) continue;
            final Screen b = mScreens.get(span.neighbor());
            return switch (edge) {
                case RIGHT -> new Crossing(b.key(), Edge.LEFT, 0, a.y() + along - b.y());
                case LEFT -> new Crossing(b.key(), Edge.RIGHT, b.width() - 1, a.y() + along - b.y());
                case BOTTOM -> new Crossing(b.key(), Edge.TOP, a.x() + along - b.x(), 0);
                case TOP -> new Crossing(b.key(), Edge.BOTTOM, a.x() + along - b.x(), b.height() - 1);
            };
        }
        return null;
    }

    /**
     * Places {@code key} as close as possible to the proposed origin while touching at least
     * one other display along an edge and overlapping none. Edges within {@code alignSnap}
     * pixels of a neighbor's matching edge align exactly.
     */
    DisplayArrangement place(final String key, final int proposedX, final int proposedY,
            final int alignSnap) {
        final Screen moving = mScreens.get(key);
        if (moving == null || mScreens.size() < 2) return this;
        final List<Screen> others = new ArrayList<>();
        for (final Screen screen : mScreens.values()) if (!screen.key().equals(key)) others.add(screen);
        Screen best = null;
        long bestDistance = Long.MAX_VALUE;
        for (final Screen other : others) {
            for (final Edge side : Edge.values()) {
                final Screen candidate = adjacent(moving, other, side, proposedX, proposedY, alignSnap);
                if (candidate == null || others.stream().anyMatch(candidate::overlaps)) continue;
                final long dx = candidate.x() - proposedX;
                final long dy = candidate.y() - proposedY;
                final long distance = dx * dx + dy * dy;
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = candidate;
                }
            }
        }
        if (best == null) return this;
        final Map<String, Screen> next = new LinkedHashMap<>(mScreens);
        next.put(key, best);
        return new DisplayArrangement(next);
    }

    private static Screen adjacent(final Screen moving, final Screen other, final Edge side,
            final int proposedX, final int proposedY, final int alignSnap) {
        final int w = moving.width();
        final int h = moving.height();
        switch (side) {
            case LEFT, RIGHT -> {
                final int x = side == Edge.RIGHT ? other.right() : other.x() - w;
                int y = clamp(proposedY, other.y() - h + 1, other.bottom() - 1);
                y = snap(y, alignSnap, other.y(), other.bottom() - h, other.y() + (other.height() - h) / 2);
                return new Screen(moving.key(), x, y, w, h);
            }
            default -> {
                final int y = side == Edge.BOTTOM ? other.bottom() : other.y() - h;
                int x = clamp(proposedX, other.x() - w + 1, other.right() - 1);
                x = snap(x, alignSnap, other.x(), other.right() - w, other.x() + (other.width() - w) / 2);
                return new Screen(moving.key(), x, y, w, h);
            }
        }
    }

    private static int snap(final int value, final int threshold, final int... targets) {
        int best = value;
        int bestDistance = threshold + 1;
        for (final int target : targets) {
            final int distance = Math.abs(value - target);
            if (distance <= threshold && distance < bestDistance) {
                best = target;
                bestDistance = distance;
            }
        }
        return best;
    }

    private static int clamp(final int value, final int min, final int max) {
        return Math.max(min, Math.min(max, value));
    }
}
