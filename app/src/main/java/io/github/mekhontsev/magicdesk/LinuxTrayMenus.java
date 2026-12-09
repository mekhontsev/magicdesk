package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.hosted.HostedTrayMenu;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** A Linux tray icon's menu (com.canonical.dbusmenu), as shell menu entries. */
final class LinuxTrayMenus {
    private LinuxTrayMenus() { }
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

    /** Choosing a command reports its entry id; submenus nest the entries their depth places under them. */
    static List<Entry> entries(HostedTrayMenu menu, IntConsumer choose) {
        return level(menu.entries(), new int[1], 0, choose);
    }

    private static List<Entry> level(List<HostedTrayMenu.Entry> flat, int[] next, int depth,
            IntConsumer choose) {
        final List<Entry> result = new ArrayList<>();
        while (next[0] < flat.size()) {
            final HostedTrayMenu.Entry entry = flat.get(next[0]);
            if (entry.depth() < depth) break;
            next[0]++;
            if (entry.has(HostedTrayMenu.SEPARATOR)) {
                result.add(Entry.SEPARATOR);
                continue;
            }
            final List<Entry> children = entry.has(HostedTrayMenu.SUBMENU)
                    ? level(flat, next, depth + 1, choose) : List.of();
            final String label = entry.label().strip();
            // Entries with only an icon have nothing a shell menu can show.
            if (label.isEmpty()) continue;
            if (entry.has(HostedTrayMenu.SUBMENU)) {
                // An application that fills a submenu on demand may not have laid it out yet.
                result.add(Entry.shown(children).isEmpty()
                        ? new Entry(label, false, () -> { })
                        : Entry.submenu(label, entry.has(HostedTrayMenu.ENABLED), children));
                continue;
            }
            final int id = entry.id();
            final Entry.Mark mark = !entry.has(HostedTrayMenu.CHECK) && !entry.has(HostedTrayMenu.RADIO)
                    ? Entry.Mark.NONE
                    : entry.has(HostedTrayMenu.CHECKED) ? Entry.Mark.CHECKED
                    : Entry.Mark.UNCHECKED;
            result.add(new Entry(label, entry.has(HostedTrayMenu.ENABLED), () -> choose.accept(id), mark,
                    List.of()));
        }
        return result;
    }
}
