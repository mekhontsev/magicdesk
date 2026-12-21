package io.github.mekhontsev.magicdesk;

import org.json.JSONArray;
import org.json.JSONObject;

final class AutomationGuestEnvironments {
    static DesktopAutomationResult execute(String name, JSONObject args) {
        try {
            CommandExecution execution = name.equals("guest.status") || name.equals("guest.cancel") ? null
                    : new CommandExecution(MagicDeskApplication.applicationContext(), DesktopExecBackend.parse(args.optString("backend", "shell")));
            JSONObject data = switch (name) {
                case "guest.list" -> new JSONObject().put("environments", new JSONArray(GuestEnvironmentOperations.read(execution, args.optString("library", ""), "list")));
                case "guest.inspect" -> new JSONObject(GuestEnvironmentOperations.readAndroid(execution, args.optString("library", ""), "inspect", args.getString("name")));
                case "guest.launches" -> new JSONObject().put("launches", new JSONArray(GuestEnvironmentOperations.readAndroid(execution,
                        args.optString("library", ""), "launches", args.getString("name"))));
                case "guest.stop" -> {
                    GuestEnvironmentOperations.readAndroid(execution, args.optString("library", ""), "stop", args.getString("name"), args.getString("launchId"));
                    yield new JSONObject().put("accepted", true).put("launchId", args.getString("launchId"));
                }
                case "guest.start" -> GuestEnvironmentOperations.get().start(args.getJSONArray("arguments"),
                        args.optString("library", ""), execution,
                        args.has("operationId") ? args.getString("operationId") : "guest-" + java.util.UUID.randomUUID());
                case "guest.status" -> GuestEnvironmentOperations.get().require(args.getString("operationId"))
                        .observe(AutomationJsonArguments.optionalLong(args, "afterRevision", -1),
                                AutomationJsonArguments.optionalInt(args, "timeoutMillis", 0));
                case "guest.cancel" -> {
                    var operation = GuestEnvironmentOperations.get().require(args.getString("operationId"));
                    operation.cancel(); yield operation.snapshot();
                }
                default -> throw new IllegalArgumentException("Unknown guest operation");
            };
            return DesktopAutomationResult.success("ok", data);
        } catch (IllegalArgumentException | org.json.JSONException error) {
            return DesktopAutomationResult.failure(DesktopAutomationErrorCode.INVALID_ARGUMENT, ShellAccess.usefulMessage(error), false);
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            return DesktopAutomationResult.failure(DesktopAutomationErrorCode.ACTION_FAILED, ShellAccess.usefulMessage(error), false);
        }
    }
    private AutomationGuestEnvironments() { }
}
