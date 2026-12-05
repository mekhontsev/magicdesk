package io.github.mekhontsev.magicdesk;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

final class AppWindowStateStore {
    private static final class Scope {
        Map<AppReference, AppWindowState> changes = new LinkedHashMap<>();
        final Map<AppReference, PendingModeUpdate> pending = new LinkedHashMap<>();
        final Map<AppReference, Long> committed = new LinkedHashMap<>();
    }

    static final class PendingModeUpdate {
        private final Scope scope;
        final AppReference stateKey;
        final AppWindowState.Mode mode;
        final long sequence;
        private boolean cancelled;

        private PendingModeUpdate(Scope scope, AppReference key, AppWindowState.Mode mode, long sequence) {
            this.scope = scope;
            this.stateKey = key;
            this.mode = mode;
            this.sequence = sequence;
        }
    }

    private static final Object STATE_LOCK = new Object();
    private static final Object WRITE_LOCK = new Object();
    private static final Set<DesktopWorkspaceRuntime> OWNERS = new HashSet<>();
    private static final Scope USER = new Scope();
    private static Map<AppReference, AppWindowState> flushing = Map.of();
    private static Scope active = USER;
    private static long nextSequence;

    private AppWindowStateStore() { }

    /** A null field means this edit did not change that preference. */
    private static AppWindowState overlay(AppWindowState base, AppWindowState edit) {
        if (edit == null) return base;
        if (base == null || (edit.mode != null && edit.windowBounds != null)) return edit;
        return new AppWindowState(edit.mode != null ? edit.mode : base.mode,
                edit.windowBounds != null ? edit.windowBounds : base.windowBounds);
    }

    static AppWindowState load(AppReference key) {
        if (key == null) return null;
        AppWindowState edit;
        synchronized (STATE_LOCK) {
            edit = overlay(flushing.get(key), USER.changes.get(key));
            if (active != USER) edit = overlay(edit, active.changes.get(key));
            var pending = active.pending.get(key);
            if (pending != null) edit = edit == null
                    ? new AppWindowState(pending.mode, null) : edit.withMode(pending.mode);
        }
        if (edit != null && edit.mode != null && edit.windowBounds != null) return edit;
        return overlay(DesktopStateStore.window(key), edit);
    }

    static void beginSession(DesktopWorkspaceRuntime owner, DesktopSessionPolicy policy) {
        if (owner == null || owner.isClosed())
            throw new IllegalArgumentException("an open workspace must own window state");
        synchronized (STATE_LOCK) {
            if (OWNERS.contains(owner)) return;
            boolean persistent = policy == null || policy.persistWorkspace;
            if (OWNERS.isEmpty()) active = persistent ? USER : new Scope();
            else if ((active == USER) != persistent)
                throw new IllegalStateException("isolated and user workspaces cannot share window state");
            OWNERS.add(owner);
        }
    }

    static boolean endSession(DesktopWorkspaceRuntime owner) {
        synchronized (WRITE_LOCK) {
            final Map<AppReference, AppWindowState> snapshot;
            synchronized (STATE_LOCK) {
                if (!OWNERS.remove(owner) || !OWNERS.isEmpty()) return true;
                if (active != USER) {
                    active = USER;
                    return true;
                }
                if (USER.changes.isEmpty()) return true;
                snapshot = detachUserChanges();
            }
            return persist(snapshot, null);
        }
    }

    static PendingModeUpdate beginModeUpdate(AppReference key, AppWindowState.Mode mode) {
        if (key == null || mode == null) return null;
        synchronized (STATE_LOCK) {
            var update = new PendingModeUpdate(active, key, mode, ++nextSequence);
            active.pending.put(key, update);
            return update;
        }
    }

    static boolean commitModeUpdate(PendingModeUpdate update) {
        if (update == null) return false;
        synchronized (WRITE_LOCK) {
            try {
                synchronized (STATE_LOCK) {
                    if (update.cancelled || (update.scope != USER && update.scope != active)) return false;
                }
                if (update.scope.committed.getOrDefault(update.stateKey, 0L) >= update.sequence) return true;
                boolean saved = remember(update.scope, states -> states.merge(update.stateKey,
                        new AppWindowState(update.mode, null), AppWindowStateStore::overlay));
                if (saved) update.scope.committed.put(update.stateKey, update.sequence);
                return saved;
            } finally {
                synchronized (STATE_LOCK) { update.scope.pending.remove(update.stateKey, update); }
            }
        }
    }

    static void cancelModeUpdate(PendingModeUpdate update) {
        if (update == null) return;
        synchronized (STATE_LOCK) {
            update.cancelled = true;
            update.scope.pending.remove(update.stateKey, update);
        }
    }

    static boolean rememberMode(AppReference key, AppWindowState.Mode mode) {
        if (key == null || mode == null) return false;
        return remember(null, states -> states.merge(key, new AppWindowState(mode, null), AppWindowStateStore::overlay));
    }

    static boolean rememberWindowBounds(Map<AppReference, RelativeWindowBounds> boundsByApp) {
        if (boundsByApp == null || boundsByApp.isEmpty()) return true;
        Map<AppReference, RelativeWindowBounds> snapshot = new LinkedHashMap<>();
        boundsByApp.forEach((key, bounds) -> { if (key != null && bounds != null) snapshot.put(key, bounds); });
        return snapshot.isEmpty() || remember(null, states -> snapshot.forEach((key, bounds) ->
                states.merge(key, new AppWindowState(null, bounds), AppWindowStateStore::overlay)));
    }

    static boolean rememberWindowed(AppReference key, RelativeWindowBounds bounds) {
        if (key == null || bounds == null) return false;
        return remember(null, states -> states.put(key, new AppWindowState(AppWindowState.Mode.WINDOWED, bounds)));
    }

    private static boolean remember(Scope selected, Consumer<Map<AppReference, AppWindowState>> edit) {
        synchronized (STATE_LOCK) {
            Scope scope = selected == null ? active : selected;
            if (scope == active && !OWNERS.isEmpty()) {
                edit.accept(scope.changes);
                return true;
            }
            if (scope != USER) return false;
        }
        synchronized (WRITE_LOCK) {
            final Map<AppReference, AppWindowState> snapshot;
            synchronized (STATE_LOCK) {
                if (active == USER && !OWNERS.isEmpty()) {
                    edit.accept(USER.changes);
                    return true;
                }
                snapshot = detachUserChanges();
            }
            return persist(snapshot, edit);
        }
    }

    /** Both locks held. New edits must not inherit fields already being written. */
    private static Map<AppReference, AppWindowState> detachUserChanges() {
        if (USER.changes.isEmpty()) return Map.of();
        flushing = USER.changes;
        USER.changes = new LinkedHashMap<>();
        return flushing;
    }

    private static boolean persist(Map<AppReference, AppWindowState> snapshot,
                                   Consumer<Map<AppReference, AppWindowState>> edit) {
        boolean saved = false;
        try {
            saved = DesktopStateStore.update(state -> {
                snapshot.forEach((key, value) -> state.appWindows.merge(key, value, AppWindowStateStore::overlay));
                if (edit != null) edit.accept(state.appWindows);
            });
            return saved;
        } finally {
            if (!snapshot.isEmpty()) synchronized (STATE_LOCK) {
                if (!saved) {
                    USER.changes.forEach((key, value) -> snapshot.merge(key, value, AppWindowStateStore::overlay));
                    USER.changes = snapshot;
                }
                flushing = Map.of();
            }
        }
    }

    static void clearPendingModeUpdatesForTests() {
        synchronized (WRITE_LOCK) {
            synchronized (STATE_LOCK) {
                active = USER;
                flushing = Map.of();
                USER.changes.clear();
                USER.pending.clear();
                USER.committed.clear();
                OWNERS.clear();
                nextSequence = 0;
            }
        }
    }
}
