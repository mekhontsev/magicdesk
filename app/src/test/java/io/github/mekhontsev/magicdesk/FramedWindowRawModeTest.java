package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/**
 * The diagnostic raw window-mode command changes Android's mode directly. On a window that
 * MagicDesk frames it would leave the application inside its frame under Android's caption, so it
 * fails explicitly and changes nothing; Desktop's window commands keep the frame.
 */
public final class FramedWindowRawModeTest {
    @Test public void aRawModeChangeOfAFramedWindowFailsWithoutChangingIt() throws Exception {
        RuntimeSourceFixture.verify("""
                static final List<String> log = new ArrayList<>();
                static final class Rect { }
                static final class JSONException extends Exception { }
                static final class JSONObject {
                    final Map<String, Object> values = new HashMap<>();
                    JSONObject put(String key, Object value) { values.put(key, value); return this; }
                    JSONObject optJSONObject(String key) { return null; }
                }
                static int requiredInt(JSONObject args, String key) { return (Integer) args.values.get(key); }
                static String requiredString(JSONObject args, String key) { return (String) args.values.get(key); }
                static Rect readBounds(JSONObject bounds, int displayId) { return new Rect(); }
                static final class DesktopAutomationErrorCode {
                    static final String INVALID_ARGUMENT = "INVALID_ARGUMENT";
                }
                static final class DesktopAutomationResult {
                    final boolean success; final String errorCode; final String message = "";
                    DesktopAutomationResult(boolean success, String errorCode) {
                        this.success = success; this.errorCode = errorCode;
                    }
                    static DesktopAutomationResult failure(String code, String message, boolean retryable) {
                        log.add("failed " + code + ": " + message);
                        return new DesktopAutomationResult(false, code);
                    }
                    static DesktopAutomationResult success(String message, JSONObject data) {
                        return new DesktopAutomationResult(true, null);
                    }
                }
                static final class TaskRepository {
                    static final class ActionResult {
                        final boolean success; final String message;
                        ActionResult(boolean success, String message) { this.success = success; this.message = message; }
                    }
                    interface ActionCallback { void onComplete(ActionResult result); }
                    static final class TaskEntry {
                        final int taskId = 10, displayId = 0; final boolean framed;
                        TaskEntry(boolean framed) { this.framed = framed; }
                        boolean isFramedWindow() { return framed; }
                    }
                    static void setFullscreen(TaskEntry task, ActionCallback callback) {
                        log.add("raw fullscreen"); callback.onComplete(new ActionResult(true, "ok"));
                    }
                    static void setFreeform(TaskEntry task, Rect bounds, ActionCallback callback) {
                        log.add("raw freeform"); callback.onComplete(new ActionResult(true, "ok"));
                    }
                }
                interface TaskAction { void run(TaskRepository.ActionCallback callback); }
                DesktopAutomationResult awaitTaskAction(TaskAction action) {
                    final TaskRepository.ActionResult[] result = new TaskRepository.ActionResult[1];
                    action.run(value -> result[0] = value);
                    return new DesktopAutomationResult(result[0].success, null);
                }
                static DesktopAutomationResult taskNotFound(int taskId) {
                    return new DesktopAutomationResult(false, "TASK_NOT_FOUND");
                }
                TaskRepository.TaskEntry task;
                TaskRepository.TaskEntry findActionTask(int taskId) { return task; }
                """ + RuntimeSourceFixture.methods("DesktopAutomationController", "setRawWindowMode") + """
                public static void verify() throws Exception {
                    Fixture automation = new Fixture();
                    automation.task = new TaskRepository.TaskEntry(true);
                    for (String mode : List.of("fullscreen", "windowed")) {
                        DesktopAutomationResult result = automation.setRawWindowMode(
                                new JSONObject().put("taskId", 10).put("mode", mode));
                        check(!result.success && "INVALID_ARGUMENT".equals(result.errorCode),
                                "a raw " + mode + " change of a framed window succeeded");
                    }
                    check(log.size() == 2 && log.stream().allMatch(entry -> entry.startsWith("failed")
                            && entry.contains("arrange_task")),
                            "a framed window's raw mode changed: " + log);

                    log.clear();
                    automation.task = new TaskRepository.TaskEntry(false);
                    check(automation.setRawWindowMode(new JSONObject().put("taskId", 10)
                            .put("mode", "fullscreen")).success && log.equals(List.of("raw fullscreen")),
                            "the diagnostic path no longer reaches Android: " + log);
                }
                """);
    }
}
