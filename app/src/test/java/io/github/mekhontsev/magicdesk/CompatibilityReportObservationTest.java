package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.util.HashMap;
import org.junit.Test;

public final class CompatibilityReportObservationTest {
    @Test public void manualEvidenceHasOneFirmwareAndOneInstantAcrossReportFormats() throws Exception {
        var prefs = new HashMap<String, Object>();
        prefs.put("fingerprint", "build-a");
        prefs.put("target", "WIRED");
        prefs.put("state.WIRED.CAPTURE", "PASS");
        prefs.put("state.PHONE.CAPTURE", 99);
        var saved = new CompatibilityOnboardingStore.Snapshot("build-a", prefs);
        prefs.put("state.WIRED.CAPTURE", "FAIL");
        var wired = saved.record(CompatibilityOnboardingStore.Target.WIRED);
        assertEquals(CompatibilityOnboardingStore.State.PASS, wired.states.get(CompatibilityOnboardingStore.Check.CAPTURE));
        assertThrows(UnsupportedOperationException.class, () -> wired.states.clear());
        var text = new StringBuilder();
        saved.appendReport(text);
        assertTrue(text.toString().contains("PASS [capture]"));
        var json = saved.toJson();
        assertEquals("wired", json.getString("selectedTarget"));
        var checks = json.getJSONArray("targets").getJSONObject(CompatibilityOnboardingStore.Target.WIRED.ordinal())
                .getJSONArray("checks");
        assertEquals("pass", checks.getJSONObject(CompatibilityOnboardingStore.Check.CAPTURE.ordinal()).getString("state"));
        assertEquals(CompatibilityOnboardingStore.State.NOT_TESTED,
                saved.record(CompatibilityOnboardingStore.Target.PHONE).states.get(CompatibilityOnboardingStore.Check.CAPTURE));
        var ota = new CompatibilityOnboardingStore.Snapshot("build-b", prefs);
        assertEquals(CompatibilityOnboardingStore.Target.PHONE, ota.target);
        assertEquals(CompatibilityOnboardingStore.State.NOT_TESTED,
                ota.record(CompatibilityOnboardingStore.Target.WIRED).states.get(CompatibilityOnboardingStore.Check.CAPTURE));
    }

    @Test public void submissionAndProvenanceStayAtCaptureInstant() throws Exception {
        DesktopWindowTransitionProvenance.resetForTests(() -> 100);
        try {
            var request = DesktopWindowTransitionRequest.enterFullscreen(3, 17, 240, "test");
            DesktopWindowTransitionDiagnostics.recordSubmission(request, true);
            DesktopWindowTransitionProvenance.noteMagicDeskCommand(request);
            DesktopWindowTransitionProvenance.classify(17, "freeform", "fullscreen");
            var saved = DesktopWindowTransitionDiagnostics.snapshot();
            DesktopWindowTransitionDiagnostics.recordSubmission(request, false);
            DesktopWindowTransitionProvenance.noteMagicDeskCommand(request);
            assertEquals(DesktopWindowTransitionProvenance.Source.UNKNOWN,
                    DesktopWindowTransitionProvenance.classify(17, "fullscreen", null).source);
            var live = DesktopWindowTransitionDiagnostics.snapshot();
            assertEquals(saved.declined() + 1, live.declined());
            assertEquals("magicdesk-command", saved.toJson().getJSONObject("provenance").getString("lastSource"));
            assertEquals("unknown", live.toJson().getJSONObject("provenance").getString("lastSource"));
            var text = new StringBuilder();
            saved.appendReport(text);
            assertTrue(text.toString().contains("declined=" + saved.declined() + "\n"));
            assertTrue(text.toString().contains("source=magicdesk-command task=17"));
        } finally { DesktopWindowTransitionProvenance.resetForTests(); }
    }
}
