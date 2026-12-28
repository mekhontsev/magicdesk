package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Pins order an existing catalog. They never retain a launch command or populate a source. */
final class StartPins {
    private static final String KEY = "entries";

    private StartPins() {}

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("start_pins", Context.MODE_PRIVATE);
    }

    static String key(StartMenuEntry entry) {
        if (entry.task != null || entry.recent != null) return null;
        if (entry.app != null || entry.builtIn != null) return entry.stableKey();
        var app = entry.desktopApplication;
        if (app == null || app.desktopFilePath.isEmpty()) return null;
        var endpoint = app.shortcut.execBackend == DesktopExecBackend.TERMUX
                ? IntegrationPackage.TERMUX.selected() : "";
        return endpoint + "|" + entry.stableKey();
    }

    static List<StartMenuEntry> ordered(List<StartMenuEntry> entries, Set<String> keys) {
        if (keys.isEmpty() || entries.size() < 2) return entries;
        var first = new ArrayList<StartMenuEntry>();
        var rest = new ArrayList<StartMenuEntry>();
        for (var entry : entries) {
            var key = key(entry);
            if (key != null && keys.contains(key)) first.add(entry);
            else rest.add(entry);
        }
        if (first.isEmpty()) return entries;
        first.addAll(rest);
        return first;
    }

    static List<StartMenuEntry> ordered(Context context, List<StartMenuEntry> entries) {
        return ordered(entries, preferences(context).getStringSet(KEY, Set.of()));
    }

    record Action(int label, Runnable apply) {}

    static Action action(Context context, StartMenuEntry entry) {
        String key = key(entry);
        if (key == null) return null;
        var preferences = preferences(context);
        boolean pinned = preferences.getStringSet(KEY, Set.of()).contains(key);
        return new Action(pinned ? R.string.start_unpin : R.string.start_pin, () -> {
            var keys = new HashSet<>(preferences.getStringSet(KEY, Set.of()));
            if (pinned) keys.remove(key); else keys.add(key);
            preferences.edit().putStringSet(KEY, keys).apply();
        });
    }

    static void addAction(Context context, ApplicationContextMenu menu, StartMenuEntry entry) {
        var action = action(context, entry);
        if (action != null) menu.add(action.label(), action.apply());
    }
}
