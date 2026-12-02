package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class ShellPhoneStatusBarPolicyTest {
    private static final int PHONE = 0;
    private static final int EXTERNAL = 7;
    private static final int NONE = -1;

    private static final class RecordingBackend implements ShellPhoneStatusBarPolicy.Backend {
        final List<String> calls = new ArrayList<>();
        boolean fail;

        @Override public void hideTrayContent() {
            calls.add("hide");
            if (fail) throw new IllegalStateException("statusbar unavailable");
        }

        @Override public void restore() {
            calls.add("restore");
            if (fail) throw new IllegalStateException("statusbar unavailable");
        }
    }

    @Test public void hidesOnlyForThePhoneDesktopAndRestoresOnReconfiguration() {
        final RecordingBackend backend = new RecordingBackend();
        final List<String> errors = new ArrayList<>();
        final ShellPhoneStatusBarPolicy policy = new ShellPhoneStatusBarPolicy(backend, errors::add);

        policy.configure(EXTERNAL);
        assertTrue(backend.calls.isEmpty());

        policy.configure(PHONE);
        policy.configure(PHONE);
        assertEquals(List.of("hide"), backend.calls);
        assertTrue(policy.isHidden());

        policy.configure(NONE);
        assertEquals(List.of("hide", "restore"), backend.calls);
        assertFalse(policy.isHidden());
        assertTrue(errors.isEmpty());
    }

    @Test public void fullscreenConcealedTrayReturnsSystemUiContent() {
        final RecordingBackend backend = new RecordingBackend();
        final ShellPhoneStatusBarPolicy policy = new ShellPhoneStatusBarPolicy(backend, message -> { });
        policy.configure(PHONE);
        policy.setTrayVisible(false);
        assertFalse(policy.isHidden());
        policy.configure(PHONE);
        assertFalse(policy.isHidden());
        policy.setTrayVisible(true);
        assertTrue(policy.isHidden());
        assertEquals(List.of("hide", "restore", "hide"), backend.calls);
    }

    @Test public void trayStateOutsideAPhoneDesktopDoesNotHideAndResetsForTheNextSession() {
        final RecordingBackend backend = new RecordingBackend();
        final ShellPhoneStatusBarPolicy policy = new ShellPhoneStatusBarPolicy(backend, message -> { });
        policy.setTrayVisible(true);
        assertTrue(backend.calls.isEmpty());

        policy.configure(PHONE);
        policy.setTrayVisible(false);
        policy.configure(NONE);
        policy.configure(PHONE);
        assertTrue(policy.isHidden());
        assertEquals(List.of("hide", "restore", "hide"), backend.calls);
    }

    @Test public void closeRestoresOnlyAnActiveRecord() {
        final RecordingBackend backend = new RecordingBackend();
        final ShellPhoneStatusBarPolicy policy = new ShellPhoneStatusBarPolicy(backend, message -> { });
        policy.close();
        assertTrue(backend.calls.isEmpty());

        policy.configure(PHONE);
        policy.close();
        assertEquals(List.of("hide", "restore"), backend.calls);
    }

    @Test public void failureIsReportedWithoutClaimingTheBarHiddenAndRetries() {
        final RecordingBackend backend = new RecordingBackend();
        final List<String> errors = new ArrayList<>();
        final ShellPhoneStatusBarPolicy policy = new ShellPhoneStatusBarPolicy(backend, errors::add);
        backend.fail = true;

        policy.configure(PHONE);
        assertFalse(policy.isHidden());
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).contains("could not hide"));

        backend.fail = false;
        policy.configure(PHONE);
        assertTrue(policy.isHidden());
        assertEquals(List.of("hide", "hide"), backend.calls);
    }
}
