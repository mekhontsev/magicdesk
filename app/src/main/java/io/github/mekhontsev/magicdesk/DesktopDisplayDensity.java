package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.view.Display;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * App-process owner of the built-in display's density while the phone Desktop uses it.
 * Recovery restores a journaled density without starting Desktop or acquiring privileges.
 */
final class DesktopDisplayDensity {
    private static DesktopDisplayDensity sInstance;
    private final Context mContext;
    private final DesktopDensitySession mSession;
    private volatile String mStatus = "idle";

    private DesktopDisplayDensity(final Context context) {
        mContext = context.getApplicationContext();
        mSession = new DesktopDensitySession(new DesktopDensitySession.Access() {
            @Override public int read() throws IOException {
                final String stored = android.provider.Settings.Secure.getString(
                        mContext.getContentResolver(), "display_density_forced");
                return ShellAccess.readPhoneDensityOverride(stored);
            }
            @Override public void write(final int dpi) throws IOException {
                ShellAccess.applyDisplayDensity(Display.DEFAULT_DISPLAY, dpi);
            }
        }, new Journal(mContext));
    }

    static void initialize(final Context context) {
        if (sInstance != null) return;
        sInstance = new DesktopDisplayDensity(context);
        ShellAccess.addStateListener(state -> {
            if (state.isReady()) refresh();
        });
    }

    /** Reconciles after a workspace change; it does not reassert a density the user replaced. */
    static void refresh() {
        final DesktopDisplayDensity owner = sInstance;
        if (owner == null) return;
        TaskCommandQueue.execute(() -> owner.run(false));
    }

    /** Applies a choice from the Desktop density controls on the built-in screen. */
    static void requestChange() {
        final DesktopDisplayDensity owner = sInstance;
        if (owner == null) return;
        TaskCommandQueue.execute(() -> owner.run(true));
    }

    /**
     * Applies or restores the density before the caller continues, so Desktop starts at its
     * density and the phone's HOME returns at the phone's own. The selected workspace must
     * be published, or closed, before this barrier.
     */
    static void synchronize() throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("display-density synchronization must run off the UI thread");
        }
        final DesktopDisplayDensity owner = sInstance;
        if (owner == null) return;
        final CompletableFuture<Void> ready = new CompletableFuture<>();
        TaskCommandQueue.execute(() -> {
            if (ready.isCancelled()) return;
            // Unlike a refresh, the caller depends on the result, so an unavailable shell
            // fails here whenever the screen still needs a density change.
            try {
                owner.reconcileReporting(false);
                ready.complete(null);
            } catch (IOException | RuntimeException error) {
                ready.completeExceptionally(error);
            }
        });
        try {
            // EVENT_WAIT: serialized density reconciliation; timeout aborts the caller's step.
            ready.get(ExternalDisplayController.START_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("display-density synchronization interrupted", error);
        } catch (ExecutionException error) {
            throw new IOException("display-density synchronization failed", error.getCause());
        } catch (TimeoutException error) {
            throw new IOException("display-density synchronization did not complete", error);
        } finally {
            ready.cancel(false);
        }
    }

    private void reconcile(final boolean explicit) throws IOException {
        final boolean active = DesktopRuntimeBridge.isLocalDesktopActiveOrStarting();
        final int requested = active ? DisplayProfileController.builtInDesktopDpi(mContext)
                : DesktopDensitySession.SYSTEM;
        if (mSession.update(requested, active, explicit)) {
            mStatus = !active ? "idle" : requested == DesktopDensitySession.SYSTEM
                    ? "requested=system" : "requested=" + requested;
        }
    }

    static String diagnostics() { return sInstance == null ? "idle" : sInstance.mStatus; }

    /** A background reconciliation; failures stay recorded and the next one retries. */
    private void run(final boolean explicit) {
        if (!ShellAccess.isReady()) return;
        try { reconcileReporting(explicit); }
        catch (IOException | RuntimeException ignored) {
            // Recorded by reconcileReporting; the shell-ready listener and the next refresh retry.
        }
    }

    private void reconcileReporting(final boolean explicit) throws IOException {
        try { reconcile(explicit); }
        catch (IOException | RuntimeException error) {
            final String status = "error=" + ShellAccess.usefulMessage(error);
            if (!status.equals(mStatus)) {
                CompatibilityDiagnostics.record("DISPLAY-DPI-003",
                        "Could not update the Desktop density of the built-in display", status, error);
            }
            mStatus = status;
            throw error;
        }
    }

    private static final class Journal implements DesktopDensitySession.Storage {
        private final SharedPreferences mPreferences;

        Journal(final Context context) {
            mPreferences = context.getSharedPreferences("magicdesk_display_density", Context.MODE_PRIVATE);
        }

        @Override public DesktopDensitySession.Override read() throws IOException {
            if (!mPreferences.contains("previous")) return null;
            try {
                final int previous = mPreferences.getInt("previous", -1);
                final int applied = mPreferences.getInt("applied", -1);
                final int from = mPreferences.getInt("from", previous);
                if (previous < 0 || applied <= 0 || from < 0) throw new IOException("Invalid display-density recovery record");
                return new DesktopDensitySession.Override(previous, applied, from);
            } catch (ClassCastException error) {
                throw new IOException("Invalid display-density recovery record", error);
            }
        }

        @Override @SuppressLint("ApplySharedPref")
        public void write(final DesktopDensitySession.Override value) throws IOException {
            final SharedPreferences.Editor editor = mPreferences.edit().clear();
            if (value != null) {
                editor.putInt("previous", value.previous()).putInt("applied", value.applied());
                if (value.from() != value.previous()) editor.putInt("from", value.from());
            }
            if (!editor.commit()) throw new IOException("Could not persist display-density recovery record");
        }
    }
}
