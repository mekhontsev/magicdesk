package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class DesktopPlacementEngine {
    private DesktopPlacementEngine() {
    }

    static Map<String, DesktopPlacement> arrange(
            final List<Request> requests,
            final int columns,
            final int rows) {
        final Map<String, DesktopPlacement> result = new LinkedHashMap<>();
        if (columns <= 0 || rows <= 0 || requests == null) {
            return result;
        }
        final List<DesktopPlacement> occupied = new ArrayList<>();
        long occupiedCells = 0;
        final long capacity = (long) columns * rows;
        for (final Request request : requests) {
            if (request == null || request.itemId == null
                    || request.itemId.length() == 0
                    || result.containsKey(request.itemId)) {
                continue;
            }
            if (occupiedCells == capacity) break;
            final DesktopPlacement preferred = request.preferred;
            final DesktopPlacement placement = findNearestFree(occupied, columns, rows,
                    request.columnSpan, request.rowSpan, preferred == null ? 0 : preferred.column,
                    preferred == null ? 0 : preferred.row);
            if (placement != null) {
                result.put(request.itemId, placement);
                occupied.add(placement);
                occupiedCells += (long) placement.columnSpan * placement.rowSpan;
            }
        }
        return result;
    }

    static DesktopPlacement findNearestFree(
            final Iterable<DesktopPlacement> occupied,
            final int columns,
            final int rows,
            final int columnSpan,
            final int rowSpan,
            final int preferredColumn,
            final int preferredRow) {
        if (columns <= 0 || rows <= 0) return null;
        final int safeColumnSpan = Math.max(1, Math.min(columns, columnSpan));
        final int safeRowSpan = Math.max(1, Math.min(rows, rowSpan));
        final int lastColumn = columns - safeColumnSpan, lastRow = rows - safeRowSpan;
        // Clamping subtracts the same Manhattan distance from every legal anchor.
        final int x = Math.max(0, Math.min(lastColumn, preferredColumn));
        final int y = Math.max(0, Math.min(lastRow, preferredRow));
        final var anchor = new DesktopPlacement(x, y, safeColumnSpan, safeRowSpan);
        if (isFree(anchor, occupied)) return anchor;
        DesktopPlacement best = null;
        long bestDistance = Long.MAX_VALUE;
        for (int row = 0; row <= lastRow; row++) {
            long dy = Math.abs(row - y);
            if (dy >= bestDistance) {
                if (row >= y) break;
                continue;
            }
            for (int column = 0; column <= lastColumn; column++) {
                long distance = dy + Math.abs(column - x);
                if (distance == 0) continue;
                if (distance >= bestDistance) {
                    if (column >= x) break;
                    continue;
                }
                final DesktopPlacement candidate = new DesktopPlacement(
                        column, row, safeColumnSpan, safeRowSpan);
                if (isFree(candidate, occupied)) {
                    if (distance == 1) return candidate;
                    best = candidate;
                    bestDistance = distance;
                }
            }
        }
        return best;
    }

    private static boolean isFree(
            final DesktopPlacement candidate,
            final Iterable<DesktopPlacement> occupied) {
        for (final DesktopPlacement placement : occupied) {
            if (candidate.intersects(placement)) {
                return false;
            }
        }
        return true;
    }

    static final class Request {
        final String itemId;
        final int columnSpan;
        final int rowSpan;
        final DesktopPlacement preferred;

        Request(
                final String itemId,
                final int columnSpan,
                final int rowSpan,
                final DesktopPlacement preferred) {
            this.itemId = itemId;
            this.columnSpan = columnSpan;
            this.rowSpan = rowSpan;
            this.preferred = preferred;
        }
    }
}
