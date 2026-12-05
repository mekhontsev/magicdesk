package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import org.junit.Test;
import org.json.JSONObject;
import io.github.mekhontsev.magicdesk.hosted.HostedWindowLayout;
import io.github.mekhontsev.magicdesk.hosted.HostedMaximization;
import io.github.mekhontsev.magicdesk.hosted.HostedWindowInteraction;

public final class AutomationGraphicalStateTest {
    @Test public void hostSelectionRequiresTheRequestedDisplayAndTaskTogether() throws Exception {
        var hosts = new org.json.JSONArray();
        for (int display : new int[]{0, 8}) for (int window : new int[]{0, 7})
            hosts.put(new JSONObject().put("wholeDesktop", window == 0).put("taskId", 40 + display + window)
                    .put("displayId", display).put("windowId", window).put("attached", display == 8));
        for (int window : new int[]{0, 7}) {
            var args = new JSONObject();
            assertEquals(2, AutomationGraphicsObservation.matchingHosts(hosts, window, args, false).length());
            var attached = AutomationGraphicsObservation.matchingHosts(hosts, window, args, true);
            assertEquals(1, attached.length());
            assertEquals(8, attached.getJSONObject(0).getInt("displayId"));
            args.put("displayId", 8);
            var exact = AutomationGraphicsObservation.matchingHosts(hosts, window, args, true);
            assertEquals(1, exact.length());
            assertEquals(8, exact.getJSONObject(0).getInt("displayId"));
            args.put("taskId", 40 + window);
            assertEquals(0, AutomationGraphicsObservation.matchingHosts(hosts, window, args, true).length());
            args.put("displayId", 0);
            assertEquals(0, AutomationGraphicsObservation.matchingHosts(hosts, window, args, true).length());
            assertEquals(1, AutomationGraphicsObservation.matchingHosts(hosts, window, args, false).length());
        }
    }

    @Test public void outputReadinessUsesThePublishedOutputAndExactWindow() throws Exception {
        var outputs = new org.json.JSONArray()
                .put(new JSONObject().put("windowId", 0).put("ready", false))
                .put(new JSONObject().put("windowId", 7).put("ready", true));
        var args = new JSONObject();
        assertTrue(AutomationGraphicsObservation.hasReadyOutput(outputs, args));
        assertFalse(AutomationGraphicsObservation.hasReadyOutput(outputs, args.put("windowId", 0)));
        assertTrue(AutomationGraphicsObservation.hasReadyOutput(outputs, args.put("windowId", 7)));
        assertFalse(AutomationGraphicsObservation.hasReadyOutput(outputs, args.put("windowId", 8)));
    }

    @Test public void familyWaitRequiresContentAndNeverAcceptsUnmappedMembers() throws Exception {
        var args = new JSONObject().put("condition", "graphics_family_present").put("sessionId", "s")
                .put("windowId", 5).put("memberType", "dialog");
        AutomationCommandCatalog.check("wait_for_state", args);
        AutomationGraphicsObservation.validate("graphics_family_present", args);
        assertFalse(new McpAccessPolicy(java.util.Set.of()).allows("wait_for_state", args));
        assertTrue(new McpAccessPolicy(java.util.Set.of("content")).allows("wait_for_state", args));
        assertEquals(McpAccessPolicy.Permission.CONTENT, McpAccessPolicy.required("wait_for_state", args));
        assertEquals(5000, DesktopAutomationController.waitInterval("graphics_family_present", 5000, false));
        var nodes = new org.json.JSONArray().put(new JSONObject().put("id", 6).put("mapped", false).put("type", "dialog"))
                .put(new JSONObject().put("id", 7).put("mapped", true).put("type", "dialog"))
                .put(new JSONObject().put("id", 8).put("mapped", true).put("type", "normal"));
        var family = new JSONObject().put("windows", nodes);
        assertEquals(7, AutomationGraphicsFamilyObservation.matching(family, args).getJSONObject(0).getLong("id"));
        args.put("memberId", 6);
        assertEquals(0, AutomationGraphicsFamilyObservation.matching(family, args).length());
        assertThrows(IllegalArgumentException.class, () -> AutomationGraphicsObservation.validate("display_present", args));
        args.put("memberId", -1);
        assertThrows(IllegalArgumentException.class, () -> AutomationGraphicsObservation.validate("graphics_family_present", args));
    }
    @Test public void requestsAreNotObservedStates() throws Exception {
        var control = new GraphicalSessions.Control(7, true, null, 8, HostedMaximization.HORIZONTAL, null,
                new HostedWindowInteraction(9, HostedWindowInteraction.Action.MINIMIZE, true));
        var window = AutomationGraphics.window(new GraphicalSessions.Window(31, "Editor", true, "editor", "application", HostedWindowLayout.NONE, control));
        assertTrue(window.getJSONObject("fullscreen").getBoolean("requested"));
        assertTrue(window.getJSONObject("fullscreen").isNull("actual"));
        assertEquals("horizontal", window.getJSONObject("maximization").getString("requested"));
        assertTrue(window.getJSONObject("maximization").isNull("actual"));
        assertEquals(31, window.getLong("windowId"));
        assertFalse(window.has("taskId"));
        assertEquals("minimize", window.getJSONObject("interaction").getString("action"));
        assertTrue(window.getJSONObject("interaction").getBoolean("attention"));
        assertFalse(window.getJSONObject("interaction").has("minimized"));
        assertEquals(1, window.getJSONObject("constraints").getJSONObject("resize").getInt("widthIncrement"));
    }
    @Test public void familyAbsenceRequiresCompleteInspectionAndExactParent() throws Exception {
        var family = new JSONObject().put("windows", new org.json.JSONArray()
                .put(new JSONObject().put("id", 6).put("mapped", true).put("type", "dialog").put("transientFor", 5))
                .put(new JSONObject().put("id", 7).put("mapped", true).put("type", "dialog").put("transientFor", 6))
                .put(new JSONObject().put("id", 8).put("mapped", true).put("type", "popup").put("parentId", 6)));
        var args = new JSONObject().put("memberType", "dialog").put("memberParentId", 6);
        assertEquals(7, AutomationGraphicsFamilyObservation.matching(family, args).getJSONObject(0).getLong("id"));
        args.put("memberType", "popup");
        assertEquals(8, AutomationGraphicsFamilyObservation.matching(family, args).getJSONObject(0).getLong("id"));
        var empty = new org.json.JSONArray();
        assertFalse(AutomationGraphicsFamilyObservation.matches(family, empty, true));
        family.put("truncated", true);
        assertFalse(AutomationGraphicsFamilyObservation.matches(family, empty, true));
        family.put("truncated", false);
        assertTrue(AutomationGraphicsFamilyObservation.matches(family, empty, true));
    }
    @Test public void unknownDoesNotProveDisabled() throws Exception {
        var args = new JSONObject().put("state", "fullscreen").put("enabled", false);
        assertFalse(AutomationGraphicsObservation.stateMatches(new JSONObject(), args));
        assertFalse(AutomationGraphicsObservation.stateMatches(new JSONObject().put("fullscreen", JSONObject.NULL), args));
        assertTrue(AutomationGraphicsObservation.stateMatches(new JSONObject().put("fullscreen", false), args));
        assertThrows(IllegalArgumentException.class, () -> AutomationGraphicsObservation.stateMatches(new JSONObject(), new JSONObject().put("state", "fullscreen")));
    }
    @Test public void conditionsUseEventWaitAndSeparateIdentityKinds() throws Exception {
        AutomationGraphicsObservation.validate("graphics_window_present", new JSONObject().put("sessionId", "session"));
        assertThrows(IllegalArgumentException.class, () -> AutomationGraphicsObservation.validate("graphics_window_absent", new JSONObject().put("sessionId", "session")));
        assertThrows(IllegalArgumentException.class, () -> AutomationGraphicsObservation.validate("task_state", new JSONObject().put("taskId", 1)));
        assertThrows(IllegalArgumentException.class, () -> AutomationGraphicsObservation.validate("shell_surface_absent", new JSONObject().put("workspaceId", "workspace")));
        for (String condition : new String[]{"graphics_ready", "graphics_window_present", "graphics_window_absent", "graphics_host_attached", "graphics_window_state", "task_state", "shell_surface_present"}) {
            AutomationCommandCatalog.check("wait_for_state", new JSONObject().put("condition", condition));
            assertTrue(AutomationGraphicsObservation.supports(condition));
            assertEquals(4321, DesktopAutomationController.waitInterval(condition, 4321, false));
        }
        assertThrows(IllegalArgumentException.class, () -> AutomationCommandCatalog.describe("x11.inspect_window"));
        assertThrows(IllegalArgumentException.class, () -> AutomationCommandCatalog.check("graphics.detach_viewer", new JSONObject().put("sessionId", "x").put("windowId", 1)));
        assertThrows(IllegalArgumentException.class, () -> AutomationCommandCatalog.check("graphics.close_window", new JSONObject().put("sessionId", "x").put("taskId", 1)));
    }
    @Test public void capabilityGrantsRemainIndependent() {
        var observe = new McpAccessPolicy(java.util.Set.of());
        assertTrue(observe.allows("inspect_workspace"));
        assertFalse(observe.allows("graphics.inspect_window"));
        assertFalse(observe.allows("set_task_state"));
        var control = new McpAccessPolicy(java.util.Set.of("control"));
        assertTrue(control.allows("graphics.detach_viewer"));
        assertTrue(control.allows("graphics.close_window"));
        assertFalse(control.allows("graphics.stop"));
    }
    @Test public void dependentPresenceUsesSharedCatalogAndDoesNotAcceptOtherFamilies() throws Exception {
        var args = new JSONObject().put("condition", "graphics_window_present").put("sessionId", "session")
                .put("parentWindowId", 4294967295L);
        AutomationCommandCatalog.check("wait_for_state", args);
        AutomationGraphicsObservation.validate("graphics_window_present", args);
        var layout = new HostedWindowLayout(4294967295L, 100, 100,
                io.github.mekhontsev.magicdesk.hosted.HostedWindowConstraints.NONE);
        var child = new GraphicalSessions.Window(30, "Open", true, "editor", "dialog", layout, null);
        assertTrue(AutomationGraphicsObservation.presentMatches(child, args));
        assertFalse(AutomationGraphicsObservation.presentMatches(new GraphicalSessions.Window(
                31, "Hidden", false, "editor", "dialog", layout, null), args));
        assertFalse(AutomationGraphicsObservation.presentMatches(new GraphicalSessions.Window(
                32, "Other", true, "editor", "application", HostedWindowLayout.NONE, null), args));
        args.put("windowId", 31);
        assertFalse(AutomationGraphicsObservation.presentMatches(child, args));
        args.put("windowId", 30);
        assertTrue(AutomationGraphicsObservation.presentMatches(child, args));
        assertThrows(IllegalArgumentException.class, () -> AutomationGraphicsObservation.validate("graphics_window_absent", args));
        args.put("parentWindowId", -1);
        assertThrows(IllegalArgumentException.class, () -> AutomationGraphicsObservation.validate("graphics_window_present", args));
    }
    @Test public void parentlessPresenceIgnoresMappedChildUntilRootMaps() throws Exception {
        var args = new JSONObject().put("condition", "graphics_window_present").put("sessionId", "session");
        var child = new GraphicalSessions.Window(31, "Dialog", true, "", "dialog",
                new HostedWindowLayout(30, 100, 100,
                        io.github.mekhontsev.magicdesk.hosted.HostedWindowConstraints.NONE), null);
        assertTrue(AutomationGraphicsObservation.presentMatches(child, args));
        args.put("parentWindowId", 0);
        AutomationCommandCatalog.check("wait_for_state", args);
        AutomationGraphicsObservation.validate("graphics_window_present", args);
        assertFalse(AutomationGraphicsObservation.presentMatches(child, args));
        for (boolean mapped : new boolean[]{false, true}) {
            var root = new GraphicalSessions.Window(30, "Root", mapped, "", "application", HostedWindowLayout.NONE, null);
            assertEquals(mapped, AutomationGraphicsObservation.presentMatches(root, args));
        }
    }
    @Test public void titlePresenceIsExactMappedAndIdentityQualified() throws Exception {
        var args = new JSONObject().put("condition", "graphics_window_present").put("sessionId", "session")
                .put("windowTitle", "Document - Editor").put("windowId", 30).put("parentWindowId", 10);
        AutomationCommandCatalog.check("wait_for_state", args);
        AutomationGraphicsObservation.validate("graphics_window_present", args);
        var layout = new HostedWindowLayout(10, 100, 100,
                io.github.mekhontsev.magicdesk.hosted.HostedWindowConstraints.NONE);
        var window = new GraphicalSessions.Window(30, "Document - Editor", true, "editor", "dialog", layout, null);
        assertTrue(AutomationGraphicsObservation.presentMatches(window, args));
        assertFalse(AutomationGraphicsObservation.presentMatches(new GraphicalSessions.Window(
                30, "Document - Editor", false, "editor", "dialog", layout, null), args));
        args.put("windowTitle", "Document");
        assertFalse(AutomationGraphicsObservation.presentMatches(window, args));
        args.put("windowTitle", "Document - Editor").put("windowId", 31);
        assertFalse(AutomationGraphicsObservation.presentMatches(window, args));
        args.put("windowId", 30).put("parentWindowId", 11);
        assertFalse(AutomationGraphicsObservation.presentMatches(window, args));
    }
    @Test public void titleFilterCannotBeSilentlyIgnoredOrCoerced() throws Exception {
        var args = new JSONObject().put("sessionId", "session").put("windowTitle", "Document");
        for (String condition : new String[]{"graphics_ready", "graphics_window_absent", "graphics_host_attached", "display_present", "task_focused"})
            assertThrows(IllegalArgumentException.class, () -> AutomationGraphicsObservation.validate(condition, args));
        for (Object title : new Object[]{JSONObject.NULL, 42, "x".repeat(4097)}) {
            args.put("windowTitle", title);
            assertThrows(IllegalArgumentException.class, () -> AutomationGraphicsObservation.validate("graphics_window_present", args));
        }
        args.put("windowTitle", "");
        AutomationGraphicsObservation.validate("graphics_window_present", args);
    }
}
