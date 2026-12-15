package io.github.mekhontsev.magicdesk;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.PowerManager;
import android.widget.Toast;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One admission per physical connection. The runtime's display listener owns this lifetime. */
final class ExternalDisplayActions {
    private final Context context;
    private final Handler main;
    private final Map<Integer, Arrival> connections = new HashMap<>();
    private boolean listening;
    private final BroadcastReceiver unlock = new BroadcastReceiver() {
        @Override public void onReceive(Context ignored, Intent intent) {
            if (listening) resume();
        }
    };

    ExternalDisplayActions(Context context, Handler main) {
        this.context = context.getApplicationContext();
        this.main = main;
    }

    void added(int id) {
        if (id <= 0 || connections.containsKey(id) || !ShellAccess.isReady()) return;
        var action = DisplayConnectionAction.read(context);
        if (action == DisplayConnectionAction.Choice.NONE) return;
        var arrival = new Arrival(id, action);
        connections.put(id, arrival);
        arrival.identify();
    }

    void removed(int id) {
        var arrival = connections.remove(id);
        if (arrival != null) arrival.cancelled = true;
        stopListeningIfIdle();
        DisplayPresentations.displayRemoved(id);
    }

    void stop() {
        for (var arrival : connections.values()) arrival.cancelled = true;
        connections.clear();
        stopListeningIfIdle();
    }

    private boolean unlocked() {
        var guard = context.getSystemService(KeyguardManager.class);
        var power = context.getSystemService(PowerManager.class);
        return guard != null && power != null && power.isInteractive()
                && !guard.isKeyguardLocked() && !guard.isDeviceLocked();
    }

    private void stopListeningIfIdle() {
        if (!listening || connections.values().stream().anyMatch(a -> a.waiting)) return;
        listening = false;
        context.unregisterReceiver(unlock);
    }

    private void resume() {
        if (!unlocked()) return;
        for (var arrival : List.copyOf(connections.values())) {
            if (!arrival.waiting) continue;
            arrival.waiting = false;
            arrival.identify();
        }
        stopListeningIfIdle();
    }

    private final class Arrival {
        final int id;
        final DisplayConnectionAction action;
        volatile boolean cancelled;
        String uniqueId;
        boolean waiting;

        Arrival(int id, DisplayConnectionAction action) { this.id = id; this.action = action; }

        void identify() {
            DisplayOperations.readDisplays((catalog, error) -> main.post(() -> {
                if (cancelled || !ShellAccess.isReady()) return;
                try {
                    if (error != null) throw new IllegalStateException(error);
                    var output = DesktopDisplayCatalog.require(catalog, id, uniqueId);
                    if (!output.externalOutput() || !action.equals(DisplayConnectionAction.read(context))) return;
                    uniqueId = output.uniqueId;
                    if (!unlocked()) {
                        if (!listening) {
                            var filter = new IntentFilter(Intent.ACTION_USER_PRESENT);
                            filter.addAction(Intent.ACTION_SCREEN_ON);
                            context.registerReceiver(unlock, filter, Context.RECEIVER_NOT_EXPORTED);
                            listening = true;
                        }
                        waiting = true;
                        resume(); // Cover unlock between the first observation and registration.
                        return;
                    }
                    if (DisplayPresentations.forOutput(id) != null || DesktopRuntimeBridge.hasWorkspace(id)) return;
                    dispatch(output);
                } catch (Exception failure) { completed(failure); }
            }));
        }

        boolean current() {
            // Catalog resolution may outlive the unlocked interval that admitted the action.
            return !cancelled && ShellAccess.isReady() && action.equals(DisplayConnectionAction.read(context))
                    && unlocked();
        }

        void dispatch(DesktopDisplayInfo output) {
            if (action instanceof DisplayConnectionAction.AndroidApp app) {
                DisplayAppLauncher.launch(context, app.reference(), output, this::current, this::completed);
            } else if (action instanceof DisplayConnectionAction.LinuxApp app) {
                LauncherEntries.open(context, app, id, output.uniqueId, this::current, this::completed);
            } else if (action == DisplayConnectionAction.Choice.RESUME) {
                DisplayPresentations.resumeParked(context, output, this::completed);
            } else if (action == DisplayConnectionAction.Choice.DESKTOP
                    || action == DisplayConnectionAction.Choice.PORTABLE) {
                RuntimeCapabilities.current(context).require(context, RuntimeCapabilities.Service.DESKTOP);
                if (output.requiresPortableDesktop || action == DisplayConnectionAction.Choice.PORTABLE) {
                    DesktopPresentationLauncher.start(context, output,
                            (source, error) -> completed(error == null ? null : new IllegalStateException(error)));
                } else {
                    DesktopOperations.showDesktop(output, result ->
                            completed(result.success ? null : new IllegalStateException(result.message)));
                }
            }
        }

        void completed(Throwable error) {
            if (cancelled) return;
            DesktopAutomationEventJournal.record("display", "connection_action", error == null, "display=" + id);
            if (error == null) return;
            CompatibilityDiagnostics.record("DISPLAY-ACTION-002", "Display connection action failed", "display=" + id, error);
            main.post(() -> {
                if (!cancelled) Toast.makeText(context, context.getString(R.string.connection_failed,
                        ShellAccess.usefulMessage(error)), Toast.LENGTH_LONG).show();
            });
        }
    }
}
