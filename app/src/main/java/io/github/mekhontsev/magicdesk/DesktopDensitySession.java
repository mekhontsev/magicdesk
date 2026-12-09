package io.github.mekhontsev.magicdesk;

import java.io.IOException;

/**
 * The phone Desktop's density on the built-in display. Android persists a density override
 * across restarts, so the session journals the override it replaces and restores it when
 * Desktop leaves the screen, unless the user has since chosen another density.
 */
final class DesktopDensitySession {
    /** No override: Android's own density, as the profile's system choice. */
    static final int SYSTEM = 0;

    record Override(int previous, int applied) { }

    interface Access {
        /** The override in effect, or {@link #SYSTEM}. */
        int read() throws IOException;

        /** Sets an override, or clears it with {@link #SYSTEM}. */
        void write(int dpi) throws IOException;
    }

    interface Storage {
        Override read() throws IOException;
        void write(Override value) throws IOException;
    }

    private final Access mAccess;
    private final Storage mStorage;
    private int mRequested = SYSTEM;
    private boolean mActive;

    DesktopDensitySession(final Access access, final Storage storage) {
        mAccess = access;
        mStorage = storage;
    }

    /**
     * Applies the requested density while Desktop is on the screen; {@link #SYSTEM} or an
     * inactive session restores the journaled one. An explicit request comes from the
     * Desktop density controls. Returns false when a refresh repeats an applied request.
     * A failed update is not recorded as applied, so the next refresh retries it.
     */
    boolean update(final int requested, final boolean active, final boolean explicit) throws IOException {
        if (requested < 0) throw new IllegalArgumentException("invalid density " + requested);
        // Refreshes must not reassert the density after the user changed it elsewhere.
        if (!explicit && applied(requested, active)) return false;
        // Nothing counts as applied until this request succeeds.
        mActive = false;
        if (!active || requested == SYSTEM) {
            restore();
            record(active, requested);
            return true;
        }
        apply(requested);
        record(true, requested);
        return true;
    }

    /** Whether a refresh would only repeat the request already applied. */
    private boolean applied(final int requested, final boolean active) {
        return active && requested != SYSTEM && mActive && requested == mRequested;
    }

    private void record(final boolean active, final int requested) {
        mActive = active;
        mRequested = requested;
    }

    private void apply(final int requested) throws IOException {
        final Override pending = mStorage.read();
        final int current = mAccess.read();
        final int previous = pending != null && current == pending.applied() ? pending.previous() : current;
        if (current == requested) {
            if (pending != null && current != pending.applied()) mStorage.write(null);
            return;
        }
        // Write ahead of the system call: process death or a lost reply must leave enough
        // information to restore the user's density.
        mStorage.write(new Override(previous, requested));
        mAccess.write(requested);
        if (mAccess.read() != requested) throw new IOException("Android did not retain the Desktop density");
    }

    private void restore() throws IOException {
        final Override pending = mStorage.read();
        if (pending == null) return;
        if (mAccess.read() == pending.applied() && pending.previous() != pending.applied()) {
            mAccess.write(pending.previous());
            if (mAccess.read() != pending.previous()) throw new IOException("Android did not restore the display density");
        }
        mStorage.write(null);
    }

    /**
     * The override in a {@code wm density} report, or {@link #SYSTEM} when only the physical
     * density applies. A report without either is unknown rather than a density.
     */
    static int overrideFromReport(final String report) throws IOException {
        boolean physical = false;
        for (final String line : report == null ? new String[0] : report.split("\\r?\\n")) {
            final String trimmed = line.trim();
            if (trimmed.startsWith("Override density:")) {
                return positive(trimmed.substring("Override density:".length()));
            }
            if (trimmed.startsWith("Physical density:")) {
                positive(trimmed.substring("Physical density:".length()));
                physical = true;
            }
        }
        if (!physical) throw new IOException("display density is unavailable");
        return SYSTEM;
    }

    private static int positive(final String value) throws IOException {
        try {
            final int parsed = Integer.parseInt(value.trim());
            if (parsed > 0) return parsed;
        } catch (NumberFormatException ignored) {
            // Reported below as an unknown density.
        }
        throw new IOException("invalid display density: " + value.trim());
    }
}
