package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;

/** Common installer handoff for cold process and foreground panel restoration. */
final class AppUpdateResume {
    private AppUpdateResume() { }

    static void start(Context context, Bundle resume) {
        MagicDeskRuntime.startAutomation(context);
        if (resume == null || resume.getBinder("worker") == null) return;
        var worker = IAppUpdateWorker.Stub.asInterface(resume.getBinder("worker"));
        String updateId = resume.getString("updateId");
        new Thread(() -> restorePower(context, worker, updateId), "MagicDeskUpdateResume").start();
    }

    private static void restorePower(android.content.Context context, IAppUpdateWorker worker, String updateId) {
        final Bundle bundle;
        try { bundle = worker.claimPowerState(updateId); }
        catch (Exception error) {
            Log.w("MagicDeskUpdate", "Could not claim update power state", error);
            return;
        }
        var restored = new java.util.concurrent.CompletableFuture<Boolean>();
        String failure = "";
        try {
            var power = AppUpdatePowerState.fromBundle(bundle, android.os.SystemClock.elapsedRealtime());
            long deadline = bundle.getLong("resumeDeadline");
            if (deadline <= android.os.SystemClock.uptimeMillis()) throw new IllegalStateException("update resume expired");
            AutomationMainThread.submit(() -> {
                if (restored.isDone()) return null;
                AutomationCommandRuntime.get(context).commands.restoreUpdatePower(power);
                if (power.blackScreen()) ControlActivity.requestBlackScreen(true, false, restored);
                else restored.complete(true);
                return null;
            }).whenComplete((unused, error) -> {
                if (error != null) restored.completeExceptionally(error);
            });
            // EVENT_WAIT: focused panel's drawn window; expiry cancels a not-yet-applied request.
            restored.get(deadline - android.os.SystemClock.uptimeMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Exception error) {
            restored.cancel(false);
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            Throwable cause = error instanceof java.util.concurrent.ExecutionException && error.getCause() != null
                    ? error.getCause() : error;
            failure = ShellAccess.usefulMessage(cause);
            Log.w("MagicDeskUpdate", "Could not restore phone power state", cause);
        }
        try { worker.completeResume(updateId, failure); }
        catch (Exception lost) { Log.w("MagicDeskUpdate", "Resume acknowledgement unavailable", lost); }
    }
}
