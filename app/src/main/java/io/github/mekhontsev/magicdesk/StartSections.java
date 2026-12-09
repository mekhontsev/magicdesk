package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Groups Start entries by the source that provides them. The theme orders the sections; a
 * section without entries is omitted. Search is separate and always covers every source.
 */
final class StartSections {
    enum Source { RECENT, ANDROID, MAGICDESK, TERMUX, LINUX, SHORTCUTS }

    /** {@code title} is set only for a Linux environment; other sources use a fixed label. */
    record Group(String key, Source source, String title, List<StartMenuEntry> entries) {
        Group { entries = List.copyOf(entries); }
    }

    private StartSections() { }

    static Source source(StartMenuEntry entry, String ownPackage) {
        if (entry.recent != null) return Source.RECENT;
        if (entry.builtIn != null || entry.action != null || entry.kind == StartMenuEntry.Kind.TERMINALS) {
            return Source.MAGICDESK;
        }
        if (entry.app != null) return ownPackage.equals(entry.app.packageName) ? Source.MAGICDESK : Source.ANDROID;
        if (entry.desktopApplication != null) {
            if (GuestSessionPreferences.guestPath(entry.desktopApplication.desktopFilePath)) return Source.LINUX;
            if (entry.desktopApplication.shortcut.execBackend == DesktopExecBackend.TERMUX) return Source.TERMUX;
        }
        return Source.SHORTCUTS;
    }

    /** Applications of one environment share the {@code /magicdesk-guest/<executor>/<environment>} prefix. */
    static String environmentKey(String path) {
        final String[] parts = path.split("/", 5);
        return parts.length < 4 ? path : "/" + parts[1] + "/" + parts[2] + "/" + parts[3];
    }

    static List<Group> group(List<ShellComposition.Section> order, List<StartMenuEntry> recent,
            List<StartMenuEntry> applications, String ownPackage) {
        final Map<Source, List<StartMenuEntry>> bySource = new LinkedHashMap<>();
        final Map<String, List<StartMenuEntry>> byEnvironment = new LinkedHashMap<>();
        final Map<String, String> environmentNames = new LinkedHashMap<>();
        for (StartMenuEntry entry : applications) {
            final Source source = source(entry, ownPackage);
            if (source == Source.LINUX) {
                final String key = environmentKey(entry.desktopApplication.desktopFilePath);
                final String name = entry.desktopApplication.environmentName;
                // The section header names the environment, so its applications drop that suffix.
                final String suffix = " (" + name + ")";
                byEnvironment.computeIfAbsent(key, ignored -> new ArrayList<>()).add(
                        !name.isEmpty() && entry.label.endsWith(suffix) && entry.label.length() > suffix.length()
                                ? entry.withLabel(entry.label.substring(0, entry.label.length() - suffix.length()))
                                : entry);
                environmentNames.merge(key, name, (current, next) -> current.isEmpty() ? next : current);
            } else {
                bySource.computeIfAbsent(source, ignored -> new ArrayList<>()).add(entry);
            }
        }
        final List<Group> result = new ArrayList<>();
        for (ShellComposition.Section section : order) {
            switch (section) {
                case RECENT -> add(result, "recent", Source.RECENT, null, recent);
                case ANDROID -> add(result, "android", Source.ANDROID, null, bySource.get(Source.ANDROID));
                case MAGICDESK -> add(result, "magicdesk", Source.MAGICDESK, null, bySource.get(Source.MAGICDESK));
                case TERMUX -> add(result, "termux", Source.TERMUX, null, bySource.get(Source.TERMUX));
                case LINUX -> {
                    final List<String> keys = new ArrayList<>(byEnvironment.keySet());
                    keys.sort(java.util.Comparator.comparing((String key) -> environmentNames.get(key),
                            String.CASE_INSENSITIVE_ORDER).thenComparing(key -> key));
                    for (String key : keys) {
                        final String name = environmentNames.get(key);
                        add(result, "linux" + key.substring(key.indexOf('/', 1)).replace('/', '.'), Source.LINUX,
                                name.isEmpty() ? key.substring(key.lastIndexOf('/') + 1) : name, byEnvironment.get(key));
                    }
                }
            }
        }
        // Desktop-folder commands have no provider of their own; they follow every themed section.
        add(result, "shortcuts", Source.SHORTCUTS, null, bySource.get(Source.SHORTCUTS));
        return List.copyOf(result);
    }

    private static void add(List<Group> result, String key, Source source, String title, List<StartMenuEntry> entries) {
        if (entries != null && !entries.isEmpty()) result.add(new Group(key, source, title, entries));
    }
}
