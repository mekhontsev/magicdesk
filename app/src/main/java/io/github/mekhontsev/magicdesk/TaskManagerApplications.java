package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.pm.PackageManager;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Joins window and session catalogs; it owns neither and does not infer ownership from process names. */
final class TaskManagerApplications {
    sealed interface Target permits AndroidApp, Terminal, Tmux, Graphics { }
    record AndroidApp(TaskRepository.TaskEntry task) implements Target { }
    record Terminal(ConsoleTerminalRegistry.Snapshot session) implements Target { }
    record Tmux(TmuxSessionProvider.Session session) implements Target { }
    record Graphics(String sessionId) implements Target { }
    record Entry(String id, String title, String detail, Target target,
            List<TaskRepository.TaskEntry> windows, Set<SystemProcessSnapshot.Identity> processes) { }

    static List<Entry> collect(Context context, List<TaskRepository.TaskEntry> tasks,
            List<ConsoleTerminalRegistry.Snapshot> terminals, TmuxSessionProvider.Snapshot tmux,
            SystemMonitorRepository.Snapshot monitor, int ownTask, int termuxUid) {
        final var profile = AppProfile.current(context);
        final var visible = tasks.stream().filter(t -> t.taskId != ownTask && profile.owns(t.userId)
                && DesktopManagedTaskPolicy.isControllableApplicationTask(t)).toList();
        final var processes = monitor.catalog();
        final int shellUid = ShellAccess.currentSnapshot().uid;
        final var result = new ArrayList<Entry>();
        final Set<Integer> claimed = new HashSet<>();
        for (var item : TerminalSessions.merge(terminals, tmux)) {
            final var terminal = item.terminal();
            final var server = item.tmux();
            final var ids = new HashSet<Integer>();
            final var pids = new HashSet<Integer>();
            if (server != null && tmux != null) {
                pids.addAll(tmux.panes.getOrDefault(server.id, Set.of()));
                for (var t : terminals) if (TerminalSessions.belongsTo(t, server, tmux)) ids.add(t.taskId);
            } else if (terminal != null) {
                ids.add(terminal.taskId);
                if (terminal.processId > 0 && terminal.processId <= Integer.MAX_VALUE) pids.add((int) terminal.processId);
            }
            final var windows = visible.stream().filter(t -> ids.contains(t.taskId)).toList();
            for (var window : windows) claimed.add(window.taskId);
            final var backend = server != null ? DesktopExecBackend.TERMUX : DesktopExecBackend.parse(terminal.backend);
            final int uid = processUid(backend, android.os.Process.myUid(), shellUid, termuxUid);
            final String title = item.title(context);
            result.add(new Entry(server != null ? "tmux:" + server.id + ":" + server.createdSeconds : terminal.id,
                    title, server != null ? "tmux | " + server.windows + " windows | " + server.attachedClients + " clients"
                            : terminal.backend + " | " + terminal.workingDirectory,
                    server != null ? new Tmux(server) : new Terminal(terminal), windows,
                    processes.descendants(pids, uid)));
        }
        final var graphics = graphics(GraphicalSessions.list(), visible, processes,
                context.getString(R.string.task_manager_server_resources));
        result.addAll(graphics);
        for (var entry : graphics) for (var window : entry.windows()) claimed.add(window.taskId);
        for (var task : visible) {
            if (claimed.contains(task.taskId)) continue;
            String label = task.packageName;
            int uid = -1;
            try {
                final var info = context.getPackageManager().getApplicationInfo(task.packageName, 0);
                label = context.getPackageManager().getApplicationLabel(info).toString(); uid = info.uid;
            } catch (PackageManager.NameNotFoundException ignored) { }
            final int owner = uid;
            final String title = TaskTitle.resolve(context, null, task);
            result.add(new Entry("task:" + task.userId + ":" + task.taskId,
                    title.equals(task.packageName) ? label : title, task.packageName + " | " + task.windowingMode,
                    new AndroidApp(task), List.of(task),
                    processes.matching(p -> p.uid == owner && (p.name.equals(task.packageName)
                            || p.name.startsWith(task.packageName + ":")))));
        }
        result.sort(java.util.Comparator.comparing(Entry::title, String.CASE_INSENSITIVE_ORDER).thenComparing(Entry::id));
        return List.copyOf(result);
    }

    static int processUid(DesktopExecBackend backend, int appUid, int shellUid, int termuxUid) {
        return switch (backend) {
            case APP -> appUid;
            case SHELL -> shellUid;
            case TERMUX -> termuxUid;
        };
    }

    static List<Entry> graphics(List<GraphicalSessions.Session> sessions,
            List<TaskRepository.TaskEntry> tasks, ProcessCatalog processes, String resourceLabel) {
        final var result = new ArrayList<Entry>();
        for (var session : sessions) {
            if (session.stopped()) continue;
            final var ids = new HashSet<Integer>();
            for (var host : session.hosts()) ids.add(host.taskId());
            final var windows = tasks.stream().filter(t -> ids.contains(t.taskId)).toList();
            final int uid = session.identity().serverUid();
            // Both backends publish their unique session ID as the server process name.
            final var server = processes.matching(p -> p.uid == uid && p.name.equals(session.id()));
            result.add(new Entry(session.id(), session.name(), session.protocol() + " | "
                    + session.state().toLowerCase(java.util.Locale.ROOT) + " | " + resourceLabel,
                    new Graphics(session.id()), windows, server));
        }
        return List.copyOf(result);
    }
    /** Resolve on demand, never during process sampling. A process name need not name its owner. */
    static AppIdentity processApplication(Context context, int uid) {
        if (uid == context.getApplicationInfo().uid || !android.os.Process.isApplicationUid(uid)
                || !android.os.UserHandle.getUserHandleForUid(uid).equals(FrameworkUserApi.clientUserHandle(context)))
            return null;
        final var pm = context.getPackageManager();
        try {
            final String[] names = pm.getPackagesForUid(uid);
            if (names == null || names.length != 1 || !PackageNameValidator.isSafe(names[0])) return null;
            final var info = pm.getPackageInfo(names[0], 0);
            // Package visibility can hide siblings sharing this UID.
            if (info.sharedUserId != null || info.applicationInfo == null || info.applicationInfo.uid != uid)
                return null;
            return AppProfile.current(context).application(names[0]);
        } catch (PackageManager.NameNotFoundException | SecurityException unavailable) {
            return null;
        }
    }
    private TaskManagerApplications() { }
}
