package io.github.mekhontsev.magicdesk;

/** Execution environment selected by a Desktop Entry. */
enum DesktopExecBackend {
    SHELL("shell", new DesktopExecCapabilities(
            true, true, true, true)),
    TERMUX("termux", new DesktopExecCapabilities(
            true, true, true, false)),
    APP("app", new DesktopExecCapabilities(true, true, true, true));

    final String wireName;
    private final DesktopExecCapabilities capabilities;

    DesktopExecBackend(
            final String wireName,
            final DesktopExecCapabilities capabilities) {
        this.wireName = wireName;
        this.capabilities = capabilities;
    }

    DesktopExecCapabilities capabilities() {
        return capabilities;
    }

    GuestLaunchPlan.Cli shrootCli() {
        return this == TERMUX ? GuestLaunchPlan.Cli.STANDALONE : GuestLaunchPlan.Cli.MAGICDESK;
    }

    RuntimeCapabilities.Service service() {
        return switch (this) {
            case APP -> RuntimeCapabilities.Service.BUILTIN_UI;
            case SHELL -> RuntimeCapabilities.Service.SHELL;
            case TERMUX -> RuntimeCapabilities.Service.TERMUX;
        };
    }

    String home(android.content.Context context) {
        return switch (this) {
            case APP -> new RuntimeDataPaths(context.getDataDir().toPath()).home().toString();
            case TERMUX -> TermuxIntegration.homeDirectory(context);
            case SHELL -> RuntimeDataPaths.privileged(ShellAccess.currentSnapshot().readyUidOr(2000)).home().toString();
        };
    }

    int title() {
        return switch (this) {
            case APP -> R.string.console_app_title;
            case SHELL -> R.string.executor_android_shell;
            case TERMUX -> R.string.console_termux_title;
        };
    }

    static DesktopExecBackend parse(final String value) {
        final String name = value == null ? "" : value.strip();
        for (final DesktopExecBackend backend : values()) {
            if (backend.wireName.equalsIgnoreCase(name)) {
                return backend;
            }
        }
        throw new IllegalArgumentException("unknown desktop Exec backend");
    }
}
