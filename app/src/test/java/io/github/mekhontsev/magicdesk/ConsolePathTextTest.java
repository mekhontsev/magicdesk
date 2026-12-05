package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.util.List;

public final class ConsolePathTextTest {
    @Test
    public void quotesDroppedPathsAsIndividualShellArguments() {
        assertEquals(
                "'/storage/emulated/0/My file.txt' "
                        + "'/storage/emulated/0/it'\"'\"'s here'",
                ConsolePathText.quotePaths(List.of(
                        "/storage/emulated/0/My file.txt",
                        "/storage/emulated/0/it's here")));
    }

    @Test
    public void droppedPathsKeepSupplementaryCharactersAndShellSyntaxLiteral() {
        assertEquals("'/tmp/\ud83d\ude80;$(id)'",
                ConsolePathText.quotePaths(List.of("/tmp/./\ud83d\ude80;$(id)")));
    }

    @Test
    public void droppedPathsRejectMissingRelativeAndNulValues() {
        assertThrows(IllegalArgumentException.class, () -> ConsolePathText.quotePaths(null));
        assertThrows(IllegalArgumentException.class, () -> ConsolePathText.quotePaths(List.of()));
        for (final String path : List.of("relative", "/tmp\0other")) {
            assertThrows(IllegalArgumentException.class,
                    () -> ConsolePathText.quotePaths(List.of(path)));
        }
    }

    @Test
    public void resolvesRelativeSelectedPath() {
        assertEquals("/storage/emulated/0/Download/report.txt",
                ConsolePathText.parseSelection("../Download/report.txt").resolve("/storage/emulated/0/Desktop"));
    }

    @Test
    public void terminalPathTextNeverDropsOrConvertsPartOfAFileName() {
        for (char control : new char[]{'\t', '\r', '\n', 27, 127, 0x85}) {
            String name = "first" + control + "last";
            assertThrows(IllegalArgumentException.class, () -> ConsolePathText.quotePaths(List.of("/tmp/" + name)));
            String attachment = TerminalFilesEnvironment.quotePath("/tmp/" + name, "photo.jpg");
            assertThrows(IllegalArgumentException.class, () -> ConsolePathText.requirePrintable(attachment));
        }
    }

    @Test
    public void selectedAbsoluteAndQuotedPathsDoNotDependOnWorkingDirectory() {
        assertEquals("/tmp/space name",
                ConsolePathText.parseSelection("'/tmp/space name'").resolve(null));
        assertEquals("/tmp/file",
                ConsolePathText.parseSelection(" \"/tmp/file\" ").resolve(""));
        assertEquals("/tmp/\ud83d\ude80",
                ConsolePathText.parseSelection("\ud83d\ude80").resolve("/tmp"));
        assertThrows(IllegalArgumentException.class, () -> ConsolePathText.parseSelection("'relative'").resolve(""));
    }

    @Test
    public void selectedPathRejectsEmptyMultilineAndNulText() {
        for (final String text : new String[]{null, "", "  ", "''", "x\ny", "x\ry", "x\0y", "\0/valid"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> ConsolePathText.parseSelection(text));
        }
    }
}
