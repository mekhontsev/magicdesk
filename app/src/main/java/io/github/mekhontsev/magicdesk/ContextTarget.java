package io.github.mekhontsev.magicdesk;

final class ContextTarget {
    /**
     * One entry of a menu that its component builds when the menu opens: a command that runs
     * {@code action}, a submenu that opens its {@code children}, or a separator between groups.
     */
    record Entry(String label, boolean enabled, Runnable action, Mark mark, java.util.List<Entry> children) {
        /** The state a check or radio entry shows beside its label. */
        enum Mark { NONE, UNCHECKED, CHECKED }

        static final Entry SEPARATOR = new Entry("", false, null, Mark.NONE, java.util.List.of());

        Entry {
            java.util.Objects.requireNonNull(label);
            java.util.Objects.requireNonNull(mark);
            children = java.util.List.copyOf(children);
            final boolean separator = label.isEmpty() && action == null && children.isEmpty();
            if (!separator && (label.isEmpty() || (action == null) == children.isEmpty()
                    || (!children.isEmpty() && mark != Mark.NONE)))
                throw new IllegalArgumentException("A menu entry is a command, a submenu or a separator");
        }

        Entry(String label, boolean enabled, Runnable action) {
            this(label, enabled, java.util.Objects.requireNonNull(action), Mark.NONE, java.util.List.of());
        }

        static Entry submenu(String label, boolean enabled, java.util.List<Entry> children) {
            return new Entry(label, enabled, null, Mark.NONE, children);
        }

        boolean separator() { return label.isEmpty(); }

        /** Entries as a menu shows them: separators only between other entries, never repeated. */
        static java.util.List<Entry> shown(java.util.List<Entry> entries) {
            final java.util.List<Entry> result = new java.util.ArrayList<>(entries.size());
            for (Entry entry : entries) {
                if (entry.separator() && (result.isEmpty() || result.get(result.size() - 1).separator())) continue;
                result.add(entry);
            }
            if (!result.isEmpty() && result.get(result.size() - 1).separator()) result.remove(result.size() - 1);
            return result;
        }
    }

    /** A component menu, such as a tray item's; null when the component has none now. */
    record Actions(String title, java.util.List<Entry> entries) {
        Actions {
            java.util.Objects.requireNonNull(title);
            entries = java.util.List.copyOf(entries);
        }
    }

    final AppItem app;
    final TaskRepository.TaskEntry task;
    final DesktopFile file;
    final int appWidgetId;
    final String widgetLabel;
    final boolean widgetConfigurable;
    final int widgetResizeMode;
    final java.util.function.Supplier<StartDisplaySelector.Target> launchDestination;
    final java.util.function.Supplier<DesktopLaunchPresentation> launchPresentation;
    final Runnable removeRecent;
    final java.util.function.Supplier<Actions> actions;

    private ContextTarget(
            final AppItem app,
            final TaskRepository.TaskEntry task,
            final DesktopFile file,
            final int appWidgetId,
            final String widgetLabel,
            final boolean widgetConfigurable,
            final int widgetResizeMode,
            final java.util.function.Supplier<StartDisplaySelector.Target> launchDestination,
            final java.util.function.Supplier<DesktopLaunchPresentation> launchPresentation,
            final Runnable removeRecent,
            final java.util.function.Supplier<Actions> actions) {
        this.app = app;
        this.task = task;
        this.file = file;
        this.appWidgetId = appWidgetId;
        this.widgetLabel = widgetLabel;
        this.widgetConfigurable = widgetConfigurable;
        this.widgetResizeMode = widgetResizeMode;
        this.launchDestination = launchDestination;
        this.launchPresentation = launchPresentation;
        this.removeRecent = removeRecent;
        this.actions = actions;
    }

    static ContextTarget app(
            final AppItem app,
            final TaskRepository.TaskEntry task) {
        return new ContextTarget(
                app, task, null, -1, null, false, 0, null, null, null, null);
    }

    static ContextTarget startApp(AppItem app,
            java.util.function.Supplier<StartDisplaySelector.Target> destination,
            java.util.function.Supplier<DesktopLaunchPresentation> presentation, Runnable removeRecent) {
        return new ContextTarget(app, null, null, -1, null, false, 0, destination, presentation, removeRecent, null);
    }

    static ContextTarget desktopApp(
            final AppItem app,
            final DesktopFile file) {
        return new ContextTarget(
                app, null, file, -1, null, false, 0, null, null, null, null);
    }

    static ContextTarget file(final DesktopFile file) {
        return new ContextTarget(
                null, null, file, -1, null, false, 0, null, null, null, null);
    }

    static ContextTarget widget(
            final int appWidgetId,
            final String label,
            final boolean configurable,
            final int resizeMode) {
        return new ContextTarget(
                null, null, null, appWidgetId, label, configurable,
                resizeMode, null, null, null, null);
    }

    static ContextTarget actions(final java.util.function.Supplier<Actions> actions) {
        return new ContextTarget(null, null, null, -1, null, false, 0, null, null, null,
                java.util.Objects.requireNonNull(actions));
    }
}
