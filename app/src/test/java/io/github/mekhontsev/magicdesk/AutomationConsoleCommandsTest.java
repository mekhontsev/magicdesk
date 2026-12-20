package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.util.ArrayList;
import org.json.JSONObject;
import org.junit.Test;

public final class AutomationConsoleCommandsTest {
    private static final String ID = "console_command_1234";

    @Test public void disconnectDoesNotReplayOrLoseTheConfirmedDirectory() throws Exception {
        var calls = new ArrayList<String>();
        var queue = new ArrayList<Runnable>();
        var shell = new ShellCommandSession("/", (command, stdout) -> {
            calls.add(command);
            return new ShellCommandOutput.Result(42, "/tmp", "result", "", false);
        }, "test");
        try (var ops = new AutomationOperations(); var commands = new AutomationConsoleCommands(shell)) {
            commands.submit("c", ID, "cd /tmp", ops, queue::add);
            assertEquals(ID, commands.describe(new JSONObject()).getString("activeOperationId"));
            assertFalse(ops.require(ID).status(0).getBoolean("completed"));
            assertThrows(IllegalArgumentException.class, () -> commands.execute("unexpected", null));
            assertThrows(IllegalArgumentException.class, () -> commands.cancel("wrong"));
            queue.remove(0).run();
            var result = ops.require(ID).status(0);
            assertEquals("failed", result.getString("state"));
            assertEquals(42, result.getInt("exitCode"));
            assertEquals("result", result.getString("output"));
            assertEquals("/tmp", result.getString("workingDirectory"));
            assertThrows(IllegalArgumentException.class, () -> commands.submit("c", ID, "again", ops, queue::add));
            assertEquals(1, calls.size());
            assertTrue(queue.isEmpty());
            commands.execute("pwd", null);
            assertFalse(calls.get(1).contains("cd -- "));
        }
    }

    @Test public void cancellationAndCloseBeforeDispatchNeverExecuteOrCancelTheNextCommand() throws Exception {
        for (boolean close : new boolean[]{false, true}) {
            var queue = new ArrayList<Runnable>();
            var shell = new ShellCommandSession("/", (command, stdout) -> {
                assertTrue(command.contains("next"));
                return new ShellCommandOutput.Result(0, "/", "ok", "", false);
            }, "test");
            try (var ops = new AutomationOperations(); var commands = new AutomationConsoleCommands(shell)) {
                commands.submit("c", ID, "unexpected", ops, queue::add);
                if (close) commands.close(); else commands.cancel(ID);
                queue.remove(0).run();
                assertEquals("cancelled", ops.require(ID).status(0).getString("state"));
                if (!close) assertEquals("ok", commands.execute("next", null).output());
            }
        }
    }

    @Test public void catalogSeparatesBackgroundReceiptsFromTerminalDelivery() throws Exception {
        var args = new JSONObject().put("sessionId", "c").put("operationId", ID);
        AutomationCommandCatalog.check("console.cancel", args);
        args.put("command", "pwd");
        AutomationCommandCatalog.check("console.execute", args);
        args.put("stdout", new JSONObject().put("terminalId", "t"));
        assertThrows(IllegalArgumentException.class, () -> AutomationCommandCatalog.check("console.execute", args));
    }
}
