package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.Test;

public final class AutomationAppearanceTest {
    @Test public void aDelayedReplyReportsItsOwnRevisionAndPreviewNotASubsequentOne() throws Exception {
        for (String scope : new String[]{null, "test:display"}) {
            var base = WorkspaceAppearance.defaults();
            var first = scope == null ? base.preview(ShellAppearance.preset("light"))
                    : base.preview(scope, "{\"backdrop\":{\"opacity\":0.5}}");
            String id = scope == null ? first.snapshot().previewId() : first.snapshot(scope).previewId();
            var replacement = scope == null ? first.cancel(id).preview(ShellAppearance.preset("dark"))
                    : first.cancel(scope, id).preview(scope, "{}");
            var later = AutomationAppearance.state(scope, replacement);
            var receipt = AutomationAppearance.state(scope, first);
            assertEquals(id, receipt.getString("previewId"));
            assertNotEquals(id, later.getString("previewId"));
            assertTrue(receipt.getLong("revision") < later.getLong("revision"));
            if (scope != null) assertEquals(0.5, receipt.getJSONObject("patch")
                    .getJSONObject("backdrop").getDouble("opacity"), 0);
        }
    }

    @Test public void onlyExplicitSupportedFileFormatsAreAccepted() throws Exception {
        assertEquals("zip", AutomationAppearance.format(new JSONObject()));
        assertEquals("json", AutomationAppearance.format(new JSONObject().put("format", "json")));
        assertThrows(IllegalArgumentException.class, () -> AutomationAppearance.format(new JSONObject().put("format", "html")));
    }
    @Test public void absentScopeIsGlobalButExplicitInvalidScopesFail() throws Exception {
        assertNull(AutomationAppearance.workspaceKey(new JSONObject()));
        assertEquals("portable:workspace", AutomationAppearance.workspaceKey(new JSONObject().put("workspaceKey", "portable:workspace")));
        for (String value : new String[] {"", " ", "local\nworkspace", " local"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> AutomationAppearance.workspaceKey(new JSONObject().put("workspaceKey", value)));
        }
    }

    @Test public void documentResolutionUsesTheSelectedScopeContract() throws Exception {
        assertEquals(ShellAppearance.preset("light"), AutomationAppearance.resolve("{\"version\":7,\"preset\":\"light\"}", null));
        assertThrows(IllegalArgumentException.class,
                () -> AutomationAppearance.resolve("{\"preset\":\"light\"}", "portable:workspace"));
        assertEquals(AppearanceStore.current(), AutomationAppearance.resolve("{}", "portable:workspace"));
    }
}
