package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class PrivateTextJournalTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void byteLimitAppliesBeforeReplacingTheLastReadableRecord() throws Exception {
        var path = temporary.getRoot().toPath().resolve("record");
        var json = "\"\u20ac\"";
        PrivateTextJournal.write(path, json, 5);
        assertEquals(json, PrivateTextJournal.read(path, 5));
        assertThrows(IOException.class, () -> PrivateTextJournal.write(path, json + " ", 5));
        assertEquals(json, PrivateTextJournal.read(path, 5));
        assertThrows(IOException.class, () -> PrivateTextJournal.read(path, 4));
    }

    @Test public void failedPublicationRemovesOnlyItsStagingFile() throws Exception {
        var target = Files.createDirectory(temporary.getRoot().toPath().resolve("busy"));
        var child = Files.createFile(target.resolve("owned"));
        assertThrows(IOException.class, () -> PrivateTextJournal.write(target, "{}", 2));
        assertTrue(Files.exists(child));
        assertFalse(Files.exists(target.resolveSibling("busy.new")));
    }
}
