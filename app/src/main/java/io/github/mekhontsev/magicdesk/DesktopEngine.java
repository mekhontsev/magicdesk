package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Build;

import java.util.Set;

/** Window ownership is independent of whether the output is direct or a viewer. */
enum DesktopEngine {
    SYSTEM(R.string.desktop_engine_system), MAGICDESK(R.string.app_name);

    final int label;
    DesktopEngine(int label) { this.label = label; }

    String wireName() { return name().toLowerCase(java.util.Locale.ROOT); }

    RuntimeCapabilities.Service service() {
        return this == SYSTEM ? RuntimeCapabilities.Service.DESKTOP : RuntimeCapabilities.Service.SHELL;
    }

    static DesktopEngine parse(String name) {
        return switch (name) {
            case "magicdesk" -> MAGICDESK;
            case "system" -> SYSTEM;
            default -> throw new IllegalArgumentException("Unknown desktop engine");
        };
    }

    static boolean systemAvailable() {
        return RuntimeCapabilities.allowsDesktop(Build.VERSION.SDK_INT);
    }

    static DesktopEngine preferred(Context context) {
        if (!systemAvailable()) return MAGICDESK;
        return context.getSharedPreferences("desktop_engine", Context.MODE_PRIVATE)
                .getBoolean("magicdesk", false) ? MAGICDESK : SYSTEM;
    }

    void remember(Context context) {
        context.getSharedPreferences("desktop_engine", Context.MODE_PRIVATE).edit()
                .putBoolean("magicdesk", this == MAGICDESK).apply();
    }

    record Live(DesktopDisplayInfo source, DesktopEngine engine) { }

    static DesktopEngine forLaunch(Context context, Live desktop) {
        return desktop == null ? preferred(context) : desktop.engine();
    }

    record Launch(DesktopEngine engine, boolean portable) { }

    static Launch resolveLaunch(Context context, DesktopDisplayInfo output, DesktopEngine requested, boolean portable) {
        if (requested != null) return new Launch(requested, requested.requiresPortable(output, portable));
        // A portable request addresses the viewer's source, not a desktop behind it.
        var managed = DesktopRuntimeBridge.workspaceDisplayIds();
        if (portable || output.requiresPortableDesktop) {
            var viewer = DisplayPresentations.attachedTo(output);
            if (viewer != null) {
                var existing = on(viewer.source, managed);
                if (existing != null) return new Launch(existing.engine(), true);
            }
        }
        var engine = forLaunch(context, portable ? null : on(output, managed));
        return new Launch(engine, engine.requiresPortable(output, portable));
    }

    static Live visible(DesktopDisplayInfo output, Set<Integer> managed, DisplayPresentations.Session viewer) {
        if (output == null) return null;
        if (viewer != null) {
            var presented = on(viewer.source, managed);
            if (presented != null) return presented;
        }
        return on(output, managed);
    }

    static boolean has(int id) {
        return BuiltInWindowRegistry.composed(id, null) != null || DesktopRuntimeBridge.hasWorkspace(id);
    }

    static boolean hasAny() {
        return DesktopRuntimeBridge.hasWorkspaces() || BuiltInWindowRegistry.hasComposedWorkspace();
    }

    static Set<Integer> workspaceIds() {
        var ids = new java.util.LinkedHashSet<>(DesktopRuntimeBridge.workspaceDisplayIds());
        for (var workspace : BuiltInWindowRegistry.composedWorkspaces()) ids.add(workspace.output.id);
        return ids;
    }

    static ToolLaunchTarget resolveToolTarget(String placement, int displayId) {
        return ToolLaunchTarget.resolve(placement, displayId, DesktopEngine::has, DesktopEngine::workspaceIds);
    }

    static String status(Context context, Live live) {
        return live == null ? context.getString(R.string.display_no_desktop)
                : context.getString(R.string.display_desktop_active) + " (" + context.getString(live.engine.label) + ")";
    }

    static Live on(DesktopDisplayInfo source, Set<Integer> managed) {
        if (managed.contains(source.id)) return new Live(source, SYSTEM);
        return BuiltInWindowRegistry.composed(source.id, source.uniqueId) == null
                ? null : new Live(source, MAGICDESK);
    }

    boolean requiresPortable(DesktopDisplayInfo output, boolean requested) {
        return requested || this == SYSTEM && output.requiresPortableDesktop;
    }

    void launch(Context context, DesktopDisplayInfo output, boolean portable,
            BuiltInWindowLauncher.Callback callback) {
        if (requiresPortable(output, portable)) {
            DesktopPresentationLauncher.start(context, output, this, (source, error) ->
                    callback.onComplete(error == null ? null : new IllegalStateException(error)));
        } else {
            show(context, output, error -> {
                if (error == null && this == MAGICDESK && DisplayPresentations.forSource(output.id) != null)
                    DisplayPresentations.showForSource(output.id, callback);
                else callback.onComplete(error);
            });
        }
    }

    static void requireSystemDestination(int displayId) {
        if (BuiltInWindowRegistry.composed(displayId, null) != null)
            throw new IllegalStateException("Display already has a MagicDesk windowed desktop");
    }

    void show(Context context, DesktopDisplayInfo source, BuiltInWindowLauncher.Callback callback) {
        if (this == SYSTEM) {
            requireSystemDestination(source.id);
            DesktopOperations.showDesktop(source, result -> callback.onComplete(
                    result.success ? null : new IllegalStateException(result.message)));
        } else {
            ToolApplications.open(context, ToolApplications.intent(context, "composed_desktop"),
                    ToolLaunchTarget.display(source.id), source.uniqueId, callback);
        }
    }
}
