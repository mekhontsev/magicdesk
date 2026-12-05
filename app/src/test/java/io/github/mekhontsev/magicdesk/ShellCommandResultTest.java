package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;

import org.junit.Test;

public final class ShellCommandResultTest {
    @Test
    public void completeOutputPreservesLines() throws Exception {
        final ShellCommandResult result = new ShellCommandResult(0, "line one\nline two\n");

        assertEquals(0, result.exitCode);
        assertEquals("line one\nline two\n", result.successfulOutput());
    }

    @Test
    public void preservesNonZeroExitCodeAndOutput() throws Exception {
        final ShellCommandResult result = new ShellCommandResult(7, "permission denied");

        assertEquals(7, result.exitCode);
        assertEquals("permission denied", result.output);
        assertEquals("permission denied", result.completeOutput());
        assertThrows(IOException.class, result::successfulOutput);
    }

    @Test
    public void successfulExitDoesNotMakeAPartialResultComplete() throws Exception {
        String marker = "[MagicDesk: command output truncated]";
        assertEquals(marker, new ShellCommandResult(0, marker, false).successfulOutput());
        var partial = new ShellCommandResult(0, "prefix", true);
        assertEquals(0, partial.exitCode);
        assertEquals("prefix", partial.output);
        assertThrows(IOException.class, partial::successfulOutput);
        assertThrows(IOException.class, partial::completeOutput);
    }
}
