package io.github.mekhontsev.magicdesk;

import android.content.Intent;
import android.os.Looper;
import java.util.concurrent.CompletableFuture;
import org.json.JSONObject;

/** Runs in app_process, so no application Activity or desktop is needed. */
final class AutomationDispatchQualification {
    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        if (Looper.myLooper() != Looper.getMainLooper()) throw new AssertionError("Expected main thread");
        var result = AutomationGraphics.execute("graphics.stop", new JSONObject().put("sessionId", "no-session"),
                new AutomationOperations());
        if (!DesktopAutomationErrorCode.INVALID_ARGUMENT.equals(result.errorCode))
            throw new AssertionError("Expected session validation, got " + result.toJson());

        var pending = new CompletableFuture<JSONObject>();
        result = AutomationMainThread.await(pending, "pending main callback", true);
        if (!DesktopAutomationErrorCode.OUTCOME_UNKNOWN.equals(result.errorCode) || !pending.isCancelled()
                || result.message.contains("expired")) throw new AssertionError(result.toJson().toString());
        result = AutomationToolWindows.open(new Intent(), new JSONObject());
        if (!DesktopAutomationErrorCode.ACTION_FAILED.equals(result.errorCode)
                || !result.message.contains("worker thread")) throw new AssertionError(result.toJson().toString());
        System.out.println("PASS main-thread graphics dispatch, pending UI callback and pre-launch rejection");
    }
}
