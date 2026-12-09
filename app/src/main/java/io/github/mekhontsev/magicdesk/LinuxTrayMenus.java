package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.hosted.HostedTrayMenu;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** A Linux tray icon's menu (com.canonical.dbusmenu), as shell menu entries. */
final class LinuxTrayMenus {
    private LinuxTrayMenus() { }

    /** Choosing a command reports its entry id; submenus nest the entries their depth places under them. */
    static List<ContextTarget.Entry> entries(HostedTrayMenu menu, IntConsumer choose) {
        return level(menu.entries(), new int[1], 0, choose);
    }

    private static List<ContextTarget.Entry> level(List<HostedTrayMenu.Entry> flat, int[] next, int depth,
            IntConsumer choose) {
        final List<ContextTarget.Entry> result = new ArrayList<>();
        while (next[0] < flat.size()) {
            final HostedTrayMenu.Entry entry = flat.get(next[0]);
            if (entry.depth() < depth) break;
            next[0]++;
            if (entry.has(HostedTrayMenu.SEPARATOR)) {
                result.add(ContextTarget.Entry.SEPARATOR);
                continue;
            }
            final List<ContextTarget.Entry> children = entry.has(HostedTrayMenu.SUBMENU)
                    ? level(flat, next, depth + 1, choose) : List.of();
            final String label = entry.label().strip();
            // Entries with only an icon have nothing a shell menu can show.
            if (label.isEmpty()) continue;
            if (entry.has(HostedTrayMenu.SUBMENU)) {
                // An application that fills a submenu on demand may not have laid it out yet.
                result.add(ContextTarget.Entry.shown(children).isEmpty()
                        ? new ContextTarget.Entry(label, false, () -> { })
                        : ContextTarget.Entry.submenu(label, entry.has(HostedTrayMenu.ENABLED), children));
                continue;
            }
            final int id = entry.id();
            final ContextTarget.Entry.Mark mark = !entry.has(HostedTrayMenu.CHECK) && !entry.has(HostedTrayMenu.RADIO)
                    ? ContextTarget.Entry.Mark.NONE
                    : entry.has(HostedTrayMenu.CHECKED) ? ContextTarget.Entry.Mark.CHECKED
                    : ContextTarget.Entry.Mark.UNCHECKED;
            result.add(new ContextTarget.Entry(label, entry.has(HostedTrayMenu.ENABLED), () -> choose.accept(id), mark,
                    List.of()));
        }
        return result;
    }
}
