package io.github.mekhontsev.magicdesk;

import java.util.Objects;

/** Shell placement policy; Views supply measured sizes, never final window coordinates. */
sealed interface ShellPanelPlacement {
    ShellSurface.Placement resolve(ShellLayout.Snapshot layout);

    default boolean hasMappedOwner(final ShellLayout.Snapshot layout) {
        final String owner = this instanceof OwnedPopup popup ? popup.owner()
                : this instanceof BesideSurface beside ? beside.owner()
                : this instanceof BesideControl control ? control.owner() : null;
        if (owner == null) return true;
        final var surface = layout.surfaces().get(owner);
        return surface != null && surface.request().mapped();
    }

    default ShellPanelPlacement ownedBy(final ShellLayout.Surface owner) {
        return this instanceof Popup popup
                ? new OwnedPopup(owner.request().id(), owner.content(), popup) : this;
    }

    record OwnedPopup(String owner, ShellBounds initialOwner, Popup popup) implements ShellPanelPlacement {
        public OwnedPopup {
            Objects.requireNonNull(owner);
            Objects.requireNonNull(initialOwner);
            Objects.requireNonNull(popup);
        }

        @Override public ShellSurface.Placement resolve(final ShellLayout.Snapshot layout) {
            final var surface = layout.surfaces().get(owner);
            if (surface == null || !surface.request().mapped()) {
                throw new IllegalStateException("Popup owner is not mapped in this layout scope");
            }
            return popup.resolveAt(layout, (long) surface.content().left() - initialOwner.left(),
                    (long) surface.content().top() - initialOwner.top());
        }
    }

    record Anchored(int width, int height, int anchors, ShellSurface.Margins margins)
            implements ShellPanelPlacement {
        public Anchored {
            if (width < 1 || height < 1) throw new IllegalArgumentException("Empty panel");
            Objects.requireNonNull(margins);
        }

        @Override public ShellSurface.Placement resolve(final ShellLayout.Snapshot layout) {
            return new ShellSurface.Placement(ShellSurface.Reference.PANEL,
                    anchors, width, height, margins);
        }
    }

    /** Follows the inward side of a live panel on any output edge. */
    record BesideSurface(String owner, ShellPanel.Edge edge, int width, int height,
            boolean endAligned, int inset, int gap)
            implements ShellPanelPlacement {
        public BesideSurface {
            Objects.requireNonNull(owner);
            Objects.requireNonNull(edge);
            if (width < 1 || height < 1 || inset < 0 || gap < 0) throw new IllegalArgumentException("Invalid panel anchor");
        }
        @Override public ShellSurface.Placement resolve(ShellLayout.Snapshot layout) {
            final var surface = layout.surfaces().get(owner);
            if (surface == null || !surface.request().mapped()) throw new IllegalStateException("Panel owner is not mapped");
            final var bounds = surface.content();
            final var liveEdge = liveEdge(surface, edge);
            final int offset = Math.min(inset, (liveEdge.vertical() ? bounds.height() : bounds.width()) / 2);
            final int along = liveEdge.vertical()
                    ? endAligned ? bounds.bottom() - offset : bounds.top() + offset
                    : endAligned ? bounds.right() - offset : bounds.left() + offset;
            final int x = switch (liveEdge) {
                case TOP, BOTTOM -> along;
                case LEFT -> bounds.right();
                case RIGHT -> bounds.left();
            };
            final int y = switch (liveEdge) {
                case TOP -> bounds.bottom();
                case BOTTOM -> bounds.top();
                case LEFT, RIGHT -> along;
            };
            final var direction = endAligned ? Popup.Direction.BEFORE : Popup.Direction.AFTER;
            return new Popup(new ShellBounds(x, y, x, y), width, height,
                    liveEdge.vertical() ? liveEdge == ShellPanel.Edge.LEFT ? Popup.Direction.AFTER : Popup.Direction.BEFORE : direction,
                    liveEdge.vertical() ? direction : liveEdge == ShellPanel.Edge.TOP ? Popup.Direction.AFTER : Popup.Direction.BEFORE,
                    liveEdge.vertical() ? gap : 0, liveEdge.vertical() ? 0 : gap, 0, false).resolve(layout);
        }
    }

    /**
     * Opens inward from the panel that holds a control and is centered on that control along the
     * panel: a top bar drops down, a bottom bar opens upward and a side bar opens sideways. Near an
     * end of the panel area it stops {@code gap} inside that end. The control moves with its panel.
     */
    record BesideControl(String owner, ShellPanel.Edge edge, ShellBounds initialOwner, ShellBounds control,
            int width, int height, int gap) implements ShellPanelPlacement {
        public BesideControl {
            Objects.requireNonNull(owner);
            Objects.requireNonNull(edge);
            Objects.requireNonNull(initialOwner);
            Objects.requireNonNull(control);
            if (width < 1 || height < 1 || gap < 0) throw new IllegalArgumentException("Invalid control anchor");
        }

        @Override public ShellSurface.Placement resolve(final ShellLayout.Snapshot layout) {
            final var surface = layout.surfaces().get(owner);
            if (surface == null || !surface.request().mapped()) throw new IllegalStateException("Panel owner is not mapped");
            final ShellBounds bounds = surface.content();
            final ShellPanel.Edge live = liveEdge(surface, edge);
            final ShellBounds area = layout.panelArea();
            final long dx = (long) bounds.left() - initialOwner.left();
            final long dy = (long) bounds.top() - initialOwner.top();
            final int left = clamp(control.left() + dx), right = clamp(control.right() + dx);
            final int top = clamp(control.top() + dy), bottom = clamp(control.bottom() + dy);
            final ShellBounds anchor;
            final Popup.Direction horizontal, vertical;
            if (live.vertical()) {
                final int x = live == ShellPanel.Edge.LEFT ? bounds.right() : bounds.left();
                anchor = new ShellBounds(x, top, x, bottom);
                horizontal = live == ShellPanel.Edge.LEFT ? Popup.Direction.AFTER : Popup.Direction.BEFORE;
                vertical = Popup.Direction.CENTER;
            } else {
                final int y = live == ShellPanel.Edge.TOP ? bounds.bottom() : bounds.top();
                anchor = new ShellBounds(left, y, right, y);
                horizontal = Popup.Direction.CENTER;
                vertical = live == ShellPanel.Edge.TOP ? Popup.Direction.AFTER : Popup.Direction.BEFORE;
            }
            return new Popup(anchor, width, height, horizontal, vertical,
                    live.vertical() ? gap : 0, live.vertical() ? 0 : gap, gap, false).resolve(layout);
        }

        private static int clamp(final long value) {
            return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, value));
        }
    }

    /** A retained native panel can move to another edge during a live appearance update. */
    private static ShellPanel.Edge liveEdge(final ShellLayout.Surface surface, final ShellPanel.Edge fallback) {
        return surface.request().reservations().stream()
                .filter(value -> value.origin() == ShellReservation.Origin.PLACEMENT)
                .map(value -> switch (value.edge()) {
                    case TOP -> ShellPanel.Edge.TOP;
                    case BOTTOM -> ShellPanel.Edge.BOTTOM;
                    case LEFT -> ShellPanel.Edge.LEFT;
                    case RIGHT -> ShellPanel.Edge.RIGHT;
                }).findFirst().orElse(fallback);
    }

    /**
     * Anchor is in scope coordinates; direction selects which side each axis grows toward, or
     * centers that axis on the anchor without a gap or flip.
     */
    record Popup(ShellBounds anchor, int width, int height, Direction horizontal,
            Direction vertical, int gapX, int gapY, int margin, boolean flip)
            implements ShellPanelPlacement {
        enum Direction { BEFORE, AFTER, CENTER }

        public Popup {
            Objects.requireNonNull(anchor);
            Objects.requireNonNull(horizontal);
            Objects.requireNonNull(vertical);
            if (width < 1 || height < 1 || gapX < 0 || gapY < 0 || margin < 0) {
                throw new IllegalArgumentException("Invalid popup placement");
            }
        }

        @Override public ShellSurface.Placement resolve(final ShellLayout.Snapshot layout) {
            return resolveAt(layout, 0, 0);
        }

        private ShellSurface.Placement resolveAt(final ShellLayout.Snapshot layout,
                final long offsetX, final long offsetY) {
            final ShellBounds area = layout.panelArea();
            final int insetX = Math.min(margin, (area.width() - 1) / 2);
            final int insetY = Math.min(margin, (area.height() - 1) / 2);
            final int w = Math.min(width, area.width() - 2 * insetX);
            final int h = Math.min(height, area.height() - 2 * insetY);
            final int x = position(area.left() + insetX, area.right() - insetX,
                    anchor.left() + offsetX, anchor.right() + offsetX, w, horizontal, gapX, flip);
            final int y = position(area.top() + insetY, area.bottom() - insetY,
                    anchor.top() + offsetY, anchor.bottom() + offsetY, h, vertical, gapY, flip);
            return new ShellSurface.Placement(ShellSurface.Reference.OUTPUT,
                    ShellSurface.LEFT | ShellSurface.TOP, w, h,
                    new ShellSurface.Margins(x - layout.output().left(),
                            y - layout.output().top(), 0, 0));
        }

        private static int position(final int start, final int end,
                final long anchorStart, final long anchorEnd, final int size,
                final Direction direction, final int gap, final boolean flip) {
            final long before = anchorStart - gap - size;
            final long after = anchorEnd + gap;
            long position = switch (direction) {
                case BEFORE -> before;
                case AFTER -> after;
                case CENTER -> Math.floorDiv(anchorStart + anchorEnd - size, 2L);
            };
            if (flip && direction != Direction.CENTER && (position < start || position + size > end)) {
                final long alternative = direction == Direction.BEFORE ? after : before;
                if (alternative >= start && alternative + size <= end) position = alternative;
            }
            return (int) Math.max(start, Math.min(position, (long) end - size));
        }
    }

    static ShellPanelPlacement anchored(final int width, final int height, final int anchors,
            final int left, final int top, final int right, final int bottom) {
        return new Anchored(width, height, anchors, new ShellSurface.Margins(left, top, right, bottom));
    }

    static ShellPanelPlacement centered(final int width, final int height) {
        return anchored(width, height, 0, 0, 0, 0, 0);
    }

    static ShellPanelPlacement atPointer(final int x, final int y, final int width,
            final int height, final int margin) {
        return new Popup(new ShellBounds(x, y, x, y), width, height,
                Popup.Direction.AFTER, Popup.Direction.AFTER, margin, margin, margin, true);
    }
}
