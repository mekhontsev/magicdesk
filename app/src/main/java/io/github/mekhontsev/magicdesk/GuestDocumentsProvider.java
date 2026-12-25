package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.documents.LinuxDocumentsProvider;
import io.github.mekhontsev.magicdesk.documents.LinuxFileExecutor;
import io.github.mekhontsev.magicdesk.documents.LocalLinuxCommand;
import java.io.IOException;
import java.nio.file.Path;
import java.util.stream.Collectors;

public final class GuestDocumentsProvider extends LinuxDocumentsProvider {
    @Override protected boolean available(String scope) {
        if (scope.startsWith("app:")) return scope.startsWith("app:" + android.os.Process.myUid() + ":");
        int uid = ShellAccess.currentSnapshot().readyUidOr(-1);
        return uid >= 0 && scope.startsWith("shell:" + uid + ":");
    }

    @Override protected LinuxFileExecutor executor(String scope) throws IOException {
        var context = getContext();
        var settings = new GuestLaunchSettings(context, scope);
        var execution = settings.execution;
        String libraries = context.getApplicationInfo().nativeLibraryDir;
        if (execution.backend == DesktopExecBackend.APP)
            return new LocalLinuxCommand(libraries, context.getDataDir(), Path.of(execution.temporaryDirectory()))
                    .files(settings.store);

        return new LinuxFileExecutor(execution.uid, settings.store.toString(), libraries, execution.endpointFactory(),
                (arguments, exited) -> {
                    String command = """
                            unset LD_PRELOAD LD_LIBRARY_PATH
                            md_guest="${MAGICDESK_GUEST_LIBRARIES:?Shroot is unavailable}"
                            md_root="${SHROOT_LIBRARY:?Missing Linux library}"
                            set -- documents
                            """ + GuestRuntimeCommand.PREPARE + "exec \"$md_guest/libshroot_cli.so\" "
                            + arguments.stream().map(ShellCommandLine::quote).collect(Collectors.joining(" "));
                    return execution.startTracked(command, execution.home, null, null,
                            (result, error) -> exited.run());
                });
    }
}
