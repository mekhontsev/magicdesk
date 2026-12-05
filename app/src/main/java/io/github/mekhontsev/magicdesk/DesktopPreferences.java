package io.github.mekhontsev.magicdesk;

import java.util.List;

final class DesktopPreferences {
    static final int SYSTEM_DESKTOP_DPI = 0;
    static final int DEFAULT_DESKTOP_DPI = 192;

    private DesktopPreferences() {
    }

    static List<AppReference> taskbarApps() {
        return DesktopStateStore.pins();
    }

    static boolean canPin(final AppReference app) {
        return app != null && BuiltInDesktopAppCatalog.isPinnable(app.launchTarget());
    }

    static boolean isPinned(final AppReference app) {
        return DesktopStateStore.isPinned(app);
    }

    static boolean setPinned(final AppReference app, final boolean pinned) {
        if (!canPin(app)) return false;
        return DesktopStateStore.update(state -> {
            if (!pinned) state.taskbarApps.remove(app);
            else if (!state.taskbarApps.contains(app)) state.taskbarApps.add(app);
        });
    }

}
