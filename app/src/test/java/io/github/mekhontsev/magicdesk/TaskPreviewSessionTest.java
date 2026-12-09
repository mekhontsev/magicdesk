package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public final class TaskPreviewSessionTest {
    @Test public void eachTaskIsCapturedOncePerPresentation() {
        final TaskPreviewSession<String> session = new TaskPreviewSession<>();
        assertEquals(List.of(1, 2), session.claim(List.of(1, 2)));
        // Alt+Tab repopulates the overview on every step; only new windows are captured.
        assertEquals(List.of(3), session.claim(List.of(2, 3, 1)));
        assertEquals(List.of(), session.claim(List.of(1, 2, 3)));
    }

    @Test public void repopulatedTilesReuseTheirPreview() {
        final TaskPreviewSession<String> session = new TaskPreviewSession<>();
        final String preview = "preview";
        assertTrue(session.publish(7, preview));
        assertSame(preview, session.preview(7));
        assertNull(session.preview(8));
        assertFalse("a missing frame is not a preview", session.publish(8, null));
    }

    @Test public void dismissalDropsPreviewsAndLateCaptures() {
        final TaskPreviewSession<String> session = new TaskPreviewSession<>();
        session.claim(List.of(1, 2));
        session.publish(1, "first");
        session.close();
        assertFalse(session.isOpen());
        assertNull(session.preview(1));
        assertFalse(session.publish(2, "late"));
        assertNull(session.preview(2));
        assertEquals(List.of(), session.claim(List.of(3)));
    }

    @Test public void theNextPresentationCapturesAgain() {
        final TaskPreviewSession<String> first = new TaskPreviewSession<>();
        first.claim(List.of(1));
        first.close();
        assertEquals(List.of(1), new TaskPreviewSession<String>().claim(List.of(1)));
    }
}
