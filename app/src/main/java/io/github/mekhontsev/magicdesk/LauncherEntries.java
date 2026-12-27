package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Live source admission shared by installed launchers, pinned shortcuts and display actions. */
final class LauncherEntries {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> new Thread(r, "MagicDeskEntries"));

    private LauncherEntries() { }

    static boolean exportable(DesktopApplicationRepository.Entry entry) {
        return entry.shortcut.hasExecLaunch() && !entry.desktopFilePath.isBlank()
                && !TermuxApplicationRecords.prootPath(entry.desktopFilePath);
    }

    static LauncherTarget capture(Context context, DesktopApplicationRepository.Entry entry, String termuxPackage) {
        if (!exportable(entry))
            throw new IllegalArgumentException("A saved Linux application is required");
        var catalog = ApplicationCatalog.get(context).snapshot();
        String path = entry.desktopFilePath;
        String source = GuestSessionPreferences.guestPath(path) ? "guest"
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
            throw new IOException("The saved Linux application is no longer available");
        return shortcut;
    }

    interface Lookup {
        LauncherTarget target() throws Exception;
        default boolean accepts(DesktopApplicationShortcut shortcut) { return true; }
    }

    static void open(Context context, Lookup lookup, int displayId, String uniqueId,
            BooleanSupplier alive, Consumer<Throwable> complete) {
        IO.execute(() -> {
            try {
                var target = lookup.target();
                String output = uniqueId != null ? uniqueId : DesktopDisplayCatalog.require(displayId, null).uniqueId;
                var shortcut = resolve(context, target);
                if (!lookup.accepts(shortcut)) {
                    throw new IllegalStateException(context.getString(R.string.connection_app_changed));
                }
                MAIN.post(() -> {
                    if (!alive.getAsBoolean()) return;
                    try {
                        requireIdentity(context, target);
                        var placement = DesktopRuntimeBridge.resolveToolTarget("auto", displayId);
                        var request = DesktopLaunchRequest.from(shortcut, DesktopLaunchArguments.empty(), target.path());
                        ApplicationEntryLauncher.launch(context,
                                ApplicationEntryLauncher.present(request, placement, DesktopLaunchPresentation.automatic()),
                                placement, output, () -> {
                                    if (!alive.getAsBoolean()) return false;
                                    try { requireIdentity(context, target); return true; }
                                    catch (RuntimeException error) { complete.accept(error); return false; }
                                }, complete);
                    } catch (RuntimeException error) { complete.accept(error); }
                });
            } catch (Exception error) {
                MAIN.post(() -> { if (alive.getAsBoolean()) complete.accept(error); });
            }
        });
    }
}
