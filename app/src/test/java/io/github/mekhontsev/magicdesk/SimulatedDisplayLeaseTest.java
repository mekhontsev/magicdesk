package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;

import org.junit.Test;
import java.nio.charset.StandardCharsets;

public final class SimulatedDisplayLeaseTest {
    @Test public void overlayPublicationDoesNotEstablishWindowManagerReadiness() throws Exception {
        RuntimeSourceFixture.verify("""
                static final long START_TIMEOUT_MS=5, STATE_POLL_MS=1;
                static long now;
                static class android { static class os { static class SystemClock {
                    static long uptimeMillis(){return now;}
                }}}
                static class BoundedStateAwaiter {
                    enum Reason { DISPLAY_STATE }
                    static void pause(Reason reason,long duration){ now+=duration; }
                }
                static int findOverlayDisplayId(){ return now==0 ? -1 : 7; }
                static class ShellAccess {
                    static boolean unavailable;
                    static int readDisplayDensity(int id) throws IOException {
                        check(id==7, "unexpected display");
                        if(unavailable || now<2) throw new IOException("not ready");
                        return 160;
                    }
                }
                public static void verify() throws Exception {
                    check(awaitOverlayDisplay()==7 && now==2, "wrong readiness boundary");
                    ShellAccess.unavailable=true;
                    try { awaitOverlayDisplay(); throw new AssertionError("unobserved overlay accepted"); }
                    catch(IOException expected) { check(expected.getCause()!=null, "cause lost"); }
                }
                """ + RuntimeSourceFixture.methods("ExternalDisplayController", "awaitOverlayDisplay"));
    }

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
