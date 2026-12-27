package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.ShellComposition.Section;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;

/** A browsing choice over the existing catalog, never a launch target. */
record StartEntrySource(Section section, GuestEnvironmentCatalog.Entry environment) {
    static final StartEntrySource ALL = new StartEntrySource(Section.APPS, null);
    record Listing(StartEntrySource source, List<StartMenuEntry> entries) {
        boolean global() { return source.equals(ALL); }
    }

    static Section of(StartMenuEntry entry, String ownPackage) {
        if (entry.builtIn != null || entry.action != null || entry.kind == StartMenuEntry.Kind.TERMINALS)
            return Section.MAGICDESK;
        if (entry.app != null) return ownPackage.equals(entry.app.packageName)
                ? Section.MAGICDESK : Section.ANDROID;
        var app = entry.desktopApplication;
        if (app != null) {
            if (GuestSessionPreferences.guestPath(app.desktopFilePath)) return Section.LINUX;
            if (app.shortcut.execBackend == DesktopExecBackend.TERMUX) return Section.TERMUX;
        }
        return Section.SHORTCUTS;
    }

    String key() {
        return environment == null ? section.name()
                : section.name() + ":" + environment.backend().wireName + ":" + environment.id();
    }

    static boolean pending(String key, ApplicationCatalog.Snapshot catalog) {
        return pendingSource(key, catalog) != null;
    }

    static Section pendingSource(String key, ApplicationCatalog.Snapshot catalog) {
        if (key.equals(Section.LINUX.name()) || key.startsWith(Section.LINUX.name() + ":"))
            return catalog.guest().loading() && !catalog.guest().ready() ? Section.LINUX : null;
        return key.equals(Section.TERMUX.name()) && catalog.termux().loading() && !catalog.termux().ready()
                ? Section.TERMUX : null;
    }

    boolean needsAndroid() {
        return section == Section.APPS || section == Section.ANDROID;
    }

    record Choices(List<StartEntrySource> sources, List<StartEntrySource> environments, StartEntrySource selected) { }

    static Choices choices(List<StartMenuEntry> entries, String ownPackage, String preferred) {
        var sections = EnumSet.noneOf(Section.class);
        var guests = new HashSet<GuestEnvironmentCatalog.Entry>();
        for (var entry : entries) {
            sections.add(of(entry, ownPackage));
            if (entry.desktopApplication != null && entry.desktopApplication.environment != null)
                guests.add(entry.desktopApplication.environment);
        }
        var sources = new ArrayList<StartEntrySource>();
        sources.add(ALL);
        for (var section : sections) sources.add(new StartEntrySource(section, null));
        var environments = guests.stream().sorted(Comparator.comparing(GuestEnvironmentCatalog.Entry::name,
                String.CASE_INSENSITIVE_ORDER).thenComparing(GuestEnvironmentCatalog.Entry::backend)
                .thenComparing(GuestEnvironmentCatalog.Entry::id))
                .map(guest -> new StartEntrySource(Section.LINUX, guest)).toList();
        StartEntrySource selected = ALL;
        for (var choice : sources) if (choice.key().equals(preferred)) selected = choice;
        for (var choice : environments) if (choice.key().equals(preferred)) selected = choice;
        return new Choices(List.copyOf(sources), environments, selected);
    }

    String label(StartMenuEntry entry) {
        return environment != null && entry.desktopApplication != null
                && environment.equals(entry.desktopApplication.environment)
                ? entry.desktopApplication.localName : entry.label;
    }

    List<StartMenuEntry> filter(List<StartMenuEntry> entries, String ownPackage) {
        if (section == Section.APPS) return entries;
        if (environment != null) return entries.stream().filter(entry -> entry.desktopApplication != null
                && environment.equals(entry.desktopApplication.environment)).toList();
        return entries.stream().filter(entry -> of(entry, ownPackage) == section).toList();
    }

    Listing listing(List<StartMenuEntry> entries, String ownPackage) {
        return new Listing(this, filter(entries, ownPackage));
    }
}
