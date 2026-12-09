package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import io.github.mekhontsev.magicdesk.LinuxTrayMenus.Entry;
import io.github.mekhontsev.magicdesk.hosted.HostedTrayMenu;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public final class LinuxTrayMenusTest {
    private static final int ON = HostedTrayMenu.ENABLED;

    private static HostedTrayMenu.Entry entry(int id, int depth, int flags, String label) {
        return new HostedTrayMenu.Entry(id, depth, flags, label);
    }

    private static String describe(List<Entry> entries) {
        StringBuilder text = new StringBuilder();
        for (Entry entry : entries) {
            if (text.length() > 0) text.append(", ");
            if (entry.separator()) {
                text.append("---");
                continue;
            }
            text.append(entry.label());
            if (!entry.enabled()) text.append(" (disabled)");
            if (entry.mark() != Entry.Mark.NONE) text.append(" [").append(entry.mark()).append(']');
            if (!entry.children().isEmpty()) text.append(" {").append(describe(entry.children())).append('}');
        }
        return text.toString();
    }

    @Test public void dbusMenusBecomeNestedShellMenus() {
        List<Integer> chosen = new ArrayList<>();
        HostedTrayMenu menu = new HostedTrayMenu(4, List.of(
                entry(1, 0, ON | HostedTrayMenu.CHECK | HostedTrayMenu.CHECKED, "Show window"),
                entry(2, 0, HostedTrayMenu.SEPARATOR, ""),
                entry(3, 0, ON | HostedTrayMenu.SUBMENU, "Status"),
                entry(4, 1, ON | HostedTrayMenu.RADIO | HostedTrayMenu.CHECKED, "Online"),
                entry(5, 1, HostedTrayMenu.RADIO, "Away"),
                entry(6, 1, ON | HostedTrayMenu.SUBMENU, "More"),
                entry(7, 2, ON, "Invisible"),
                entry(8, 0, ON | HostedTrayMenu.SUBMENU, "Recent"),
                entry(9, 0, ON, ""),
                entry(10, 0, ON | HostedTrayMenu.SUBMENU, ""),
                entry(11, 1, ON, "Hidden under an unlabeled submenu"),
                entry(12, 0, ON, "Quit")));
        List<Entry> entries = LinuxTrayMenus.entries(menu, chosen::add);
        assertEquals("Show window [CHECKED], ---, Status {Online [CHECKED], Away (disabled) [UNCHECKED],"
                + " More {Invisible}}, Recent (disabled), Quit", describe(entries));
        entries.get(0).action().run();
        entries.get(2).children().get(2).children().get(0).action().run();
        entries.get(4).action().run();
        // A submenu not yet laid out cannot be chosen.
        entries.get(3).action().run();
        assertEquals(List.of(1, 7, 12), chosen);
    }

    @Test public void separatorsOnlySeparate() {
        Entry a = new Entry("A", true, () -> { }), b = new Entry("B", true, () -> { });
        assertEquals(List.of(a, Entry.SEPARATOR, b),
                Entry.shown(List.of(Entry.SEPARATOR, a, Entry.SEPARATOR, Entry.SEPARATOR, b, Entry.SEPARATOR)));
        assertTrue(Entry.shown(List.of(Entry.SEPARATOR, Entry.SEPARATOR)).isEmpty());
        assertSame(Entry.SEPARATOR, Entry.shown(List.of(a, Entry.SEPARATOR, b)).get(1));
    }

    @Test public void entriesAreCommandsSubmenusOrSeparators() {
        Entry command = new Entry("Open", true, () -> { });
        assertFalse(command.separator());
        assertTrue(Entry.SEPARATOR.separator());
        Entry submenu = Entry.submenu("More", true, List.of(command));
        assertEquals(List.of(command), submenu.children());
        assertThrows(IllegalArgumentException.class, () -> Entry.submenu("Empty", true, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Entry("", true, () -> { }, Entry.Mark.NONE, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new Entry("Both", true, () -> { }, Entry.Mark.NONE, List.of(command)));
        assertThrows(IllegalArgumentException.class,
                () -> new Entry("Checked submenu", true, null, Entry.Mark.CHECKED, List.of(command)));
        assertThrows(NullPointerException.class, () -> new Entry("Open", true, null));
    }
}
