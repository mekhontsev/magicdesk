package io.github.mekhontsev.magicdesk;

import android.os.Looper;
import android.os.ParcelFileDescriptor;

import java.io.IOException;

/** The daemon owns accepted work; the app owns only its bounded binding attempt. */
final class AppUpdateWorkerConnection {
    static final class HandoffException extends IOException {
        final boolean mayHaveStarted;

        HandoffException(String message, Throwable cause, boolean mayHaveStarted) {
            super(message, cause);
            this.mayHaveStarted = mayHaveStarted;
        }
    }
    private AppUpdateWorkerConnection() { }

    static void begin(int sessionId, int userId, String updateId,
            ParcelFileDescriptor receipt, AppUpdatePowerState power) throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new HandoffException("update handoff must not block the UI thread", null, false);
        }
        final var connection = new OneShotServiceBinding();
        ShellServiceLauncher.Binding binding = null;
        boolean submitted = false;
        try {
            final ShellServiceLauncher launcher = ShellServiceLauncher.current();
            binding = launcher.bind(
                    ShellServiceLauncher.Service.UPDATE, "app-update-" + updateId, connection);
            final var worker = IAppUpdateWorker.Stub.asInterface(connection.await(
                    launcher.bindTimeoutMillis(), EventDrivenWaits.Reason.APP_UPDATE_HANDOFF));
            if (!BuildConfig.SOURCE_ID.equals(worker.sourceId())) {
                throw new SecurityException("update worker APK build does not match");
            }
            RuntimeLimits.active().verifyServiceUid(worker.uid());
            final var state = power.toBundle();
            connection.checkConnection();
            // A lost Binder reply may mean begin was accepted. Do not kill that worker or resubmit.
            submitted = true;
            worker.begin(sessionId, userId, updateId, receipt, state);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new HandoffException("update handoff interrupted", error, false);
        } catch (android.os.RemoteException error) {
            throw new HandoffException(submitted ? "update handoff reply lost"
                    : "update worker disconnected before submission", error, submitted);
        } catch (IOException | RuntimeException error) {
            // A returned validation error is different from a lost Binder reply.
            submitted = false;
            throw new HandoffException("update handoff failed: " + ShellAccess.usefulMessage(error), error, false);
        } finally {
            try { if (binding != null) binding.close(!submitted); }
            catch (RuntimeException ignored) { }
        }
    }

}
