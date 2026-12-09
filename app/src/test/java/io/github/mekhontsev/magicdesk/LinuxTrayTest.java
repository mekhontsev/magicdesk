package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import io.github.mekhontsev.magicdesk.hosted.HostedTrayItem;
import io.github.mekhontsev.magicdesk.hosted.HostedTrayMenu;

import java.util.ArrayList;
import java.util.List;

import org.junit.After;
import org.junit.Test;

public final class LinuxTrayTest {
    private final List<String> replies = new ArrayList<>();
    private final List<LinuxTray> trays = new ArrayList<>();
    private int artworkRequests, artworkCancels, changes;
    private final List<String> presence = new ArrayList<>();
    private final Runnable listener = () -> changes++;

    private LinuxTray tray(String session) {
        LinuxTray tray = new LinuxTray(session, "App " + session, complete -> {
            artworkRequests++;
            return () -> artworkCancels++;
        }, new LinuxTray.Replies() {
            @Override public void action(int peer, int id, int action) { replies.add(session + " action " + peer + "/" + id + " " + action); }
            @Override public void menuShown(int peer, int id) { replies.add(session + " shown " + peer + "/" + id); }
            @Override public void menuEvent(int peer, int id, int entry) { replies.add(session + " event " + peer + "/" + id + " " + entry); }
        }, () -> presence.add(session + " " + trays.stream().filter(each -> each.hasIcons()).count()));
        trays.add(tray);
        return tray;
    }

    private static HostedTrayItem item(int id, int status, String itemId, String title) {
        return new HostedTrayItem(id, status, 0, itemId, title, "", HostedTrayItem.ICON_PNG, 0, 0,
                new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'});
    }

    private static List<String> listed() {
        List<String> result = new ArrayList<>();
        for (LinuxTray.Icon icon : LinuxTray.icons())
            result.add(icon.key.session() + "/" + icon.key.peer() + "/" + icon.key.id() + " " + icon.item().label());
        return result;
    }

    @After public void closeTrays() {
        for (LinuxTray tray : trays) tray.close();
        LinuxTray.unlisten(listener);
        assertTrue(LinuxTray.icons().isEmpty());
    }

    @Test public void iconsAreListedInArrivalOrderAndReplacedInPlace() {
        LinuxTray.listen(listener);
        LinuxTray tray = tray("s1");
        tray.item(1, item(5, HostedTrayItem.ACTIVE, "nm-applet", "Network"));
        tray.item(1, item(6, HostedTrayItem.PASSIVE, "telegram", "Telegram"));
        tray.item(2, item(5, HostedTrayItem.ACTIVE, "steam", "Steam"));
        assertEquals(List.of("s1/1/5 Network", "s1/1/6 Telegram", "s1/2/5 Steam"), listed());
        assertEquals(3, changes);
        tray.item(1, item(5, HostedTrayItem.ATTENTION, "nm-applet", "Network (connecting)"));
        assertEquals(List.of("s1/1/5 Network (connecting)", "s1/1/6 Telegram", "s1/2/5 Steam"), listed());
        assertEquals(4, changes);
        // An unchanged report changes nothing.
        tray.item(1, item(5, HostedTrayItem.ATTENTION, "nm-applet", "Network (connecting)"));
        assertEquals(4, changes);
        assertEquals("linux:App s1/nm-applet", LinuxTray.icons().get(0).preference());
        assertEquals("linux:App s1/Untitled", LinuxTray.preference("App s1", item(9, 1, "", "Untitled")));
    }

    @Test public void helpersAndSessionsRemoveOnlyTheirOwnIcons() {
        LinuxTray first = tray("s1"), second = tray("s2");
        first.item(1, item(1, 1, "a", "A"));
        first.item(2, item(1, 1, "b", "B"));
        second.item(1, item(1, 1, "c", "C"));
        first.removed(1, 99);
        first.removed(1, 1);
        assertEquals(List.of("s1/2/1 B", "s2/1/1 C"), listed());
        first.item(1, item(1, 1, "a", "A"));
        first.peerClosed(2);
        assertEquals(List.of("s2/1/1 C", "s1/1/1 A"), listed());
        second.close();
        assertEquals(List.of("s1/1/1 A"), listed());
        // A closed session accepts nothing further.
        second.item(1, item(2, 1, "d", "D"));
        assertEquals(List.of("s1/1/1 A"), listed());
    }

    @Test public void aSessionHearsWhenItsFirstIconAppearsAndItsLastLeaves() {
        LinuxTray first = tray("s1"), second = tray("s2");
        first.item(1, item(1, 1, "a", "A"));
        first.item(1, item(2, 1, "b", "B"));
        first.item(1, item(2, 1, "b", "Renamed"));
        second.item(4, item(1, 1, "c", "C"));
        assertEquals(List.of("s1 1", "s2 2"), presence);
        assertTrue(first.hasIcons());
        first.removed(1, 1);
        assertEquals(2, presence.size());
        first.removed(1, 2);
        assertFalse(first.hasIcons());
        second.peerClosed(3);
        assertEquals(List.of("s1 1", "s2 2", "s1 1"), presence);
        second.peerClosed(4);
        assertEquals(List.of("s1 1", "s2 2", "s1 1", "s2 0"), presence);
    }

    @Test public void sessionsAndTheTaskbarHaveIconLimits() {
        LinuxTray first = tray("s1"), second = tray("s2"), third = tray("s3");
        for (int id = 1; id <= LinuxTray.SESSION_LIMIT + 1; id++) first.item(1, item(id, 1, "a" + id, "A" + id));
        assertEquals(LinuxTray.SESSION_LIMIT, LinuxTray.icons().size());
        for (int id = 1; id <= LinuxTray.SESSION_LIMIT; id++) second.item(1, item(id, 1, "b" + id, "B" + id));
        assertEquals(LinuxTray.LIMIT, LinuxTray.icons().size());
        third.item(1, item(1, 1, "c", "C"));
        assertEquals(LinuxTray.LIMIT, LinuxTray.icons().size());
        // Existing icons still update at the limit.
        first.item(1, item(1, 1, "a1", "Renamed"));
        assertEquals("Renamed", LinuxTray.icons().get(0).item().title());
    }

    @Test public void actionsAndMenuChoicesReturnToTheReportingHelper() {
        LinuxTray tray = tray("s1");
        tray.item(3, item(7, 1, "app", "App"));
        LinuxTray.Icon icon = LinuxTray.icons().get(0);
        assertNull(icon.menu());
        icon.act(HostedTrayItem.ACTIVATE);
        icon.act(HostedTrayItem.SCROLL_DOWN);
        assertThrows(IllegalArgumentException.class, () -> icon.act(0));
        icon.menuShown();
        // Only entries of the menu the helper reported can be chosen.
        icon.choose(10);
        tray.menu(3, new HostedTrayMenu(7, List.of(new HostedTrayMenu.Entry(10, 0, HostedTrayMenu.ENABLED, "Quit"))));
        tray.menu(3, new HostedTrayMenu(8, List.of(new HostedTrayMenu.Entry(11, 0, HostedTrayMenu.ENABLED, "Other"))));
        icon.choose(11);
        icon.choose(10);
        assertEquals(List.of("s1 action 3/7 1", "s1 action 3/7 5", "s1 shown 3/7", "s1 event 3/7 10"), replies);
        tray.removed(3, 7);
        assertFalse(icon.live());
        icon.act(HostedTrayItem.ACTIVATE);
        icon.choose(10);
        assertEquals(4, replies.size());
    }

    @Test public void iconsWithoutAnImageRequestTheApplicationArtworkOnce() {
        LinuxTray tray = tray("s1");
        tray.item(1, item(1, 1, "a", "A"));
        assertEquals(0, artworkRequests);
        HostedTrayItem none = new HostedTrayItem(2, 1, 0, "b", "B", "", HostedTrayItem.ICON_NONE, 0, 0, new byte[0]);
        tray.item(1, none);
        tray.item(1, new HostedTrayItem(3, 1, 0, "c", "C", "", HostedTrayItem.ICON_NONE, 0, 0, new byte[0]));
        assertEquals(1, artworkRequests);
        tray.close();
        assertEquals(1, artworkCancels);
    }

    @Test public void symbolicImagesAreOneGrayShape() {
        int gray = 0xbebebe, edge = 0x40bebebe;
        assertTrue(LinuxTray.monochrome(new int[] {0, 0xff000000 | gray, edge, 0x00ff0000}));
        assertTrue(LinuxTray.monochrome(new int[] {0xff2e3436, 0x802e3436, 0xff303436}));
        assertFalse(LinuxTray.monochrome(new int[] {0xff2a7ae2, 0xff000000 | gray}));
        // Black detail on white is a two-tone image, not a symbol.
        assertFalse(LinuxTray.monochrome(new int[] {0xffffffff, 0xff000000}));
        assertFalse(LinuxTray.monochrome(new int[] {0, 0x10ffffff}));
    }

    @Test public void largeImagesAreDecodedSmaller() {
        assertEquals(1, LinuxTray.sampleSize(22));
        assertEquals(1, LinuxTray.sampleSize(LinuxTray.DECODED_EDGE));
        assertEquals(2, LinuxTray.sampleSize(LinuxTray.DECODED_EDGE + 1));
        assertEquals(4, LinuxTray.sampleSize(LinuxTray.PNG_EDGE));
    }
}
