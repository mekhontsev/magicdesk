package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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

    public static final class LingeringCommand {
        public static void main(String[] args) {
            Thread worker = new Thread(() -> {
                try { new CountDownLatch(1).await(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            });
            worker.setDaemon(false);
            worker.start();
            if (args.length != 0) throw new IllegalStateException("failed with live worker");
            System.out.print("completed with live worker");
        }
    }

    @Test public void processEndsOnSuccessAndFailureDespiteBackgroundThread() throws Exception {
        var production = Path.of(AppProcessCommand.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var fixtures = Path.of(LingeringCommand.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        for (boolean fail : new boolean[]{false, true}) {
            var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", production + java.io.File.pathSeparator + fixtures,
                    AppProcessCommand.class.getName(), LingeringCommand.class.getName()).redirectErrorStream(true);
            if (fail) command.command().add("fail");
            var child = command.start();
            try {
                assertTrue("main returned but the process stayed alive", child.waitFor(10, TimeUnit.SECONDS));
                org.junit.Assert.assertEquals(fail ? 1 : 0, child.exitValue());
                String output = new String(child.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                assertTrue(output, output.contains(fail ? "failed with live worker" : "completed with live worker"));
            } finally { child.destroyForcibly(); }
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
