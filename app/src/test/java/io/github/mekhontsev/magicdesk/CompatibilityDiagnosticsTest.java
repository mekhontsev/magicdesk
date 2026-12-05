package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class CompatibilityDiagnosticsTest {
    @Test public void manualInputDoesNotRequireDesktopShortcuts() {
        StringBuilder report = new StringBuilder();
        CompatibilityDiagnostics.appendShortcutCheck(report, 1, false, false);
        assertTrue(report.toString().startsWith("PASS [SHORTCUTS-001]"));
        assertTrue(report.toString().contains("display control without Desktop"));
        report.setLength(0);
        CompatibilityDiagnostics.appendShortcutCheck(report, 1, true, false);
        assertTrue(report.toString().startsWith("WARN [SHORTCUTS-001]"));
        report.setLength(0);
        CompatibilityDiagnostics.appendShortcutCheck(report, 1, true, true);
        assertTrue(report.toString().startsWith("PASS [SHORTCUTS-001]"));
    }

    @Test public void backendOnlyPassesForAnAdvertisedEntryWithItsPrerequisites() {
        for (boolean allowed : new boolean[] {false, true})
            for (boolean shell : new boolean[] {false, true})
                for (boolean setup : new boolean[] {false, true})
                    for (boolean entry : new boolean[] {false, true}) {
                        StringBuilder line = new StringBuilder();
                        CompatibilityDiagnostics.appendTransitionBackend(line, allowed, shell, setup,
                                FrameworkDesktopShellApi.fromHelp(entry ? "desktopmode moveTaskToDesk <taskId>" : null));
                        String expected = !allowed || !shell || !setup ? "WARN" : entry ? "PASS" : "INFO";
                        assertTrue(line.toString(), line.toString().startsWith(expected + " [NATIVE-DESKTOP-001]"));
                    }
    }

    @Test
    public void optionalWindowingPropertiesPreserveRawValuesWithoutClaimingSupport() {
        for (final String value : new String[] {"", "true", "false"}) {
            final String detail = CompatibilityDiagnostics.optionalWindowingPropertyValue(value);
            assertTrue(detail.contains("actual=" + (value.isEmpty() ? "<empty>" : value)));
            assertTrue(detail.contains("recommended=false"));
            assertTrue(detail.contains("does not block Desktop"));
            assertTrue(detail.contains("verified by the desktop self-test"));
            assertFalse(detail.contains("expected="));
        }
    }

    @Test
    public void readsOnlyBoundedRecentTailOfOversizedLog() throws Exception {
        final java.nio.file.Path file = java.nio.file.Files.createTempFile("events-", ".log");
        try {
            final String newest = "2026-09-06T00:00:00Z | TEST-001 | Latest event\n";
            java.nio.file.Files.writeString(file, "x".repeat(300_000) + '\n' + newest);
            final String tail = CompatibilityDiagnostics.readFile(file.toFile());
            assertEquals(128 * 1024, tail.length());
            assertEquals(newest, CompatibilityDiagnostics.filterRecordedEvents(tail));
        } finally {
            java.nio.file.Files.delete(file);
        }
    }

    @Test
    public void cleansTextWithoutSplittingSupplementaryCharacters() {
        assertEquals("a...", CompatibilityDiagnostics.cleanMultiline("a\uD83D\uDE00b", 2));
        assertEquals("a\uD83D\uDE00...", CompatibilityDiagnostics.cleanMultiline("a\uD83D\uDE00b", 3));
        assertEquals("ab", CompatibilityDiagnostics.cleanMultiline("a\u0000b", 2));
    }

    @Test
    public void coalescesInterleavedRecentSignatures() {
        assertFalse(CompatibilityDiagnostics.isDuplicate(
                "test-display-event"));
        assertFalse(CompatibilityDiagnostics.isDuplicate(
                "test-wallpaper-event"));
        assertTrue(CompatibilityDiagnostics.isDuplicate(
                "test-display-event"));
        assertTrue(CompatibilityDiagnostics.isDuplicate(
                "test-display-event"));
    }

    @Test
    public void boundsProcessSignatureIndex() {
        assertFalse(CompatibilityDiagnostics.isDuplicate(
                "bounded-event-0"));
        for (int index = 1; index <= 300; index++) {
            assertFalse(CompatibilityDiagnostics.isDuplicate(
                    "bounded-event-" + index));
        }

        assertFalse(CompatibilityDiagnostics.isDuplicate(
                "bounded-event-0"));
        assertTrue(CompatibilityDiagnostics.isDuplicate(
                "bounded-event-0"));
    }

    @Test
    public void removesStaticAuditStatesFromHistoricalEvents() {
        final String events =
                "2026-08-04 | PROFILE-001 | Unverified firmware\n"
                        + "2026-08-04 | SHIZUKU-001 | Server stopped\n"
                        + "2026-08-04 | SHELL-CONSOLE-002 | Launch failed\n"
                        + "2026-08-04 | PLATFORM-001 | Unsupported platform\n"
                        + "2026-08-04 | NUBIA-SCREEN-002 | Screen failed\n";

        assertEquals(
                "2026-08-04 | SHELL-CONSOLE-002 | Launch failed\n"
                        + "2026-08-04 | NUBIA-SCREEN-002 | Screen failed\n",
                CompatibilityDiagnostics.filterRecordedEvents(events));
    }

    @Test
    public void keepsLatestHistoricalDuplicateIncludingStackLines() {
        final String events =
                "2026-08-09T06:10:21Z | TEST-DISPLAY-001 | Denied\n"
                        + " at MagicDesk.read(MagicDesk.java:1)\n"
                        + "2026-08-09T06:14:04Z | WALLPAPER-001 | Missing\n"
                        + "2026-08-09T06:14:19Z | TEST-DISPLAY-001 | Denied\n"
                        + " at MagicDesk.read(MagicDesk.java:1)\n";

        assertEquals(
                "2026-08-09T06:14:04Z | WALLPAPER-001 | Missing\n"
                        + "2026-08-09T06:14:19Z | TEST-DISPLAY-001 | Denied\n"
                        + " at MagicDesk.read(MagicDesk.java:1)\n",
                CompatibilityDiagnostics.filterRecordedEvents(events));
    }

    @Test
    public void selectsNewestCompleteEventsWithinReportLimit() {
        final String events =
                "2026-08-09T06:10:21Z | OLD-001 | Old failure\n"
                        + " at Old.call(Old.java:1)\n"
                        + "2026-08-09T06:14:04Z | NEW-001 | New failure\n"
                        + " at New.call(New.java:2)\n";
        final String newest =
                "2026-08-09T06:14:04Z | NEW-001 | New failure\n"
                        + " at New.call(New.java:2)\n";

        assertEquals(
                newest,
                CompatibilityDiagnostics.selectRecentRecordedEvents(
                        events, newest.length()));
    }

    @Test
    public void ignoresPartialEventAtBeginningOfRotatedInput() {
        final String events =
                " at Truncated.call(Truncated.java:1)\n"
                        + "2026-08-09T06:14:04Z | NEW-001 | New failure\n";

        assertEquals(
                "2026-08-09T06:14:04Z | NEW-001 | New failure\n",
                CompatibilityDiagnostics.filterRecordedEvents(events));
    }

    @Test
    public void selectsNewestRuntimeEventsWithinReportLimit()
            throws Exception {
        final String oldEvent = new JSONObject()
                .put("id", 1)
                .put("operation", "old")
                .toString() + '\n';
        final String newEvent = new JSONObject()
                .put("id", 2)
                .put("operation", "new")
                .toString() + '\n';
        final JSONArray events = new JSONArray()
                .put(new JSONObject(oldEvent))
                .put(new JSONObject(newEvent));

        assertEquals(
                newEvent,
                CompatibilityDiagnostics.formatAutomationEvents(
                        events, newEvent.length()));
    }

    @Test
    public void retainsOnlyEightRecentProcessFailuresWithoutDroppingOtherEvents() {
        StringBuilder events = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            events.append("2026-10-15 | DESKTOP-PROCESS-CRASH-001 | Crash | pid=").append(i)
                    .append("\n at example.Main.run(Main.java:1)\n");
        }
        events.append("2026-10-15 | PANEL-004 | Panel failed\n");
        String selected = CompatibilityDiagnostics.selectRecentRecordedEvents(events.toString(), 64_000);
        assertEquals(8, selected.split("DESKTOP-PROCESS-CRASH-001", -1).length - 1);
        assertFalse(selected.contains("pid=3\n"));
        assertTrue(selected.contains("pid=4\n"));
        assertTrue(selected.contains("pid=11\n"));
        assertTrue(selected.contains("PANEL-004"));
    }

    @Test
    public void preservesCrashStackAsOneEventEvenWithSeparatorInMessage() {
        String event = "2026-10-15 | DESKTOP-PROCESS-CRASH-001 | Crash\n"
                + " message: a | b | c\n at example.Main.run(Main.java:1)\n";
        assertEquals(event, CompatibilityDiagnostics.selectRecentRecordedEvents(event, event.length()));
        assertEquals("", CompatibilityDiagnostics.selectRecentRecordedEvents(event, event.length() - 1));
    }
}
