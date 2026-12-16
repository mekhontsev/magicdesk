package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class GuestApplicationExportsTest {
    @Test public void initialBackupKeepsSelectedStoreWhenNameIsReused() throws Exception {
        var selected = new GuestEnvironmentCatalog.Entry("demo", "id-A", "alpine", "/library/instances/A",
                DesktopExecBackend.APP);
        var commands = new ArrayList<String>();
        String backup = "'shroot' 'backup' '/library/instances/A' '/tmp/Linux backup'";
        for (boolean removed : List.of(false, true)) {
            try (var session = new ShellCommandSession("/", (command, stdout) -> {
                commands.add(command);
                // Only the captured store disappeared. The reused name would still succeed.
                boolean missing = removed && command.lines().anyMatch(backup::equals);
                return new ShellCommandOutput.Result(missing ? 1 : 0, "/", missing ? "missing A" : "", "", false);
            }, "test")) {
                if (removed) {
                    var error = assertThrows(IOException.class,
                            () -> GuestApplicationExports.writeBackup(session, selected, "/tmp/Linux backup"));
                    assertEquals("missing A", error.getMessage());
                } else {
                    GuestApplicationExports.writeBackup(session, selected, "/tmp/Linux backup");
                }
            }
        }
        assertEquals(2, commands.size());
        for (String command : commands) assertTrue(command.lines().anyMatch(backup::equals));
    }
}
