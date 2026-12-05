package io.github.mekhontsev.magicdesk;

import java.io.IOException;

/** One-shot live catalog shared by the panel, automation, and display actions. */
final class DesktopDisplayCatalog {
    private DesktopDisplayCatalog() { }

    static DesktopDisplayInfo[] read() throws IOException {
        return ShellAccess.isReady() ? readSystem() : ApplicationDisplayCatalog.read();
    }

    private static DesktopDisplayInfo[] readSystem() throws IOException {
        final DesktopDisplayInfo[] displays = ShellAccess.listDesktopDisplays();
        for (int i = 0; i < displays.length; i++) {
            final DesktopDisplayInfo d = displays[i];
            if (SimulatedDesktopDisplayController.owns(d)) {
                displays[i] = d.asOwned();
            }
        }
        return displays;
    }

    static DesktopDisplayInfo require(final int id, final String uniqueId) throws IOException {
        return require(read(), id, uniqueId);
    }

    static String systemUniqueId(int id) throws IOException {
        if (id < 0) throw new IllegalArgumentException("invalid logical display id");
        // Do not substitute a public catalog's connection-scoped key for persistent identity.
        String uniqueId = require(ShellAccess.listDesktopDisplays(), id, null).uniqueId;
        if (uniqueId == null || uniqueId.isEmpty()) throw new IOException("display identity unavailable: " + id);
        return uniqueId;
    }

    static DesktopDisplayInfo require(DesktopDisplayInfo[] displays, int id, String uniqueId) throws IOException {
        for (final DesktopDisplayInfo display : displays) {
            if (display.id == id && (uniqueId == null || uniqueId.equals(display.uniqueId))) {
                return display;
            }
        }
        throw new IOException("display is no longer available: " + id);
    }

    static DesktopDisplayInfo findForRemoval(final int id, final String uniqueId) throws IOException {
        DisplayRemovalRequests.validate(id, uniqueId);
        for (final DesktopDisplayInfo display : readSystem()) {
            if (display.id != id) continue;
            if (!uniqueId.equals(display.uniqueId)) {
                throw new IOException("display identity changed: " + id);
            }
            if (!display.canRemove()) {
                throw new IOException("display is not owned by MagicDesk: " + id);
            }
            return display;
        }
        return null;
    }

    static org.json.JSONObject json(final DesktopDisplayInfo display) throws org.json.JSONException {
        final boolean connectionIdentity = display.uniqueId.startsWith("app-display:");
        final String profileKey = connectionIdentity ? null : DisplayProfiles.key(display);
        final DisplayProfileStore.Profile profile = profileKey == null || !ShellAccess.isReady() ? null
                : DisplayProfileStore.load(profileKey, display.densityDpi);
        return new org.json.JSONObject().put("id", display.id).put("uniqueId", display.uniqueId)
                .put("identityScope", connectionIdentity ? "connection" : "system")
                .put("profileKey", profileKey == null ? org.json.JSONObject.NULL : profileKey)
                .put("originProfileKey", profile == null ? org.json.JSONObject.NULL : DisplayProfiles.origin(profile))
                .put("profile", profile == null ? org.json.JSONObject.NULL : new org.json.JSONObject().put("densityDpi", profile.dpiExplicit ? profile.dpi : org.json.JSONObject.NULL)
                        .put("width", profile.width > 0 ? profile.width : org.json.JSONObject.NULL)
                        .put("height", profile.height > 0 ? profile.height : org.json.JSONObject.NULL))
                .put("name", display.name).put("systemName", display.systemName).put("source", display.source)
                .put("width", display.width).put("height", display.height)
                .put("densityDpi", display.densityDpi).put("canHostDesktop", display.canHostDesktop)
                .put("requiresPortableDesktop", display.requiresPortableDesktop)
                .put("owned", display.owned).put("canRemove", display.canRemove())
                .put("secure", display.secure).put("protectedContent", display.protectedContent())
                .put("alwaysUnlocked", display.alwaysUnlocked)
                .put("defaultDisplay", display.isDefaultDisplay())
                .put("builtIn", "unknown".equals(display.source) ? org.json.JSONObject.NULL : display.isBuiltIn())
                .put("scrcpyCommand", scrcpyCommand(display));
    }

    static String scrcpyCommand(final DesktopDisplayInfo display) {
        return "scrcpy --display-id=" + display.id
                + " --mouse-bind=++++ --shortcut-mod=rctrl";
    }
}
