package io.github.mekhontsev.magicdesk;

import org.json.JSONException;
import org.json.JSONObject;

/** Links to existing owners. A state observation is not a result or evidence of causation. */
final class AutomationFollowUp {
    private AutomationFollowUp() { }

    private interface Observation {
        void describe(JSONObject args, JSONObject data) throws JSONException;
    }

    private static Observation observer(String name) {
        return switch (name) {
            case "graphics.execute", "console.execute" -> (args, data) -> receipt(data, "get_operation", "operationId");
            case "guest.start", "guest.cancel" -> (args, data) -> receipt(data, "guest.status", "operationId");
            case "app.update" -> (args, data) -> receipt(data, "app.update_status", "updateId");
            case "dialog.show", "notification.post" -> (args, data) -> receipt(data, "interaction.result", "requestId");
            case "run_self_test", "cancel_self_test" -> (args, data) -> waitFor(data, "self_test_finished", data, "runId");
            case "graphics.start" -> (args, data) -> waitFor(data, "graphics_ready", data, "sessionId");
            case "graphics.stop" -> (args, data) -> waitFor(data, "graphics_session_absent", args, "sessionId");
            case "graphics.close_window" -> (args, data) -> waitFor(data, "graphics_window_absent", args, "sessionId", "windowId");
            case "graphics.open_window" -> (args, data) -> waitFor(data, "graphics_host_attached", args, "sessionId", "windowId");
            case "set_task_state" -> (args, data) -> waitFor(data, "task_state", data, "workspaceId", "taskId", "state", "enabled");
            case "close_task" -> (args, data) -> {
                if (!data.isNull("displayId") && !data.isNull("taskId"))
                    waitFor(data, "task_absent", data, "taskId", "displayId");
                else waitFor(data, "task_absent", args, "taskId");
            };
            case "remove_display" -> (args, data) -> waitFor(data, "display_absent", args, "displayId");
            case "terminal.open", "terminal.attach", "terminal.detach" -> (args, data) -> {
                if (!data.isNull("terminalId")) link(data, "state", "terminal.status",
                        new JSONObject().put("terminalId", data.get("terminalId")));
            };
            case "launch_app", "launch_intent", "open_uri", "open_file", "share" -> (args, data) -> activity(data);
            default -> null;
        };
    }

    static boolean supported(String name) { return observer(name) != null; }

    static DesktopAutomationResult attach(String name, JSONObject args, DesktopAutomationResult result) throws JSONException {
        if (!result.definitiveFailure()) {
            var observer = observer(name);
            if (observer != null) observer.describe(args, result.success ? result.data : result.observation);
        }
        return result;
    }

    private static void activity(JSONObject data) throws JSONException {
        if (!data.isNull("requestId")) receipt(data, "get_intent_result", "requestId");
        else if (!data.isNull("taskId")) waitFor(data, "task_present", data, "taskId", "displayId");
        else if (!data.isNull("displayId")) {
            String component = data.optString("resolvedComponent", "");
            int split = component.indexOf('/');
            String target = split > 0 ? component.substring(0, split) : data.optString("package", "");
            if (!target.isBlank()) link(data, "state", "ui.wait", new JSONObject()
                    .put("displayId", data.get("displayId")).put("selector", new JSONObject().put("package", target)));
        }
    }

    private static void receipt(JSONObject data, String tool, String key) throws JSONException {
        if (!data.isNull(key)) link(data, "result", tool, new JSONObject().put(key, data.get(key)));
    }

    private static void waitFor(JSONObject data, String condition, JSONObject source, String... fields) throws JSONException {
        var request = new JSONObject().put("condition", condition);
        for (String field : fields) {
            if (source == null || source.isNull(field)) return;
            request.put(field, source.get(field));
        }
        link(data, "state", "wait_for_state", request);
    }

    private static void link(JSONObject data, String kind, String tool, JSONObject args) throws JSONException {
        data.put("followUp", new JSONObject().put("kind", kind).put("tool", tool).put("arguments", args));
    }
}
