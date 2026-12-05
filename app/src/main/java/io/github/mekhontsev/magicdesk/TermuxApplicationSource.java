package io.github.mekhontsev.magicdesk;

import android.content.Context;
import java.util.List;
import java.util.concurrent.Executor;

/** Read-only, profile-local catalog through the selected Termux RUN_COMMAND endpoint. */
final class TermuxApplicationSource {
    static void load(Context context, TermuxIntegration.Endpoint endpoint,
            ApplicationCatalogSource.Completion<DesktopApplicationRepository.Entry> complete) {
        var main = context.getMainExecutor();
        TermuxIntegration.runBackgroundShellCommandForResult(context.getApplicationContext(), endpoint,
                TermuxApplicationCommand.create(), "MagicDesk application catalog", endpoint.homeDirectory, 15_000,
                (result, failure) -> {
                    if (failure != null || result == null || !result.success()) {
                        complete.complete(List.of(), failure != null ? ShellAccess.usefulMessage(failure)
                                : result == null ? "No Termux catalog result" : result.usefulMessage());
                        return;
                    }
                    // CPU-only decode must not queue behind a blocked guest catalog read.
                    decode(result.stdout, java.util.concurrent.ForkJoinPool.commonPool(), main, complete);
                });
    }

    static void decode(String output, Executor worker, Executor main,
            ApplicationCatalogSource.Completion<DesktopApplicationRepository.Entry> complete) {
        worker.execute(() -> {
            final List<DesktopApplicationRepository.Entry> entries;
            try { entries = TermuxApplicationRecords.parse(output); }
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
