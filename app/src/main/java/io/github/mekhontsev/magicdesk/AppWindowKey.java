package io.github.mekhontsev.magicdesk;

import java.util.Objects;

/** A window preference belongs to an application entry on a stable output, not a display number. */
record AppWindowKey(AppReference app, String workspace) {
    private static final String SEPARATOR = "|workspace|";

    AppWindowKey {
        if (app == null || app.windowStateKey() == null) throw new IllegalArgumentException("missing application");
        Objects.requireNonNull(workspace);
    }

    static AppWindowKey forDisplay(int displayId, AppReference app) {
        if (app == null || app.windowStateKey() == null || displayId < 0) return null;
        if (displayId == 0) return new AppWindowKey(app, DesktopDisplayTarget.PHONE_SCOPE);
        return forTarget(DesktopRuntimeBridge.getDesktopTarget(displayId), app);
    }

    static AppWindowKey forTarget(DesktopDisplayTarget target, AppReference app) {
        if (target == null || app == null || app.windowStateKey() == null) return null;
        String scope = target.preferenceScope();
        // An anonymous output must never overwrite the shared defaults.
        return scope == null ? null : new AppWindowKey(app, scope);
    }

    String persistentKey() {
        return workspace.isEmpty() ? app.persistentKey() : app.persistentKey() + SEPARATOR + workspace;
    }

    static AppWindowKey parse(String key) {
        int offset = key.indexOf(SEPARATOR);
        if (offset < 0) return new AppWindowKey(AppReference.fromPersistentKey(key), "");
        String scope = key.substring(offset + SEPARATOR.length());
        if (scope.isEmpty()) throw new IllegalArgumentException("missing workspace");
        return new AppWindowKey(AppReference.fromPersistentKey(key.substring(0, offset)), scope);
    }
}
