package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.provider.Settings;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** App-process owner; recovery never starts Desktop or acquires privileges. */
final class DesktopSystemTheme {
    private static volatile DesktopSystemTheme sInstance;
    private final UiSubscriptions mObservation = new UiSubscriptions();
    private final DesktopSystemThemeSession mSession;
    private volatile String mStatus = "idle";

    private DesktopSystemTheme(final Context context) {
        mSession = new DesktopSystemThemeSession(new DesktopSystemThemeSession.Access() {
            @Override public SystemNightMode read() throws IOException { return ShellAccess.readSystemNightMode(); }
            @Override public void write(final SystemNightMode mode) throws IOException { ShellAccess.setSystemNightMode(mode); }
            @Override public void setObserving(boolean enabled) {
                if (!enabled) {
                    mObservation.stop();
                    return;
                }
                mObservation.start(scope -> scope.observeOn(context.getContentResolver(), TaskCommandQueue::execute,
                        DesktopSystemTheme.this::systemChanged, Settings.Secure.getUriFor("ui_night_mode"),
                        Settings.Secure.getUriFor("ui_night_mode_custom_type")));
            }
        }, new Journal(context));
    }

    private void systemChanged() {
        run(mSession::systemChanged);
    }

    static void initialize(final Context context) {
        if (sInstance != null) return;
        sInstance = new DesktopSystemTheme(context);
        ShellAccess.addStateListener(state -> {
            if (state.isReady()) refresh();
        });
    }

    static void refresh() {
        final DesktopSystemTheme owner = sInstance;
        if (owner == null) return;
        TaskCommandQueue.execute(() -> owner.run(owner::reconcile));
    }

    /** The selected workspace must be published before this pre-HOME barrier. */
    static void prepare() throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("system-theme preparation must run off the UI thread");
        }
        final DesktopSystemTheme owner = sInstance;
        if (owner == null) return;
        final CompletableFuture<Void> ready = new CompletableFuture<>();
        TaskCommandQueue.execute(() -> {
            if (ready.isCancelled()) return;
            owner.run(owner::reconcile);
            ready.complete(null);
        });
        try {
            // EVENT_WAIT: serialized theme reconciliation; timeout aborts HOME startup.
            ready.get(ExternalDisplayController.START_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("system-theme preparation interrupted", error);
        } catch (ExecutionException | TimeoutException error) {
            throw new IOException("system-theme preparation did not complete", error);
        } finally {
            ready.cancel(false);
        }
    }

    private void reconcile() throws IOException {
        final boolean active = DesktopRuntimeBridge.hasWorkspaces();
        final DesktopSystemThemeSession.Preference preference = active
                ? MagicDeskSettings.load().systemTheme
                : DesktopSystemThemeSession.Preference.UNCHANGED;
        if (mSession.update(preference, active)) {
            mStatus = active ? "requested=" + preference : "idle";
        }
    }

    static String diagnostics() { return sInstance == null ? "idle" : sInstance.mStatus; }

    private interface Operation { void run() throws IOException; }

    private void run(final Operation operation) {
        if (!ShellAccess.isReady()) return;
        try { operation.run(); }
        catch (IOException | RuntimeException error) {
            final String status = "error=" + ShellAccess.usefulMessage(error);
            if (!status.equals(mStatus)) {
                CompatibilityDiagnostics.record("DESKTOP-THEME-001",
                        "Could not update the temporary system theme", status, error);
            }
            mStatus = status;
        }
    }

    private static final class Journal implements DesktopSystemThemeSession.Storage {
        private final SharedPreferences mPreferences;

        Journal(final Context context) {
            mPreferences = context.getSharedPreferences("magicdesk_system_theme", Context.MODE_PRIVATE);
        }

        @Override public DesktopSystemThemeSession.Override read() throws IOException {
            if (!mPreferences.contains("previous")) return null;
            try {
                return new DesktopSystemThemeSession.Override(
                        SystemNightMode.valueOf(mPreferences.getString("previous", "")),
                        SystemNightMode.valueOf(mPreferences.getString("applied", "")));
            } catch (IllegalArgumentException | ClassCastException error) {
                throw new IOException("Invalid system-theme recovery record", error);
            }
        }

        @Override @SuppressLint("ApplySharedPref")
        public void write(final DesktopSystemThemeSession.Override value) throws IOException {
            final SharedPreferences.Editor editor = mPreferences.edit().clear();
            if (value != null) {
                editor.putString("previous", value.previous().name())
                        .putString("applied", value.applied().name());
            }
            if (!editor.commit()) throw new IOException("Could not persist system-theme recovery record");
        }
    }
}
