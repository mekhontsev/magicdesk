package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class TerminalTaskLabelTest {
    @Test
    public void foregroundApplicationReplacesGenericTerminalName() {
        assertEquals(
                "nvim",
                TerminalTaskLabel.resolve(
                        "Termux",
                        new TerminalProcessInfo(123L, 123L, "/bin/nvim"),
                        ""));
    }

    @Test
    public void oscTitleAddsApplicationContext() {
        assertEquals(
                "nvim - notes.md",
                TerminalTaskLabel.resolve(
                        "Termux",
                        new TerminalProcessInfo(123L, 123L, "nvim"),
                        "notes.md"));
    }

    @Test
    public void interactiveShellRetainsBackendIdentity() {
        assertEquals(
                "Termux - home",
                TerminalTaskLabel.resolve(
                        "Termux",
                        new TerminalProcessInfo(123L, 123L, "bash"),
                        "home"));
        assertEquals("Console - home", TerminalTaskLabel.resolve("Console",
                new TerminalProcessInfo(123L, 123L, "/apk/lib/arm64/libmagicdesk_mksh.so"), "home"));
    }

    @Test
    public void unsafeTitleCharactersAreCollapsed() {
        assertEquals(
                "mc - left right",
                TerminalTaskLabel.resolve(
                        "Termux",
                        new TerminalProcessInfo(123L, 123L, "mc"),
                        "left\u001b\nright"));
    }

    @Test
    public void applicationTitleDoesNotRepeatExecutable() {
        assertEquals(
                "mc [user@host]:~",
                TerminalTaskLabel.resolve(
                        "Termux Console",
                        new TerminalProcessInfo(123L, 123L, "mc"),
                        "mc [user@host]:~"));
    }

    @Test public void executableCannotReorderTheDisplayedTaskLabel() {
        var process = new TerminalProcessInfo(10, 10, "/bin/abc\u202Edef");
        assertEquals("abcdef", TerminalTaskLabel.resolve("Console", process, ""));
    }

    @Test public void truncationNeverSplitsSupplementaryCharacters() {
        String supplementary = "\ud83d\ude80";
        String label = "x".repeat(95);
        assertEquals(label + " : shell", TerminalTaskLabel.named(label + supplementary, "shell"));
        assertEquals("x".repeat(94) + supplementary, TerminalTaskLabel.resolve("x".repeat(94) + supplementary, null, ""));
        assertEquals("x".repeat(127), new TerminalProcessInfo(10, 10, "x".repeat(127) + supplementary).executable);
    }
}
