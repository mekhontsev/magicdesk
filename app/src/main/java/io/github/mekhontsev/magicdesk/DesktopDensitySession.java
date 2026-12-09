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

    record Override(int previous, int applied, int from) {
        Override(int previous, int applied) { this(previous, applied, previous); }

        boolean owns(int dpi) { return dpi == applied || (from != previous && dpi == from); }
    }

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
        final int previous = pending != null && pending.owns(current) ? pending.previous() : current;
        if (current == requested) {
            if (pending != null) {
                if (!pending.owns(current) || current == previous) mStorage.write(null);
                else settle(pending, new Override(previous, current));
            }
            return;
        }
        // A crash during replacement can leave either Desktop override on the screen.
        final Override transition = new Override(previous, requested, current);
        mStorage.write(transition);
        mAccess.write(requested);
        if (mAccess.read() != requested) throw new IOException("Android did not retain the Desktop density");
        settle(transition, previous == requested ? null : new Override(previous, requested));
    }

    private void settle(Override transition, Override committed) throws IOException {
        if (!transition.equals(committed)) mStorage.write(committed);
    }

    private void restore() throws IOException {
        final Override pending = mStorage.read();
        if (pending == null) return;
        final int current = mAccess.read();
        if (current != pending.previous() && pending.owns(current)) {
            mAccess.write(pending.previous());
            if (mAccess.read() != pending.previous()) throw new IOException("Android did not restore the display density");
        }
        mStorage.write(null);
    }

}
