package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;

import org.junit.Test;
import java.nio.charset.StandardCharsets;

public final class SimulatedDisplayLeaseTest {
    @Test
    public void commandRestoresPreviousSettingOnEveryExit() {
        final String command = SimulatedDisplayLease.createCommand();

        assertTrue(command.contains(
                "settings get global overlay_display_devices"));
        assertTrue(command.contains("trap restore_overlay EXIT"));
        assertTrue(command.contains("HUP INT TERM"));
        assertTrue(command.contains(
                "settings delete global overlay_display_devices"));
        assertTrue(command.contains(
                "settings put global overlay_display_devices \"$previous\""));
        assertTrue(command.contains("'1920x1080/160'"));
    }

    private static String run(String fail, String previous) throws Exception {
        String script = """
                phase=open
                settings() {
                    case "$1" in
                        get) [ "$failure" != "$phase-read" ] || return 1
                             if [ "$phase" = open ]; then echo "$previousValue"
                             elif [ "$failure" = replaced ]; then echo foreign
                             else echo '1920x1080/160'; fi ;;
                        put|delete) echo "$phase:$1:$4" >&2
                             [ "$failure" != "$phase-write" ] || return 1; phase=close ;;
                    esac
                }
                failure=$1
                previousValue=$2
                """ + SimulatedDisplayLease.createCommand().replace("/system/bin/settings", "settings");
        var command = new ProcessBuilder("sh", "-c", script, "lease", fail, previous).redirectErrorStream(true);
        return new String(FixtureCommand.run(command, 5000).stdout, StandardCharsets.UTF_8);
    }

    @Test public void failedSnapshotCannotAcquireOrOverwriteAnUnknownSetting() throws Exception {
        String log = run("open-read", "foreign");
        assertFalse(log, log.contains("open:put") || log.contains("READY"));
    }

    @Test public void restoreRequiresAReadAndSuccessfulMutationOnlyWhileOwned() throws Exception {
        String ready = "MAGICDESK_SIMULATED_DISPLAY_READY";
        String restored = "MAGICDESK_SIMULATED_DISPLAY_RESTORED";
        for (String previous : new String[]{"null", "previous-mode"}) {
            String action = previous.equals("null") ? "close:delete:" : "close:put:previous-mode";
            String ok = run("ok", previous);
            assertTrue(ok, ok.contains(ready) && ok.contains(action) && ok.contains(restored));
            String write = run("close-write", previous);
            assertTrue(write, write.contains(ready) && write.contains(action));
            assertFalse(write, write.contains(restored));
        }
        String read = run("close-read", "null");
        assertTrue(read, read.contains(ready));
        assertFalse(read, read.contains("close:") || read.contains(restored));
        String foreign = run("replaced", "null");
        assertTrue(foreign, foreign.contains(ready) && foreign.contains(restored));
        assertFalse(foreign, foreign.contains("close:"));
    }
}
