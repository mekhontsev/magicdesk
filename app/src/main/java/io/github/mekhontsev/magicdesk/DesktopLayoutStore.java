package io.github.mekhontsev.magicdesk;

import java.util.Map;
import java.util.Set;

final class DesktopLayoutStore {
    private static final String FILE_PREFIX = "file:";

    private DesktopLayoutStore() {
    }

    static Map<String, GlobalDesktopPlacement> snapshot() {
        return DesktopStateStore.placements();
    }

    static String fileItemId(String relativePath) { return FILE_PREFIX + relativePath; }

    static boolean put(String itemId, GlobalDesktopPlacement placement) {
        return placement != null && DesktopStateStore.update(state -> state.desktopPlacements.put(itemId, placement));
    }

    static void rememberDefaults(Map<String, GlobalDesktopPlacement> missing) {
        if (!missing.isEmpty()) DesktopStateStore.update(state -> missing.forEach(state.desktopPlacements::putIfAbsent));
    }

    static void pruneMissingFiles(Map<String, GlobalDesktopPlacement> observed, Set<String> live) {
        for (String key : observed.keySet()) {
            if (key.startsWith(FILE_PREFIX) && !live.contains(key)) {
                DesktopStateStore.update(state -> observed.forEach((id, placement) -> {
                    if (id.startsWith(FILE_PREFIX) && !live.contains(id)) state.desktopPlacements.remove(id, placement);
                }));
                return;
            }
        }
    }

    static boolean remove(final String itemId) {
        return itemId != null && DesktopStateStore.update(state -> state.desktopPlacements.remove(itemId));
    }

    static boolean rename(
            final String previousItemId,
            final String newItemId) {
        if (previousItemId == null || previousItemId.isEmpty()
                || newItemId == null || newItemId.isEmpty()) {
            return false;
        }
        return DesktopStateStore.update(state -> {
            final var placements = state.desktopPlacements;
            final GlobalDesktopPlacement placement =
                    placements.remove(previousItemId);
            if (placement != null) {
                placements.put(newItemId, placement);
            }
        });
    }
}
