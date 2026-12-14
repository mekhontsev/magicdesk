package io.github.mekhontsev.magicdesk.guestapp;

import io.github.mekhontsev.magicdesk.documents.FolderMounts;
import io.github.mekhontsev.magicdesk.documents.LinuxDocumentsProvider;
import io.github.mekhontsev.magicdesk.documents.LinuxFileExecutor;
import io.github.mekhontsev.magicdesk.documents.LocalLinuxCommand;
import java.io.IOException;

public final class CapsuleDocumentsProvider extends LinuxDocumentsProvider {
    @Override protected LinuxFileExecutor executor(String scope) throws IOException {
        if (!FolderMounts.INDEPENDENT.equals(scope)) throw new IOException("Unknown Linux instance");
        var context = getContext();
        return LocalLinuxCommand.capsule(context).files(EnvironmentCommand.store(context.getDataDir()));
    }
}
