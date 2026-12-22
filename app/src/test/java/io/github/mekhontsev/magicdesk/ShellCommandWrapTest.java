package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class ShellCommandWrapTest {
    @Test public void trailingBackslashCannotJoinTheStatusAssignment() throws Exception {
        var captured = new java.util.ArrayList<String>();
        try (var session = new ShellCommandSession("/", (command, sink) -> {
            captured.add(command);
            return new ShellCommandOutput.Result(0, "/", "", "", false);
        }, "test")) {
            session.execute("echo a \\");
        }
        var shell = new ProcessBuilder("sh", "-c", captured.get(0)).redirectErrorStream(true);
        String boundary = ShellCommandOutput.delimiter("__MAGICDESK_CWD_test__") + "0\t/\n";
        assertEquals("a\n" + boundary + boundary, FixtureCommand.output(shell, 0, 5000));
    }
}
