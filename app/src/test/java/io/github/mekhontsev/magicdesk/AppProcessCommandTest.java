package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class AppProcessCommandTest {
    @Test
    public void commandResolvesInstalledApkAndArguments() {
        final String command = AppProcessCommand.run(
                "io.github.mekhontsev.magicdesk.TestCommand",
                "one two");

        assertTrue(command.contains(
                "pm path io.github.mekhontsev.magicdesk"));
        assertTrue(command.contains(
                "CLASSPATH=\"$APK\" /system/bin/app_process / "
                        + AppProcessCommand.class.getName() + " "
                        + "io.github.mekhontsev.magicdesk.TestCommand one two"));
        assertFalse(command.contains("  one"));
    }

    @Test
    public void entryRunsOnlyMagicDeskCommandsWithTheirOwnArguments() throws Throwable {
        assertFalse(AppProcessCommand.isCommandClass(new String[0]));
        assertFalse(AppProcessCommand.isCommandClass(new String[]{"java.lang.Object"}));
        assertTrue(AppProcessCommand.isCommandClass(new String[]{RecordingCommand.class.getName()}));

        AppProcessCommand.runCommand(new String[]{RecordingCommand.class.getName(), "a", "b"});
        assertArrayEquals(new String[]{"a", "b"}, RecordingCommand.sArguments);

        // A command that fails keeps its own exception and exit path.
        final IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> AppProcessCommand.runCommand(new String[]{
                        RecordingCommand.class.getName(), "fail"}));
        assertSame(RecordingCommand.FAILURE, failure);
    }

    public static final class RecordingCommand {
        static final IllegalStateException FAILURE = new IllegalStateException("failed");
        static String[] sArguments;

        public static void main(final String[] args) {
            if (args.length == 1 && "fail".equals(args[0])) throw FAILURE;
            sArguments = args;
        }
    }

    @Test
    public void execUsesShellReplacement() {
        final String command = AppProcessCommand.exec(
                "io.github.mekhontsev.magicdesk.Watcher", "");

        assertTrue(command.contains("export CLASSPATH=\"$APK\""));
        assertTrue(command.endsWith(
                "exec /system/bin/app_process / " + AppProcessCommand.class.getName()
                        + " io.github.mekhontsev.magicdesk.Watcher"));
    }
}
