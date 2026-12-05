package io.github.mekhontsev.magicdesk;

import android.os.Looper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Explicit, revocable contributions to a live workspace; never owns the graphical session. */
final class GraphicalShells {
    record State(int displayId, String workspaceId, String error) { }
    private static final Map<String, Binding> bindings = new LinkedHashMap<>();
    private static final ShellChangeListeners listeners = new ShellChangeListeners();
    private static volatile Map<String, State> published = Map.of();
    private static final State NONE = new State(-1, "", "");

    static State state(String session) {
        return published.getOrDefault(session, NONE);
    }

    static void select(GraphicalSessions.Session session, String workspaceId) {
        checkThread();
        if (workspaceId == null || workspaceId.isEmpty()) { release(session.id()); return; }
        if (session.offscreen().enabled()) throw new IllegalStateException("Release offscreen output before binding a Desktop workspace");
        if (!session.ready() || !session.canIntegrateShell())
            throw new IllegalStateException("This graphical session cannot contribute shell components");
        var selected = DesktopRuntimeBridge.getWorkspaces().stream()
                .filter(item -> item.workspace().id.equals(workspaceId)).findFirst().orElse(null);
        var workspace = selected == null ? null : DesktopRuntimeBridge.getWorkspaceRuntime(selected.activeWorkspaceDisplayId());
        var host = workspace == null ? null : workspace.host();
        if (host == null || workspace.isClosed() || !workspace.id.equals(workspaceId))
            throw new IllegalStateException("Select a ready Desktop workspace");
        var existing = bindings.get(session.id());
        if (existing != null && existing.host == host && existing.state.workspaceId().equals(workspace.id)) return;
        var binding = new Binding(session, workspace, host);
        bindings.put(session.id(), binding);
        try {
            if (existing != null) existing.retire();
            if (bindings.get(session.id()) != binding || binding.ended) return;
            session.listen(binding.sessionChanged);
            var contribution = session.bindShell(host, binding::ended);
            if (binding.ended) { contribution.close(); return; }
            binding.contribution = contribution;
        } catch (Exception error) {
            binding.ended(ShellAccess.usefulMessage(error));
            throw new IllegalStateException(ShellAccess.usefulMessage(error), error);
        }
        changed();
    }

    static void release(String session) {
        checkThread();
        var binding = bindings.get(session);
        if (binding != null) release(binding);
    }

    private static void release(Binding binding) {
        if (!bindings.remove(binding.session.id(), binding)) return;
        try { binding.retire(); }
        finally { changed(); }
    }

    static void releaseHost(DesktopShellActivity host) {
        checkThread();
        ResourceCleanup.all(List.copyOf(bindings.values()), binding -> {
            if (binding.host == host) release(binding);
        }, null);
    }

    static void listen(Runnable listener) { checkThread(); listeners.add(listener); }
    static void unlisten(Runnable listener) { checkThread(); listeners.remove(listener); }
    private static void changed() {
        var snapshot = new LinkedHashMap<String, State>();
        bindings.forEach((id, binding) -> snapshot.put(id, binding.state));
        published = Map.copyOf(snapshot);
        listeners.publish();
    }

    private static final class Binding {
        final GraphicalSessions.Session session;
        final DesktopWorkspaceRuntime workspace;
        final Runnable sessionChanged;
        State state;
        AutoCloseable contribution;
        DesktopShellActivity host;
        boolean ended;

        Binding(GraphicalSessions.Session session, DesktopWorkspaceRuntime workspace, DesktopShellActivity host) {
            this.session = session;
            this.workspace = workspace;
            this.host = host;
            state = new State(workspace.displayId, workspace.id, "");
            sessionChanged = () -> {
                if (bindings.get(session.id()) != this) return;
                if (session.stopped()) release(this);
                else if (!session.ready()) ended("Graphical session is unavailable");
            };
        }

        void ended(String reason) {
            checkThread();
            if (ended) return;
            // Android can detach the child before Activity teardown, after this workspace residency has ended.
            if (workspace.isClosed() && bindings.get(session.id()) == this) {
                release(this);
                return;
            }
            finish(reason);
            if (bindings.get(session.id()) == this) changed();
        }

        void retire() {
            try { session.unlisten(sessionChanged); }
            finally { if (!ended) finish(""); }
        }

        private void finish(String reason) {
            ended = true;
            host = null;
            state = new State(-1, "", reason == null ? "" : reason);
            var previous = contribution;
            contribution = null;
            if (previous != null) {
                try { previous.close(); }
                catch (Exception error) { state = new State(-1, "", ShellAccess.usefulMessage(error)); }
            }
        }
    }

    private static void checkThread() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Shell integration requires main thread");
    }
    private GraphicalShells() { }
}
