package io.github.mekhontsev.magicdesk.documents;

import static org.junit.Assert.*;
import java.util.UUID;
import org.junit.Test;

public final class LinuxDocumentIdTest {
    private final String grant = UUID.randomUUID().toString();
    private final LinuxDocumentId root = LinuxDocumentId.parse(grant);

    @Test public void grantsFollowCompleteEntriesNotStringPrefixes() {
        var parent = root.child("my: data", 15);
        var file = parent.child("файл.txt", -1);
        assertEquals(file, LinuxDocumentId.parse(file.toString()));
        assertEquals("файл.txt", file.name());
        assertEquals(parent, file.parent());
        assertEquals(root, parent.parent());
        assertTrue(root.contains(file));
        assertTrue(parent.contains(file));
        assertFalse(parent.contains(root.child("my: data2", 15)));
        assertFalse(parent.contains(root.child("my: data", 16)));
        assertFalse(LinuxDocumentId.parse(UUID.randomUUID().toString()).contains(file));
    }

    @Test public void onlyCanonicalUtf8SegmentsCanAddressAChild() {
        for (String segment : new String[]{".", "..", "", "1:", "1:.", "1:..", "1:../x", "1:name/",
                "0a:x", "+1:x", "1:x/2:..", "1:bad\0name", "1:" + "é".repeat(128), "1:\ud800"})
            assertThrows(IllegalArgumentException.class, () -> LinuxDocumentId.parse(grant + "/" + segment));
        assertThrows(IllegalArgumentException.class, root::parent);
    }

    @Test public void sharingRequiresAnExplicitLinuxFolderAndUser() {
        for (String path : new String[]{"/", "", "/tmp/../root", "relative", "~other", "~/a//b"})
            assertThrows(IllegalArgumentException.class, () -> share(path, ""));
        assertThrows(IllegalArgumentException.class, () -> share("~", "--help"));
        assertEquals("Projects", share("~/Projects", "1000:1000").name());
        assertEquals("Linux", share("~", "me").name());
    }

    private LinuxShare share(String path, String user) {
        return new LinuxShare(grant, "local", "Linux", path, user, false, 1);
    }
}
