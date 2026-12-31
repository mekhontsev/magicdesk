package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.Intent;
import android.app.Activity;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** One session catalog; tmux owns its programs, the registry owns only its clients. */
final class TerminalSessions {
    private TerminalSessions() { }

    record Item(ConsoleTerminalRegistry.Snapshot terminal, TmuxSessionProvider.Session tmux) {
        boolean isCurrent(String terminalId) { return terminal != null && terminal.id.equals(terminalId); }
        String title(Context context) {
            return tmux != null ? TerminalTaskLabel.named(tmux.name, "tmux") : terminal.taskLabel(context);
        }
    }

    static void resumeMostRecent(final Activity activity) {
        // Resolve at invocation, not when SystemUI builds the notification.
        final var session = ConsoleTerminalRegistry.mostRecent();
        if (session == null) {
            TerminalSessionsDialog.create(activity);
            return;
        }
        open(activity, CommandConsoleActivity.attachIntent(activity, session),
                DesktopEngine.resolveToolTarget("auto", android.view.Display.DEFAULT_DISPLAY), null,
                error -> activity.runOnUiThread(() -> {
                    if (error == null || activity.isFinishing() || activity.isDestroyed()
                            || !activity.hasWindowFocus()) return;
                    if (ConsoleTerminalRegistry.status(session.id) == null) {
                        TerminalSessionsDialog.create(activity);
                    } else {
                        Toast.makeText(activity, ShellAccess.usefulMessage(error), Toast.LENGTH_LONG).show();
                    }
                }));
    }

    static List<Item> merge(List<ConsoleTerminalRegistry.Snapshot> terminals, TmuxSessionProvider.Snapshot tmux) {
        return merge(terminals, tmux, null);
    }

    static List<Item> merge(List<ConsoleTerminalRegistry.Snapshot> terminals, TmuxSessionProvider.Snapshot tmux,
            String currentTerminalId) {
        final List<Item> result = new ArrayList<>();
        final HashSet<String> merged = new HashSet<>();
        if (tmux != null && tmux.available) {
            for (final var session : tmux.sessions) {
                ConsoleTerminalRegistry.Snapshot selected = null;
                for (final var terminal : terminals) {
                    if (!belongsTo(terminal, session, tmux)) continue;
                    merged.add(terminal.id);
                    selected = preferClient(selected, terminal, currentTerminalId);
                }
                result.add(new Item(selected, session));
            }
        }
        for (final var terminal : terminals) {
            if (!merged.contains(terminal.id)) result.add(new Item(terminal, null));
        }
        return result;
    }

    static boolean belongsTo(ConsoleTerminalRegistry.Snapshot terminal,
            TmuxSessionProvider.Session session, TmuxSessionProvider.Snapshot tmux) {
        if (terminal.tmuxSessionId.isEmpty()) return false;
        final String current = tmux.clients.get(terminal.processId);
        // tmux may switch this client to a different session. Its live PID mapping wins.
        if (current != null) return current.equals(session.id);
        return !terminal.ready && terminal.processId <= 0 && terminal.tmuxSessionId.equals(session.id)
                && terminal.tmuxCreatedSeconds == session.createdSeconds;
    }

    static Intent tmuxIntent(Context context, TmuxSessionProvider.Selection selected) {
        ConsoleTerminalRegistry.Snapshot client = null;
        for (final var candidate : ConsoleTerminalRegistry.list()) {
            if (belongsTo(candidate, selected.session(), selected.snapshot()))
                client = preferClient(client, candidate, null);
        }
        return client == null ? CommandConsoleActivity.createTmuxIntent(context, selected.session())
                : CommandConsoleActivity.attachIntent(context, client);
    }

    private static ConsoleTerminalRegistry.Snapshot preferClient(ConsoleTerminalRegistry.Snapshot previous,
            ConsoleTerminalRegistry.Snapshot candidate, String currentId) {
        return previous == null || candidate.id.equals(currentId)
                || !previous.id.equals(currentId) && (candidate.focused || previous.taskId < 0 && candidate.taskId >= 0)
                ? candidate : previous;
    }

    static void open(Context context, Intent intent, ToolLaunchTarget target, String uniqueId,
            BuiltInWindowLauncher.Callback callback) {
        open(context, intent, target, uniqueId, DesktopLaunchPresentation.automatic(), callback);
    }

    static void open(Context context, Intent intent, ToolLaunchTarget target, String uniqueId,
            DesktopLaunchPresentation presentation, BuiltInWindowLauncher.Callback callback) {
        TaskCommandQueue.execute(() -> {
            try {
                target.requireCurrent(DesktopEngine::has);
                if (!target.desktop) OrdinaryActivityLaunch.requirePresentation(presentation);
                InteractiveActivityLaunch.requireDestination(context, target.displayId, uniqueId);
                final String id = CommandConsoleActivity.terminalId(intent);
                final var session = id == null ? null : ConsoleTerminalRegistry.status(id);
                if (session != null && session.taskId >= 0) {
                    var frame = BuiltInWindowRegistry.composedFrame(session.taskId);
                    if (frame != null) {
                        if (!BuildConfig.APPLICATION_ID.equals(frame.task().packageName)
                                || !AppProfile.current(context).owns(frame.task().userId))
                            throw new IOException("Terminal window changed owner");
                        frame.present(target, uniqueId, presentation,
                                result -> callback.onComplete(result.succeeded() ? null : result.asException()));
                        return;
                    }
                    final var local = target.desktop ? InteractiveActivityLaunch.OwnTaskResult.NEEDS_PLACEMENT
                            : InteractiveActivityLaunch.showOwnTask(context, session.taskId, target.displayId, presentation);
                    if (local == InteractiveActivityLaunch.OwnTaskResult.SHOWN) {
                        callback.onComplete(null);
                        return;
                    }
                    if (local == InteractiveActivityLaunch.OwnTaskResult.NEEDS_PLACEMENT) {
                        final var snapshot = TaskRepository.loadAllNow();
                        if (!snapshot.available) { throw new IOException(snapshot.error); }
                        for (final var task : snapshot.tasks) {
                            if (task.taskId == session.taskId
                                    && BuildConfig.APPLICATION_ID.equals(task.packageName)
                                    && AppProfile.current(context).owns(task.userId)) {
                                ApplicationTaskPlacement.place(task, target, uniqueId,
                                        presentation.withInstancePolicy(DesktopTaskInstancePolicy.REUSE_EXISTING),
                                        result -> callback.onComplete(result.success ? null : new IOException(result.message)));
                                return;
                            }
                        }
                    }
                }
                // A retained PTY without a window needs a new Activity, not an
                // unrelated console instance selected by Android's task affinity.
                ToolApplications.open(context, intent, target, uniqueId,
                        presentation.withInstancePolicy(DesktopTaskInstancePolicy.CREATE_NEW), callback);
            } catch (IOException | RuntimeException error) { callback.onComplete(error); }
        });
    }
}
