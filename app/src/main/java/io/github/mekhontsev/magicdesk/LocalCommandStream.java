package io.github.mekhontsev.magicdesk;

import android.content.Context;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** App-owned transport of the same native framed pipe relay used by Shell and Termux. */
final class LocalCommandStream implements CommandStream {
    private final CommandInputProcess child;
    private final java.io.OutputStream output;

    LocalCommandStream(Context context, boolean inheritCommandChannel) throws IOException {
        AutomationCommandRuntime.get(context).prepareLocal();
        var builder = ShellExecutionEnvironment.processBuilder(context, false,
                context.getApplicationInfo().nativeLibraryDir + "/libmagicdesk_pty_bridge.so",
                "--pipe-shell", AndroidShell.path(context)).redirectError(ProcessBuilder.Redirect.INHERIT);
        if (!inheritCommandChannel) builder.environment().remove(MagicDeskCli.ENDPOINT_ENV);
        child = CommandInputProcess.start(builder);
        output = child.writer();
    }

    @Override public InputStream inputStream() { return child.process().getInputStream(); }
    @Override public void writeLine(String line) throws IOException {
        output.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        output.flush();
    }
    @Override public void close() {
        // Relay EOF owns child-tree teardown, including descendants holding the output pipe.
        try { child.input().close(); } catch (IOException ignored) { }
        try { child.process().getInputStream().close(); } catch (IOException ignored) { }
    }
}
