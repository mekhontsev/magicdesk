package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.Intent;

/** Built-in application entry points shared by phone UI and automation. */
final class ToolApplications {
    record WindowPlacement(ToolLaunchTarget target, String uniqueId, DesktopLaunchPresentation presentation) { }
    private ToolApplications() { }

    static ToolLaunchTarget targetFor(android.app.Activity activity) {
        int display = activity.getDisplay() == null ? 0 : activity.getDisplay().getDisplayId();
        var frame = BuiltInWindowRegistry.composedFrame(activity.getTaskId());
        return frame != null && display == frame.sourceId()
                ? frame.target() : DesktopEngine.resolveToolTarget("auto", display);
    }

    static Intent intent(final Context context, final String name) {
        return switch (name) {
            case "files" -> FileManagerActivity.createIntent(context);
            case "console" -> CommandConsoleActivity.createIntent(context);
            case "termux" -> CommandConsoleActivity.createTermuxIntent(context);
            case "task_manager" -> TaskManagerActivity.createIntent(context);
            case "settings" -> SettingsActivity.createIntent(context);
            case "app_profiles" -> AppPresentationSettingsActivity.createIntent(context);
            case "diagnostics" -> DiagnosticsActivity.createIntent(context);
            case "activity_explorer" -> ActivityExplorerActivity.createIntent(context);
            case "composed_desktop" -> new Intent(context, ComposedDesktopActivity.class);
            case "display_viewer" -> DisplayViewerActivity.createIntent(context);
            case "graphics" -> GraphicalSessionsActivity.createIntent(context);
            case "linux_install" -> LinuxInstallActivity.createIntent(context);
            default -> throw new IllegalArgumentException("unknown built-in application: " + name);
        };
    }

    static void open(final Context context, final Intent intent, final ToolLaunchTarget target,
            final String uniqueId, final BuiltInWindowLauncher.Callback callback) {
        open(context, intent, target, uniqueId, null, callback);
    }

    static void open(final Context context, final Intent intent, final ToolLaunchTarget target,
            final String uniqueId, final DesktopLaunchPresentation presentation,
            final BuiltInWindowLauncher.Callback callback) {
        final android.content.ComponentName component = intent.getComponent();
        if (component == null || !context.getPackageName().equals(component.getPackageName())) {
            throw new IllegalArgumentException("built-in application must belong to MagicDesk");
        }
        final BuiltInDesktopAppCatalog.Entry entry =
                BuiltInDesktopAppCatalog.findComponent(component.getClassName());
        if (entry == null) { throw new IllegalArgumentException("unknown built-in application"); }
        RuntimeCapabilities.current(context).require(context,
                BuiltInDesktopAppCatalog.requiredService(entry.launchTarget));
        if (component.getClassName().equals(ComposedDesktopActivity.class.getName())) {
            if (target.desktop) throw new IllegalArgumentException("Select an independent display");
            TaskCommandQueue.execute(() -> {
                try {
                    var display = DesktopDisplayCatalog.require(target.displayId, uniqueId);
                    if (!display.canHostDesktop && !display.requiresPortableDesktop)
                        throw new IllegalStateException("Select a public display");
                    if (DesktopRuntimeBridge.hasWorkspace(display.id))
                        throw new IllegalStateException("Display already has a managed desktop");
                    ComposedDesktopActivity.show(context, intent, entry.launchTarget, display, presentation, callback);
                } catch (java.io.IOException | RuntimeException error) {
                    BuiltInWindowLauncher.complete(context, callback, error);
                }
            });
            return;
        }
        var host = target.desktop ? BuiltInWindowRegistry.composed(target.displayId, uniqueId) : null;
        if (host != null) {
            var policy = presentation == null ? DesktopLaunchPresentation.automatic() : presentation;
            host.runOnUiThread(() -> {
                if (BuiltInWindowRegistry.composed(target.displayId, uniqueId) != host) {
                    BuiltInWindowLauncher.complete(context, callback, new IllegalStateException("Desktop closed or replaced"));
                    return;
                }
                host.composedWindows().openBuiltIn(intent, host.getString(entry.fallbackLabelResId), policy, result -> {
                    if (result.succeeded()) RecentApplications.recordBuiltIn(host, intent, entry.launchTarget,
                            RecentLaunchScope.DESKTOP);
                    BuiltInWindowLauncher.complete(context, callback, result.succeeded() ? null : result.asException());
                });
            });
            return;
        }
        BuiltInWindowLauncher.launch(context, intent, entry.launchTarget, target, uniqueId, presentation, callback);
    }

    /** A child tool follows its source task, including an independent task over an active Desktop. */
    static void openSibling(final android.app.Activity source, final Intent intent,
            final BuiltInWindowLauncher.Callback callback) {
        openSibling(source, intent, null, callback);
    }

    static void openSibling(final android.app.Activity source, final Intent intent,
            final DesktopLaunchPresentation presentation, final BuiltInWindowLauncher.Callback callback) {
        final int display = source.getDisplay() == null ? 0 : source.getDisplay().getDisplayId();
        final int taskId = source.getTaskId();
        if (display == 0 && !source.isInMultiWindowMode() && !DesktopRuntimeBridge.hasWorkspace(0)) {
            open(source, intent, ToolLaunchTarget.resolve("phone", 0, java.util.Set.of()),
                    null, null, callback);
            return;
        }
        TaskCommandQueue.execute(() -> {
            try {
                final var placement = windowPlacement(display, taskId);
                final boolean windowed = placement.presentation().mode == DesktopLaunchMode.WINDOWED;
                open(source, intent, placement.target(), placement.uniqueId(),
                        placement.target().desktop ? presentation
                                : windowed ? presentation == null ? placement.presentation() : presentation : null,
                        callback);
            } catch (java.io.IOException | RuntimeException error) {
                source.runOnUiThread(() -> { if (!source.isDestroyed() && !source.isFinishing()) callback.onComplete(error); });
            }
        });
    }

    static DesktopLaunchPresentation hostedWindowPresentation(android.app.Activity source,
            io.github.mekhontsev.magicdesk.hosted.HostedWindowLayout layout, float scale) {
        boolean hasParent = layout.parent() != 0;
        boolean sizeLimited = layout.constraints().maxWidth() > 0 || layout.constraints().maxHeight() > 0;
        if ((!hasParent && !sizeLimited) || layout.width() < 1 || layout.height() < 1) return null;
        int display = source.getDisplay() == null ? 0 : source.getDisplay().getDisplayId();
        var work = DesktopRuntimeBridge.getDesktopWorkAreaBounds(display);
        if (work == null || work.isEmpty()) return null;
        var metrics = source.getWindowManager().getCurrentWindowMetrics();
        // Parent identity selects placement, not whether client size limits apply.
        var origin = hasParent ? metrics.getBounds() : work;
        var decor = source.isInMultiWindowMode()
                ? metrics.getWindowInsets().getInsets(android.view.WindowInsets.Type.systemBars())
                : android.graphics.Insets.NONE;
        var published = source.getWindow().getDecorView().getRootWindowInsets();
        // WindowMetrics can omit the caption reported by the attached window.
        if (source.isInMultiWindowMode() && published != null) decor = android.graphics.Insets.max(decor,
                published.getInsets(android.view.WindowInsets.Type.captionBar()));
        var size = layout.constraints().size(layout.width(), layout.height());
        int width = Math.min(work.width(), Math.round(size.width() * scale) + decor.left + decor.right);
        int height = Math.min(work.height(), Math.round(size.height() * scale) + decor.top + decor.bottom);
        int left = Math.max(work.left, Math.min(work.right - width, origin.centerX() - width / 2));
        int top = Math.max(work.top, Math.min(work.bottom - height, origin.centerY() - height / 2));
        var relative = RelativeWindowBounds.from(new android.graphics.Rect(left, top, left + width, top + height), work);
        return new DesktopLaunchPresentation(DesktopLaunchMode.WINDOWED, relative, DesktopTaskInstancePolicy.CREATE_NEW, -1);
    }

    /** Initial client offer, before an Android host exists to publish caption insets. */
    static DesktopLaunchPresentation hostedWindowPresentation(int display,
            io.github.mekhontsev.magicdesk.hosted.HostedWindowLayout layout, float scale) {
        var work = DesktopRuntimeBridge.getDesktopWorkAreaBounds(display);
        if (work == null || work.isEmpty()) throw new IllegalStateException("Desktop launch area is unavailable");
        var size = layout.constraints().size(layout.width(), layout.height());
        int width = Math.min(work.width(), Math.max(1, Math.round(size.width() * scale)));
        int height = Math.min(work.height(), Math.max(1, Math.round(size.height() * scale)));
        int left = work.centerX() - width / 2, top = work.centerY() - height / 2;
        return new DesktopLaunchPresentation(DesktopLaunchMode.WINDOWED,
                RelativeWindowBounds.from(new android.graphics.Rect(left, top, left + width, top + height), work),
                DesktopTaskInstancePolicy.CREATE_NEW, -1);
    }

    /** One-shot ownership capture on the command queue; never infers ownership from the display alone. */
    static WindowPlacement windowPlacement(int display, int taskId) throws java.io.IOException {
        var frame = BuiltInWindowRegistry.composedFrame(taskId);
        if (frame != null) {
            if (display != frame.sourceId()) throw new java.io.IOException("Source window has moved");
            return frame.placement();
        }
        boolean managed = false;
        DesktopLaunchMode mode = DesktopLaunchMode.FULLSCREEN;
        RelativeWindowBounds bounds = null;
        if (DesktopRuntimeBridge.hasWorkspace(display) || OrdinaryActivityLaunch.canLaunchWindowed()) {
            final var snapshot = TaskRepository.loadNow(display);
            if (!snapshot.available) throw new java.io.IOException(snapshot.error);
            final var task = snapshot.tasks.stream().filter(item -> item.taskId == taskId)
                    .findFirst().orElseThrow(() -> new java.io.IOException("Source window has closed or moved"));
            final String ownership = ApplicationTaskPlacement.ownership(task, snapshot);
            if ("unknown".equals(ownership)) throw new java.io.IOException("Source window ownership is unavailable");
            managed = "desktop".equals(ownership);
            if (task.isFreeform()) {
                mode = DesktopLaunchMode.WINDOWED;
                bounds = RelativeWindowBounds.from(task.bounds, FloatingWindowController.getWorkAreaBounds(display));
            }
        }
        return new WindowPlacement(DesktopRuntimeBridge.resolveToolTarget(managed ? "desktop" : "display", display), DesktopDisplayCatalog.require(display, null).uniqueId,
                new DesktopLaunchPresentation(mode, bounds, DesktopTaskInstancePolicy.CREATE_NEW, -1));
    }

    /** Pure position changes need not deliver Activity.onConfigurationChanged. Read the final local bounds. */
    static DesktopLaunchPresentation replacementPresentation(android.app.Activity activity, WindowPlacement placement) {
        var frame = BuiltInWindowRegistry.composedFrame(activity.getTaskId());
        if (frame != null) {
            if (activity.getDisplay() == null || activity.getDisplay().getDisplayId() != frame.sourceId()
                    || !frame.belongsTo(placement.target(), placement.uniqueId()))
                throw new IllegalStateException("Window changed desktop");
            return frame.placement().presentation();
        }
        if (activity.getDisplay() == null || activity.getDisplay().getDisplayId() != placement.target().displayId) {
            throw new IllegalStateException("Window moved away from its verified destination");
        }
        final var previous = placement.presentation();
        if (previous.mode != DesktopLaunchMode.WINDOWED) return previous;
        final var bounds = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
        var workArea = DesktopRuntimeBridge.getDesktopWorkAreaBounds(placement.target().displayId);
        if (workArea == null && !placement.target().desktop) {
            workArea = activity.getWindowManager().getMaximumWindowMetrics().getBounds();
        }
        final var relative = RelativeWindowBounds.from(bounds, workArea);
        if (relative == null) throw new IllegalStateException("Final window geometry is unavailable");
        return new DesktopLaunchPresentation(DesktopLaunchMode.WINDOWED, relative,
                DesktopTaskInstancePolicy.CREATE_NEW, -1);
    }
}
