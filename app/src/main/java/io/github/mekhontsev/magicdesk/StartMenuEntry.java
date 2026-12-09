package io.github.mekhontsev.magicdesk;

/** A selectable Start item, independent of its host, search query and destination. */
final class StartMenuEntry {
    enum Kind { APP, DESKTOP_APPLICATION, BUILT_IN, TASK, TERMINALS, ACTION, FILE }
    enum Action { SHOW_DESKTOP, SCREENSHOT, SCREEN_RECORDING, CAPTURE_SETTINGS, TERMUX_CONSOLE }

    final Kind kind;
    final String label;
    final String detail;
    final AppItem app;
    final DesktopApplicationRepository.Entry desktopApplication;
    final BuiltInDesktopAppCatalog.Entry builtIn;
    final TaskRepository.TaskEntry task;
    final Action action;
    final ShellFileInfo file;
    final RecentApplicationStore.Entry recent;
    /** Additional search terms that are not shown. */
    final String keywords;

    private StartMenuEntry(Kind kind, String label, String detail, AppItem app,
            DesktopApplicationRepository.Entry desktopApplication,
            BuiltInDesktopAppCatalog.Entry builtIn, TaskRepository.TaskEntry task,
            Action action, ShellFileInfo file) {
        this(kind, label, detail, app, desktopApplication, builtIn, task, action, file, null, "");
    }

    private StartMenuEntry(Kind kind, String label, String detail, AppItem app,
            DesktopApplicationRepository.Entry desktopApplication,
            BuiltInDesktopAppCatalog.Entry builtIn, TaskRepository.TaskEntry task,
            Action action, ShellFileInfo file, RecentApplicationStore.Entry recent, String keywords) {
        this.kind = kind;
        this.label = label;
        this.detail = detail;
        this.app = app;
        this.desktopApplication = desktopApplication;
        this.builtIn = builtIn;
        this.task = task;
        this.action = action;
        this.file = file;
        this.recent = recent;
        this.keywords = keywords;
    }

    static StartMenuEntry recent(RecentApplicationStore.Entry recent, java.util.List<AppItem> apps) {
        final var shortcut = recent.shortcut();
        final AppItem app = shortcut.defaultLaunch ? LauncherAppRepository.find(apps,
                AppReference.forTarget(shortcut.application, shortcut.launchTarget)) : null;
        final String detail = shortcut.launchTarget != null ? shortcut.launchTarget.packageName
                : shortcut.execBackend.wireName;
        final var builtIn = shortcut.launchTarget != null && BuildConfig.APPLICATION_ID.equals(shortcut.launchTarget.packageName)
                ? BuiltInDesktopAppCatalog.findComponent(shortcut.launchTarget.activityClassName) : null;
        return new StartMenuEntry(Kind.DESKTOP_APPLICATION, shortcut.name, detail, app,
                new DesktopApplicationRepository.Entry(shortcut, recent.sourcePath(), null),
                builtIn, null, null, null, recent, "");
    }

    static StartMenuEntry app(AppItem app) {
        return new StartMenuEntry(Kind.APP, app.label, app.packageName,
                app, null, null, null, null, null);
    }

    static StartMenuEntry desktopApplication(DesktopApplicationRepository.Entry entry) {
        return new StartMenuEntry(Kind.DESKTOP_APPLICATION, entry.shortcut.name,
                entry.summary,
                null, entry, null, null, null, null);
    }

    /** An Android settings page: an ordinary file-less Intent entry, identified by its Intent. */
    static StartMenuEntry setting(AndroidSettingsPages.Page page, String label, String detail, String iconPackage) {
        return new StartMenuEntry(Kind.DESKTOP_APPLICATION, label, detail, null,
                new DesktopApplicationRepository.Entry(AndroidSettingsPages.shortcut(page, label, iconPackage), "", null,
                        false, detail),
                null, null, null, null, null, page.keywords());
    }

    static StartMenuEntry builtIn(String label, BuiltInDesktopAppCatalog.Entry entry) {
        return new StartMenuEntry(Kind.BUILT_IN, label, "MagicDesk",
                null, null, entry, null, null, null);
    }

    static StartMenuEntry task(AppItem app, TaskRepository.TaskEntry task, String label, String detail) {
        return new StartMenuEntry(Kind.TASK, label, detail,
                app, null, null, task, null, null);
    }

    static StartMenuEntry terminals(String label) {
        return new StartMenuEntry(Kind.TERMINALS, label, "MagicDesk",
                null, null, null, null, null, null);
    }

    static StartMenuEntry action(String label, Action action) {
        return new StartMenuEntry(Kind.ACTION, label, "Action",
                null, null, null, null, action, null);
    }

    static StartMenuEntry file(ShellFileInfo file) {
        return new StartMenuEntry(Kind.FILE, file.name, file.absolutePath,
                null, null, null, null, null, file);
    }

    /** The same item under another label; identity, launch and automation keys are unchanged. */
    StartMenuEntry withLabel(String value) {
        return new StartMenuEntry(kind, value, detail, app, desktopApplication, builtIn, task, action, file, recent, keywords);
    }

    String stableKey() {
        if (recent != null) return "recent|" + recent.key();
        if (task != null) { return "task|" + task.userId + "|" + task.taskId; }
        if (app != null) { return "app|" + app.identity.persistentKey() + "|" + app.launchTarget.stableKey(); }
        if (desktopApplication != null) {
            // File-less Intent entries, such as settings pages, have no path to distinguish them.
            return desktopApplication.desktopFilePath.isEmpty() && desktopApplication.shortcut.hasIntentLaunch()
                    ? "intent|" + desktopApplication.shortcut.intentUri : "command|" + desktopApplication.desktopFilePath;
        }
        if (builtIn != null) { return "builtin|" + builtIn.launchTarget.stableKey(); }
        if (action != null) { return "action|" + action.name(); }
        if (file != null) { return "file|" + file.absolutePath; }
        return "terminals";
    }
}
