package io.github.mekhontsev.magicdesk.hosted;

import org.junit.Test;
import static org.junit.Assert.*;

public final class HostedProcessAdmissionTest {
    @Test public void admissionRequiresUidAndExactNonceAndCannotBeReplayed() {
        var admission = HostedProcessAdmission.transfer(2000);
        String nonce = admission.token;
        assertEquals(64, nonce.length());
        assertFalse(admission.expects(-1));
        assertFalse(admission.expects(0));
        assertTrue(admission.expects(2000));
        assertTrue(admission.routes(nonce));
        assertFalse(admission.accept(0, nonce));
        assertFalse(admission.accept(2000, null));
        assertFalse(admission.accept(2000, "x".repeat(64)));
        assertFalse(admission.accept(2000, nonce.substring(1)));
        assertTrue(admission.accept(2000, nonce));
        assertFalse(admission.expects(2000));
        assertFalse(admission.accept(2000, nonce));
    }

    @Test public void channelsUseIndependentSecrets() {
        var first = HostedProcessAdmission.transfer(2000);
        var second = HostedProcessAdmission.transfer(2000);
        assertNotEquals(first.token, second.token);
        assertFalse(second.accept(2000, first.token));
        assertTrue(second.accept(2000, second.token));
    }

    @Test public void serverChecksIdentityOnBothPhasesAndAfterCancellation() {
        var gate = HostedProcessAdmission.server(10123, "startup");
        assertTrue(gate.routes("startup"));
        assertFalse(gate.accept(-1, "startup"));
        assertTrue(gate.accept(10123, "startup"));
        assertFalse(gate.accept(2000, "startup"));
        assertFalse(gate.accept(10123, "changed"));
        assertTrue(gate.accept(10123, "startup"));
        gate.close();
        assertFalse(gate.routes("startup"));
        assertFalse(gate.accept(10123, "startup"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsUnknownIdentity() { HostedProcessAdmission.transfer(-1); }
}
