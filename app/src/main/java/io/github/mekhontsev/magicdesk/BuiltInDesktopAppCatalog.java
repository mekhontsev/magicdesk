package io.github.mekhontsev.magicdesk;

import android.content.Intent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Describes user-facing MagicDesk tasks without admitting shell infrastructure. */
final class BuiltInDesktopAppCatalog {

    static final class Entry {
        final AppLaunchTarget launchTarget;
        final int fallbackLabelResId;
        final boolean listedInLauncher;
        final boolean multipleWindows;
        final boolean pinnable;
        final boolean remembersWindowState;
        final RelativeWindowBounds defaultWindowBounds;

        private Entry(
                final AppLaunchTarget launchTarget,
                final int fallbackLabelResId,
                final boolean listedInLauncher,
                final boolean multipleWindows,
                final boolean pinnable,
                final boolean remembersWindowState,
                final RelativeWindowBounds defaultWindowBounds) {
            this.launchTarget = launchTarget;
            this.fallbackLabelResId = fallbackLabelResId;
            this.listedInLauncher = listedInLauncher;
            this.multipleWindows = multipleWindows;
            this.pinnable = pinnable;
            this.remembersWindowState = remembersWindowState;
            this.defaultWindowBounds = defaultWindowBounds;
        }
    }

    private static final String PACKAGE_NAME = BuildConfig.APPLICATION_ID;
    private static final Entry FILES = new Entry(
            AppLaunchTarget.explicit(
                    PACKAGE_NAME,
                    FileManagerActivity.class.getName(),
                    Intent.ACTION_MAIN),
            R.string.file_manager_title,
            true,
            true,
            true,
            true,
            null);
    private static final Entry SETTINGS = new Entry(
            AppLaunchTarget.explicit(
                    PACKAGE_NAME,
                    SettingsActivity.class.getName(),
                    ""),
            R.string.settings_title,
            false,
            false,
            false,
            true,
            new RelativeWindowBounds(5000, 5000, 4500, 8000));
    private static final Entry APP_PRESENTATION_SETTINGS = new Entry(
            AppLaunchTarget.explicit(
                    PACKAGE_NAME,
                    AppPresentationSettingsActivity.class.getName(),
                    ""),
            R.string.app_presentation_profiles_title,
            false,
            false,
            false,
            true,
            new RelativeWindowBounds(5000, 5000, 4500, 7000));
    private static final Entry CONSOLE = new Entry(
            AppLaunchTarget.explicit(
                    PACKAGE_NAME,
                    CommandConsoleActivity.class.getName(),
                    ""),
            R.string.console_title,
            false,
            true,
            false,
            true,
            new RelativeWindowBounds(5000, 5000, 4800, 7600));
    private static final Entry TASK_MANAGER = new Entry(
            AppLaunchTarget.explicit(
                    PACKAGE_NAME,
                    TaskManagerActivity.class.getName(),
                    ""),
            R.string.task_manager_title,
            false,
            false,
            false,
            true,
            new RelativeWindowBounds(5000, 5000, 6200, 7600));
    private static final Entry DIAGNOSTICS = new Entry(
            AppLaunchTarget.explicit(
                    PACKAGE_NAME,
                    DiagnosticsActivity.class.getName(),
                    ""),
            R.string.diagnostics_title,
            false,
            false,
            false,
            true,
            new RelativeWindowBounds(5000, 5000, 6200, 8000));
    private static final Entry LOG_VIEWER = new Entry(
            AppLaunchTarget.explicit(
                    PACKAGE_NAME,
                    AppLogViewerActivity.class.getName(),
                    ""),
            R.string.app_logs_fallback_title,
            false,
            true,
            false,
            true,
            new RelativeWindowBounds(5000, 5000, 6200, 7600));
    private static final Entry GUEST_ACTIVITY = new Entry(
            AppLaunchTarget.explicit(PACKAGE_NAME, GuestActivityViewer.class.getName(), ""),
            R.string.guest_activity, false, true, false, true,
            new RelativeWindowBounds(5000, 5000, 6500, 7200));
    private static final Entry ACTIVITY_EXPLORER = new Entry(
            AppLaunchTarget.explicit(
                    PACKAGE_NAME,
                    ActivityExplorerActivity.class.getName(),
                    ""),
            R.string.activity_explorer_title,
            false,
            false,
            false,
            true,
            new RelativeWindowBounds(5000, 5000, 6800, 8200));
    private static final Entry USER_PROMPT = new Entry(
            AppLaunchTarget.explicit(PACKAGE_NAME, UserPromptActivity.class.getName(), ""),
            R.string.script_dialog, false, true, false, false,
            new RelativeWindowBounds(5000, 5000, 4000, 5500));
    private static final Entry COMPOSED_DESKTOP = new Entry(
            AppLaunchTarget.explicit(PACKAGE_NAME, ComposedDesktopActivity.class.getName(), ""),
            R.string.composed_desktop, false, false, false, false, null);
    private static final Entry DISPLAY_VIEWER = new Entry(
            AppLaunchTarget.explicit(PACKAGE_NAME, DisplayViewerActivity.class.getName(), ""),
            R.string.display_viewer, true, true, true, true,
            new RelativeWindowBounds(5000, 5000, 7000, 8000));
    private static final Entry GRAPHICS = new Entry(
            AppLaunchTarget.explicit(PACKAGE_NAME, GraphicalSessionsActivity.class.getName(), ""),
            R.string.graphics_title, true, true, true, true,
            new RelativeWindowBounds(5000, 5000, 7000, 8000));
    private static final Entry LINUX_INSTALL = new Entry(
            AppLaunchTarget.explicit(PACKAGE_NAME, LinuxInstallActivity.class.getName(), ""),
            R.string.linux_install_title, true, false, true, true,
            new RelativeWindowBounds(5000, 5000, 5500, 8000));
    private static final Entry X11_WINDOW = new Entry(
            AppLaunchTarget.explicit(PACKAGE_NAME, X11Activity.class.getName(), ""),
            R.string.x11_title, false, true, false, true,
            new RelativeWindowBounds(5000, 5000, 7000, 8000));
    private static final Entry WAYLAND_WINDOW = new Entry(
            AppLaunchTarget.explicit(PACKAGE_NAME, WaylandActivity.class.getName(), ""),
            R.string.wayland_title, false, true, false, true,
            new RelativeWindowBounds(5000, 5000, 7000, 8000));
    private static final List<Entry> ENTRIES = Collections.unmodifiableList(
            Arrays.asList(
                    FILES,
                    SETTINGS,
                    APP_PRESENTATION_SETTINGS,
                    CONSOLE,
                    TASK_MANAGER,
                    DIAGNOSTICS,
                    LOG_VIEWER,
                    GUEST_ACTIVITY,
                    ACTIVITY_EXPLORER,
                    USER_PROMPT, COMPOSED_DESKTOP, DISPLAY_VIEWER, GRAPHICS, LINUX_INSTALL, X11_WINDOW, WAYLAND_WINDOW));

    private BuiltInDesktopAppCatalog() {
    }

    // A diagnostic fixture is a private-display client, never a launcher or tool entry.
    static AppLaunchTarget windowTarget(String component) {
        if (DesktopSelfTestComponents.FIXTURE_CLASS.equals(component))
            return AppLaunchTarget.explicit(PACKAGE_NAME, component, "");
        var entry = findComponent(component);
        return entry == null || entry == COMPOSED_DESKTOP ? null : entry.launchTarget;
    }

    static boolean hostsApplications(AppLaunchTarget target) {
        final Entry entry = find(target);
        return entry == X11_WINDOW || entry == WAYLAND_WINDOW;
    }

    static int symbolicIcon(AppLaunchTarget target) {
        final Entry entry = find(target);
        if (entry == CONSOLE) return R.drawable.ic_file_console;
        if (entry == DISPLAY_VIEWER || entry == GRAPHICS) return R.drawable.ic_show_desktop;
        return 0;
    }

    static AppLaunchTarget filesTarget() {
        return FILES.launchTarget;
    }

    static AppLaunchTarget settingsTarget() {
        return SETTINGS.launchTarget;
    }

    static AppLaunchTarget appPresentationSettingsTarget() {
        return APP_PRESENTATION_SETTINGS.launchTarget;
    }

    static AppLaunchTarget consoleTarget() {
        return CONSOLE.launchTarget;
    }

    static AppLaunchTarget taskManagerTarget() {
        return TASK_MANAGER.launchTarget;
    }

    static AppLaunchTarget diagnosticsTarget() {
        return DIAGNOSTICS.launchTarget;
    }

    static AppLaunchTarget logViewerTarget() {
        return LOG_VIEWER.launchTarget;
    }

    static AppLaunchTarget activityExplorerTarget() {
        return ACTIVITY_EXPLORER.launchTarget;
    }

    static List<Entry> launcherEntries() {
        final List<Entry> result = new ArrayList<>();
        for (final Entry entry : ENTRIES) {
            if (entry.listedInLauncher) {
                result.add(entry);
            }
        }
        return Collections.unmodifiableList(result);
    }

    static List<Entry> searchEntries() {
        final List<Entry> result = new ArrayList<>();
        for (final Entry entry : ENTRIES) {
            if (entry != COMPOSED_DESKTOP && entry != LOG_VIEWER && entry != GUEST_ACTIVITY && entry != USER_PROMPT
                    && entry != X11_WINDOW && entry != WAYLAND_WINDOW) {
                result.add(entry);
            }
        }
        return Collections.unmodifiableList(result);
    }

    static Entry find(final AppLaunchTarget target) {
        if (target == null || !PACKAGE_NAME.equals(target.packageName)) {
            return null;
        }
        for (final Entry entry : ENTRIES) {
            if (entry.launchTarget.equals(target)) {
                return entry;
            }
        }
        return null;
    }

    static Entry findComponent(final String component) {
        for (final Entry entry : ENTRIES) {
            if (entry.launchTarget.activityClassName.equals(component)) {
                return entry;
            }
        }
        return null;
    }

    static Entry find(final TaskRepository.TaskEntry task) {
        if (task == null || !PACKAGE_NAME.equals(task.packageName)) {
            return null;
        }
        for (final Entry entry : ENTRIES) {
            if (entry.launchTarget.matchesTask(task)) {
                return entry;
            }
        }
        return null;
    }

    static boolean isManagedTask(final TaskRepository.TaskEntry task) {
        return find(task) != null;
    }

    static boolean supportsMultipleWindows(final AppLaunchTarget target) {
        final Entry entry = find(target);
        return entry == null || entry.multipleWindows;
    }

    static RuntimeCapabilities.Service requiredService(final AppLaunchTarget target) {
        final Entry entry = find(target);
        // These tools operate on shared privileged storage, tasks or displays.
        // Terminal/X11 hosts can also present an already retained session.
        return entry == FILES || entry == APP_PRESENTATION_SETTINGS || entry == TASK_MANAGER
                || entry == LOG_VIEWER || entry == DISPLAY_VIEWER || entry == COMPOSED_DESKTOP
                ? RuntimeCapabilities.Service.SHELL : RuntimeCapabilities.Service.BUILTIN_UI;
    }

    static boolean isPinnable(final AppLaunchTarget target) {
        final Entry entry = find(target);
        return entry == null || entry.pinnable;
    }

    static boolean remembersWindowState(final AppLaunchTarget target) {
        final Entry entry = find(target);
        return entry == null || entry.remembersWindowState;
    }

    static boolean remembersWindowState(
            final TaskRepository.TaskEntry task) {
        final Entry entry = find(task);
        return entry == null || entry.remembersWindowState;
    }

    static boolean isUserApplication(final String packageName, final String componentName) {
        if (!PackageNameValidator.isSafe(packageName)) {
            return false;
        }
        if (!PACKAGE_NAME.equals(packageName)) {
            return true;
        }
        for (final Entry entry : ENTRIES) {
            if (entry.launchTarget.matchesTask(packageName, componentName, componentName)) {
                return true;
            }
        }
        return false;
    }

    static RelativeWindowBounds defaultWindowBounds(
            final AppLaunchTarget target) {
        final Entry entry = find(target);
        return entry == null ? null : entry.defaultWindowBounds;
    }

}
