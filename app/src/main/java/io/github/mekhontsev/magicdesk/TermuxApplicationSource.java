package io.github.mekhontsev.magicdesk;

import android.content.Context;
import java.util.List;
import java.util.concurrent.Executor;

/** Read-only, profile-local catalog through the selected Termux RUN_COMMAND endpoint. */
final class TermuxApplicationSource {
    static TermuxCommandResultReceiver.Registration distributions(Context context, TermuxIntegration.Endpoint endpoint,
            java.util.function.BiConsumer<List<String>, String> complete) {
        return TermuxIntegration.runBackgroundShellCommandForResult(context.getApplicationContext(), endpoint,
                "command -v proot-distro >/dev/null || exit 0; exec proot-distro list --quiet",
                "MagicDesk PRoot environments", endpoint.homeDirectory, 15_000,
                (result, failure) -> {
                    if (failure != null || result == null || !result.success()) {
                        complete.accept(List.of(), failure != null ? ShellAccess.usefulMessage(failure)
                                : result == null ? "No proot-distro result" : result.usefulMessage());
                        return;
                    }
                    List<String> names;
                    try { names = LinuxLaunchRecipe.parseInstalledProot(result.stdout); }
                    catch (IllegalArgumentException error) {
                        complete.accept(List.of(), ShellAccess.usefulMessage(error));
                        return;
                    }
                    complete.accept(names, "");
                });
    }

    static void load(Context context, TermuxIntegration.Endpoint endpoint,
            ApplicationCatalogSource.Completion<DesktopApplicationRepository.Entry> complete) {
        load(context, endpoint, null, complete);
    }

    static void load(Context context, TermuxIntegration.Endpoint endpoint, LinuxLaunchRecipe.Environment proot,
            ApplicationCatalogSource.Completion<DesktopApplicationRepository.Entry> complete) {
        var main = context.getMainExecutor();
        String command = proot == null ? TermuxApplicationCommand.create() : TermuxApplicationCommand.proot(proot);
        TermuxIntegration.runBackgroundShellCommandForResult(context.getApplicationContext(), endpoint,
                command, "MagicDesk application catalog", endpoint.homeDirectory, 15_000,
                (result, failure) -> {
                    if (failure != null || result == null || !result.success()) {
                        complete.complete(List.of(), failure != null ? ShellAccess.usefulMessage(failure)
                                : result == null ? "No Termux catalog result" : result.usefulMessage());
                        return;
                    }
                    // CPU-only decode must not queue behind a blocked guest catalog read.
                    decode(result.stdout, proot, java.util.concurrent.ForkJoinPool.commonPool(), main, complete);
                });
    }

    static void decode(String output, LinuxLaunchRecipe.Environment proot, Executor worker, Executor main,
            ApplicationCatalogSource.Completion<DesktopApplicationRepository.Entry> complete) {
        worker.execute(() -> {
            final List<DesktopApplicationRepository.Entry> entries;
            try { entries = TermuxApplicationRecords.parse(output, proot); }
            catch (RuntimeException invalid) {
                String error = ShellAccess.usefulMessage(invalid);
                main.execute(() -> complete.complete(List.of(), error));
                return;
            }
            main.execute(() -> complete.complete(entries, ""));
        });
    }
    private TermuxApplicationSource() { }
}
