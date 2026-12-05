package io.github.mekhontsev.magicdesk;

/** Immutable reference to a shortcut published through Android LauncherApps. */
final class AndroidShortcutSpec {
    final AppIdentity application;
    final AppLaunchTarget publisher;
    final String shortcutId;

    AndroidShortcutSpec(
            final AppIdentity application,
            final AppLaunchTarget publisher,
            final String shortcutId) {
        if (publisher == null
                || (application != null && !application.packageName.equals(publisher.packageName))) {
            throw new IllegalArgumentException("invalid Android shortcut");
        }
        this.application = application;
        this.publisher = publisher;
        this.shortcutId = requireId(shortcutId);
    }

    // ShortcutInfo IDs are opaque publisher keys, not user-entered command names.
    static String requireId(String id) {
        if (id == null || id.isEmpty()) throw new IllegalArgumentException("shortcut actionId is required");
        return id;
    }
}
