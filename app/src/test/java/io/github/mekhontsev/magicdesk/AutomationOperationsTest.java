package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.Test;

public final class AutomationOperationsTest {
    @Test public void actualExitWinsOverLateCancellationAndNeverBecomesSessionErrorOnSuccess() throws Exception {
        try (var tracker = new AutomationOperations(); var resources = new OperationResources()) {
            var entry = tracker.begin("graphics.execute", "g");
            var client = new HostedClientCommand(resources, "X11", false, (start, cause) -> fail(), entry);
            assertFalse(tracker.require(entry.id).status(1).getBoolean("completed"));
            client.start(Runnable::run, completion -> {
                completion.complete(0, "ready", null);
                return () -> completion.complete(-1, "", new java.io.IOException("late failure"));
            });
            resources.close();
            var data = tracker.require(entry.id).status(100);
            assertEquals("succeeded", data.getString("state"));
            assertEquals(0, data.getInt("exitCode"));
            assertEquals("ready", data.getString("output"));
        }
    }

    @Test public void closingBeforeWorkerRunsAlwaysSettlesReceipt() throws Exception {
        var resources = new OperationResources();
        try (var tracker = new AutomationOperations()) {
            var entry = tracker.begin("graphics.execute", "g");
            var client = new HostedClientCommand(resources, "Wayland", false, (start, cause) -> fail(), entry);
            var queue = new java.util.ArrayList<Runnable>();
            client.start(queue::add, completion -> { throw new AssertionError("late dispatch"); });
            resources.close();
            queue.get(0).run();
            client.complete(0, "", null);
            var data = tracker.require(entry.id).status(0);
            assertEquals("cancelled", data.getString("state"));
            assertFalse(data.has("exitCode"));
        }
    }

    @Test public void historyIsBoundedButDoesNotEvictRunningAttempts() throws Exception {
        try (var tracker = new AutomationOperations()) {
            var live = tracker.begin("graphics.execute", "g");
            var oldest = tracker.begin("graphics.execute", "g");
            oldest.complete(0, "", null);
            for (int i = 0; i < 64; i++) tracker.begin("graphics.execute", "g").complete(i, "x", null);
            assertThrows(IllegalArgumentException.class, () -> tracker.require(oldest.id));
            live.complete(19, "y".repeat(20000), null);
            var data = tracker.require(live.id).status(0);
            assertTrue(data.getBoolean("outputTruncated"));
            assertEquals(19, data.getInt("exitCode"));
            assertEquals("failed", data.getString("state"));
        }
    }

    @Test public void closingBorrowedWindowObservesWorkspaceNotAndroidTaskDeath() throws Exception {
        var request = new JSONObject("{taskId:7}");
        var result = DesktopAutomationResult.success("accepted", new JSONObject("{taskId:7,displayId:23}"));
        AutomationFollowUp.attach("close_task", request, result);
        var wait = result.data.getJSONObject("followUp").getJSONObject("arguments");
        assertEquals(23, wait.getInt("displayId"));
        assertEquals(7, wait.getInt("taskId"));
        assertEquals("task_absent", wait.getString("condition"));
    }

    @Test public void linksAreValidObservationsNotImplicitDelegation() throws Exception {
        for (String name : java.util.List.of("app.update", "graphics.execute", "guest.start", "dialog.show",
                "run_self_test", "graphics.start", "graphics.open_window", "close_task", "launch_app")) {
            var data = new JSONObject("{displayId:0,runId:12,windowId:3,sessionId:g,operationId:id,requestId:q,updateId:u,taskId:7}");
            if (name.equals("launch_app")) {
                data.remove("requestId"); data.remove("taskId");
                data.put("resolvedComponent", "com.example/.Main");
            }
            var result = DesktopAutomationResult.success("accepted", data);
            AutomationFollowUp.attach(name, data, result);
            var link = data.getJSONObject("followUp");
            String tool = link.getString("tool");
            AutomationCommandCatalog.check(tool, link.getJSONObject("arguments"));
            if (name.equals("launch_app")) {
                assertEquals("state", link.getString("kind"));
                assertEquals("ui.wait", tool);
                assertEquals("com.example", link.getJSONObject("arguments").getJSONObject("selector").getString("package"));
            }
        }
        assertEquals(McpAccessPolicy.Permission.SHELL, McpAccessPolicy.required("get_operation"));
        assertEquals(McpAccessPolicy.Permission.CONTENT, McpAccessPolicy.required("graphics.inspect_session"));
    }

    @Test public void allProjectedInputsHaveNamedFieldsAndDoNotRelaxServerRules() throws Exception {
        var tools = MagicDeskMcpBackend.describeTools();
        for (int i = 0; i < tools.length(); i++) {
            var tool = tools.getJSONObject(i);
            String name = tool.getString("name");
            var input = tool.getJSONObject("inputSchema");
            assertFalse(name, input.has("allOf") || input.has("oneOf") || input.has("anyOf"));
            if (name.equals("share")) assertTrue(tool.getString("description").contains("at least one of: text, files"));
            if (name.equals("send_key")) assertTrue(input.getJSONObject("properties").has("keyCode"));
        }
        assertThrows(IllegalArgumentException.class, () -> AutomationCommandCatalog.check("send_key",
                new JSONObject("{displayId:0,graphicsSessionId:g,keyCode:A}")));
        assertThrows(IllegalArgumentException.class, () -> AutomationCommandCatalog.check("input.pointer_down",
                new JSONObject("{x:1,y:2}")));
        AutomationCommandCatalog.check("input.pointer_down", new JSONObject("{displayId:0,x:1,y:2}"));
        AutomationCommandCatalog.check("input.pointer_down", new JSONObject("{graphicsSessionId:g,x:1,y:2}"));
    }
}
