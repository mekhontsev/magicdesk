package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

/** Installer-only process entry. Theme.NoDisplay creates no window or launcher surface.
 * Do not use noHistory: loss of visibility during cold startup can remove this
 * Activity before onCreate. This entry, not visibility, owns its completion. */
public final class AppUpdateResumeActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            MagicDeskRuntime.startAutomation(this);
            var resume = getIntent().getBundleExtra("updateResume");
            if (resume != null && resume.getBinder("worker") != null) {
                var context = getApplicationContext();
                var worker = IAppUpdateWorker.Stub.asInterface(resume.getBinder("worker"));
                String updateId = resume.getString("updateId");
                new Thread(() -> restorePower(context, worker, updateId), "MagicDeskUpdateResume").start();
            }
        } catch (RuntimeException error) {
            Log.e("MagicDeskUpdate", "Could not resume automation", error);
        } finally {
            finish();
        }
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
