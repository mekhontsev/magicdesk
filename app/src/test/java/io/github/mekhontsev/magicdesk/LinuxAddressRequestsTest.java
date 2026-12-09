package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class LinuxAddressRequestsTest {
    @Test public void webAndMailAddressesAreAccepted() {
        assertEquals("https://example.org/a?b=c#d", LinuxAddressRequests.normalize("https://example.org/a?b=c#d"));
        assertEquals("HTTP://Example.org", LinuxAddressRequests.normalize("HTTP://Example.org"));
        assertEquals("mailto:someone@example.org?subject=Hi",
                LinuxAddressRequests.normalize("mailto:someone@example.org?subject=Hi"));
        // Non-ASCII characters are percent-encoded before Android parses the address.
        assertEquals("https://example.org/%C3%A9", LinuxAddressRequests.normalize("https://example.org/é"));
    }

    @Test public void otherDestinationsAndAmbiguousFormsAreRejected() {
        for (String value : new String[] {null, "", "file:///etc/passwd", "intent:#Intent;component=a/b;end",
                "content://media/external", "javascript:alert(1)", "https:relative", "https:///no-host",
                "https://user:secret@example.org/", "mailto:", "example.org", "https://example.org/a b",
                "https://example.org/\nnext", "https://example.org/\u0085", "ftp://example.org/"}) {
            assertThrows(String.valueOf(value), IllegalArgumentException.class, () -> LinuxAddressRequests.normalize(value));
        }
        String longest = "https://example.org/" + "a".repeat(LinuxAddressRequests.MAX_LENGTH - 20);
        assertEquals(longest, LinuxAddressRequests.normalize(longest));
        assertThrows(IllegalArgumentException.class, () -> LinuxAddressRequests.normalize(longest + "a"));
    }

    @Test public void burstsAreBoundedAndRefillOverTime() {
        var burst = new LinuxAddressRequests.Burst();
        for (int i = 0; i < LinuxAddressRequests.BURST; i++) assertTrue(burst.admit(1_000));
        assertFalse(burst.admit(1_000));
        assertFalse(burst.admit(1_000 + LinuxAddressRequests.REFILL_MILLIS - 1));
        assertTrue(burst.admit(1_000 + LinuxAddressRequests.REFILL_MILLIS));
        assertFalse(burst.admit(1_000 + LinuxAddressRequests.REFILL_MILLIS));
        // A clock that moves backwards never adds capacity.
        assertFalse(burst.admit(0));
        long later = 1_000 + LinuxAddressRequests.REFILL_MILLIS * 100;
        for (int i = 0; i < LinuxAddressRequests.BURST; i++) assertTrue(burst.admit(later));
        assertFalse(burst.admit(later));
    }
}
