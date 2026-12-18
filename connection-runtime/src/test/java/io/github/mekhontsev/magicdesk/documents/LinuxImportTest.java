package io.github.mekhontsev.magicdesk.documents;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

public class LinuxImportTest {
    @Test public void retriesAndRestoredSharesSkipOnlyTheCommittedPrefix() {
        var first=new LinuxImport.Item("file.txt",() -> null);
        var second=new LinuxImport.Item("file.txt",() -> null);
        var third=new LinuxImport.Item("file.txt",() -> null);
        var original=List.of(first,second,third);
        var retry=LinuxImport.remaining(original,1);
        assertSame(second,retry.get(0));
        var restored=LinuxImport.remaining(original,2);
        assertEquals(List.of(third),restored);
        assertEquals(restored,LinuxImport.remaining(retry,1));
        assertThrows(IllegalArgumentException.class,() -> LinuxImport.remaining(original,3));
        assertThrows(IllegalArgumentException.class,() -> LinuxImport.remaining(original,-1));
    }

    @Test public void providersCannotSelectPathsHiddenFilesOrSpoofedNames() {
        for (String name : List.of("a/../b", "/etc/passwd", ".", "..", ".profile", "ab\ncd",
                "a\\b", "\u202eabc", "x\0y", "a".repeat(256), "\ud800"))
            assertEquals("file",LinuxImport.suggested(name,"file"));
        assertEquals("файл.txt",LinuxImport.suggested("файл.txt","file"));
        assertThrows(IllegalArgumentException.class, () -> new LinuxImport.Item("../save",null));
    }

    @Test public void collisionsKeepExtensionWithoutSplittingUtf8() {
        assertEquals("data.txt",LinuxImport.numbered("data.txt",0));
        assertEquals("data (2).txt",LinuxImport.numbered("data.txt",2));
        String name="я".repeat(125)+".txt";
        String next=LinuxImport.numbered(name,12);
        assertTrue(next.endsWith(" (12).txt"));
        LinuxDocumentId.requireName(next);
    }
}
