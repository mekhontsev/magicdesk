package io.github.mekhontsev.magicdesk;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class DesktopPreferences {
    static final int SYSTEM_DESKTOP_DPI = 0;
    static final int DEFAULT_DESKTOP_DPI = 192;

    private DesktopPreferences() {
    }

    static List<AppReference> taskbarApps() {
        return DesktopStateStore.pins();
    }

    /** Launch recipes of the pinned hosted applications, by recipe key. */
    static Map<String, RecentApplicationStore.Entry> taskbarRecipes() {
        return DesktopStateStore.read(state -> new LinkedHashMap<>(state.taskbarRecipes),
                new LinkedHashMap<>());
    }

    /** The launch recipe of a pinned hosted application, or null when it is not pinned. */
    static RecentApplicationStore.Entry taskbarRecipe(final AppReference app) {
        if (app == null || app.hostedRecipe.isEmpty()) {
            return null;
        }
        return DesktopStateStore.read(state -> state.taskbarApps.contains(app)
                ? state.taskbarRecipes.get(app.hostedRecipe) : null, null);
    }

    static boolean canPin(final AppReference app) {
        return canPin(app, null);
    }

    /**
     * A built-in application is pinnable by itself. A hosted application is pinned with the
     * launch recipe that starts it; once pinned, its retained recipe also allows unpinning it.
     */
    static boolean canPin(final AppReference app, final RecentApplicationStore.Entry recipe) {
        if (app == null) return false;
        if (app.hostedRecipe.isEmpty()) return BuiltInDesktopAppCatalog.isPinnable(app.launchTarget());
        return (recipe != null && app.hostedRecipe.equals(recipe.key())) || taskbarRecipe(app) != null;
    }

    static boolean isPinned(final AppReference app) {
        return DesktopStateStore.isPinned(app);
    }

    static boolean setPinned(final AppReference app, final boolean pinned) {
        return setPinned(app, null, pinned);
    }

    /** Unpinning a hosted application also forgets its recipe. */
    static boolean setPinned(final AppReference app, final RecentApplicationStore.Entry recipe,
            final boolean pinned) {
        if (!canPin(app, recipe)) return false;
        return DesktopStateStore.update(state -> {
            if (!pinned) {
                state.taskbarApps.remove(app);
                if (!app.hostedRecipe.isEmpty()) state.taskbarRecipes.remove(app.hostedRecipe);
                return;
            }
            if (!state.taskbarApps.contains(app)) state.taskbarApps.add(app);
            if (recipe != null && !app.hostedRecipe.isEmpty()) state.taskbarRecipes.put(app.hostedRecipe, recipe);
        });
    }

}
