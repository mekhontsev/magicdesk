package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.widget.Toast;

import java.util.List;

/** Opens a running Linux session's whole-desktop viewer fullscreen on a chosen display. */
final class LinuxDesktopPlacement {
    private LinuxDesktopPlacement() {
    }

    static void open(final Activity activity, final DesktopDisplayInfo display) {
        final List<GraphicalSessions.Session> sessions = GraphicalSessions.list().stream()
                .filter(session -> session.ready() && !session.stopped() && session.desktop())
                .toList();
        if (sessions.isEmpty()) {
            UiDialogs.builder(activity).setTitle(R.string.display_linux_desktop)
                    .setMessage(R.string.display_linux_desktop_none)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.graphics_title, (dialog, which) -> openSessions(activity))
                    .show();
        } else if (sessions.size() == 1) {
            launch(activity, sessions.get(0), display);
        } else {
            final String[] names = sessions.stream().map(GraphicalSessions.Session::name).toArray(String[]::new);
            UiDialogs.builder(activity).setTitle(R.string.display_linux_desktop)
                    .setItems(names, (dialog, which) -> launch(activity, sessions.get(which), display))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }
    }

    private static void launch(final Activity activity, final GraphicalSessions.Session session,
            final DesktopDisplayInfo display) {
        try {
            ToolApplications.open(activity, session.windowIntent(activity, 0),
                    ToolLaunchTarget.resolve("display", display.id, DesktopRuntimeBridge.workspaceDisplayIds()),
                    display.uniqueId, DesktopLaunchPresentation.forMode(DesktopLaunchMode.FULLSCREEN),
                    error -> report(activity, error));
        } catch (RuntimeException error) {
            report(activity, error);
        }
    }

    private static void openSessions(final Activity activity) {
        try {
            ToolApplications.openSibling(activity, GraphicalSessionsActivity.createIntent(activity),
                    error -> report(activity, error));
        } catch (RuntimeException error) {
            report(activity, error);
        }
    }

    private static void report(final Activity activity, final Throwable error) {
        if (error == null) return;
        activity.runOnUiThread(() -> Toast.makeText(activity,
                error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(),
                Toast.LENGTH_LONG).show());
    }
}
