package io.github.mekhontsev.magicdesk;

import android.content.Context;
import java.io.IOException;

/** Live source admission independent of APK packaging. */
final class LauncherEntries {
    private LauncherEntries() { }

    static LauncherTarget capture(Context context, DesktopApplicationRepository.Entry entry, String termuxPackage) {
        if (!entry.shortcut.hasExecLaunch() || entry.desktopFilePath.isBlank())
            throw new IllegalArgumentException("A saved Linux application is required");
        var catalog = ApplicationCatalog.get(context).snapshot();
        String path = entry.desktopFilePath;
        String source = catalog.guest().entries().stream().anyMatch(item -> item.desktopFilePath.equals(path)) ? "guest"
                : catalog.termux().entries().stream().anyMatch(item -> item.desktopFilePath.equals(path)) ? "termux" : "desktop";
        String endpoint = "";
        int termuxUid = -1;
        if (entry.shortcut.execBackend == DesktopExecBackend.TERMUX) {
            var termux = TermuxIntegration.inspect(context);
            termux.requireAvailable();
            if (termuxPackage != null && !termuxPackage.isEmpty() && !termux.packageName.equals(termuxPackage))
                throw new IllegalStateException("The selected Termux identity has changed");
            endpoint = termux.packageName; termuxUid = termux.uid;
        }
        int shellUid = source.equals("termux") ? -1
                : source.equals("guest") && entry.shortcut.execBackend == DesktopExecBackend.APP ? android.system.Os.getuid()
                : ShellAccess.currentSnapshot().readyUidOr(-1);
        return new LauncherTarget(source, path, endpoint, termuxUid, shellUid,
                AppProfile.current(context).serialNumber);
    }

    static void requireIdentity(Context context, LauncherTarget target) {
        if (target.profile() != AppProfile.current(context).serialNumber)
            throw new SecurityException("Launcher belongs to another Android profile");
        if (!target.termuxPackage().isEmpty()) {
            var endpoint = TermuxIntegration.inspect(context);
            endpoint.requireAvailable();
            if (!target.termuxPackage().equals(endpoint.packageName) || target.termuxUid() != endpoint.uid)
                throw new IllegalStateException("The launcher Termux identity is unavailable");
        }
        if (target.shellUid() >= 10000 ? target.shellUid() != android.system.Os.getuid()
                : target.shellUid() >= 0 && ShellAccess.currentSnapshot().readyUidOr(-1) != target.shellUid())
            throw new IllegalStateException("The launcher shell identity is unavailable");
    }

    static DesktopApplicationShortcut resolve(Context context, LauncherTarget target) throws IOException {
        requireIdentity(context, target);
        var source = DesktopEntrySource.parse(target.source());
        DesktopEntry entry = source == DesktopEntrySource.DESKTOP ? source.read(context, target.path())
                : DesktopEntrySource.find(source.load(context), target.path()).configured(context);
        requireIdentity(context, target);
        if (!(entry instanceof DesktopApplicationShortcut shortcut) || !shortcut.hasExecLaunch()
                || (shortcut.execBackend == DesktopExecBackend.TERMUX) != !target.termuxPackage().isEmpty()
                || target.source().equals("guest") && (shortcut.execBackend == DesktopExecBackend.APP) != (target.shellUid() >= 10000))
            throw new IOException("The exported Linux application is no longer available");
        return shortcut;
    }
}
