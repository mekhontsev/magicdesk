package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import static org.junit.Assert.*;

public final class GlobalAppearancePreviewTest {
    @Test public void previewDoesNotPersistAndRestartRetainsTheCommittedTheme() throws Exception {
        var dark = ShellAppearance.defaults(); var light = ShellAppearance.preset("light");
        var store = WorkspaceAppearance.defaults().preview(light);
        String id = store.snapshot().previewId();
        assertEquals(light, store.snapshot().current());
        assertEquals(dark, store.snapshot().committed());
        var restored = WorkspaceAppearance.restore(store.savedGlobal(), store.savedOverrides());
        assertEquals(dark, restored.snapshot().current());
        assertNull(restored.snapshot().previewId());
        store = store.cancel(id);
        assertEquals(dark, store.snapshot().current()); assertNull(store.snapshot().previewId());
    }
    @Test public void confirmedPreviewCannotBeCancelledAndStaleOwnerCannotUndoLaterChanges() throws Exception {
        var pending = WorkspaceAppearance.defaults().preview(ShellAppearance.preset("light"));
        String id = pending.snapshot().previewId();
        var store = pending.confirm(id);
        assertEquals(ShellAppearance.preset("light"), store.snapshot().committed());
        assertThrows(IllegalArgumentException.class, () -> store.cancel(id));
        var next = store.preview(ShellAppearance.defaults());
        String second = next.snapshot().previewId();
        var replaced = next.apply(ShellAppearance.preset("contrast"));
        assertThrows(IllegalArgumentException.class, () -> replaced.cancel(second));
        assertEquals(ShellAppearance.preset("contrast"), replaced.snapshot().current());
    }
    @Test public void overlappingPreviewsAreRejectedWithoutReplacingTheFirst() throws Exception {
        var store = WorkspaceAppearance.defaults().preview(ShellAppearance.preset("light"));
        String id = store.snapshot().previewId();
        assertThrows(IllegalStateException.class, () -> store.preview(ShellAppearance.preset("contrast")));
        assertEquals(id, store.snapshot().previewId());
        assertEquals(1, store.snapshot().revision());
    }
}
