package io.github.mekhontsev.magicdesk;

import android.content.Context;
import java.io.Closeable;
import java.io.IOException;

/** Optional launch capabilities; neither belongs to a display protocol or Desktop. */
final class LinuxLaunchServices implements Closeable {
    interface ServerStart { Closeable start(CommandExecution.Completion completion) throws IOException; }
    private final OperationResources leases;
    private final LinuxAudio audio;
    final LinuxGamepads gamepads;
    private final LinuxAutomationLaunch automation;
    private final VenusSession venus;
    private final boolean nativeEnvironment;

    private LinuxLaunchServices(OperationResources leases, LinuxAudio audio, LinuxGamepads gamepads,
            LinuxAutomationLaunch automation, boolean nativeEnvironment, VenusSession venus) {
        this.leases = leases;
        this.audio = audio;
        this.gamepads = gamepads;
        this.automation = automation;
        this.nativeEnvironment = nativeEnvironment;
        this.venus = venus;
    }

    static LinuxLaunchServices prepare(Context context, CommandExecution commands, String graphicsId, String environment,
            GraphicalProtocol routedProtocol) throws IOException {
        var leases = new OperationResources();
        try {
            var audioSlot = leases.reserve();
            LinuxAudio audio = LinuxAudio.prepare(context, commands);
            audioSlot.attach(audio);
            LinuxGamepads gamepads = null;
            try { leases.reserve().attach(gamepads = LinuxGamepads.prepare(context, commands)); }
            catch (IOException error) {
                CompatibilityDiagnostics.record("LINUX-GAMEPAD-001", "Linux gamepad input is unavailable",
                        ShellAccess.usefulMessage(error), error);
            }
            LinuxAutomationLaunch automation = null;
            try { leases.reserve().attach(automation = new LinuxAutomationLaunch(context, commands, graphicsId, environment)); }
            catch (IOException error) {
                CompatibilityDiagnostics.record("LINUX-AUTOMATION-001", "Linux automation is unavailable",
                        ShellAccess.usefulMessage(error), error);
            }
            VenusSession venus = null;
            if (routedProtocol == GraphicalProtocol.X11 && GraphicalPreferences.venus(context)) {
                var slot = leases.reserve();
                venus = VenusSession.start(context, commands);
                slot.attach(venus);
            }
            return new LinuxLaunchServices(leases, audio, gamepads, automation, environment.isEmpty(), venus);
        } catch (IOException | RuntimeException | Error failure) {
            ResourceCleanup.all(java.util.List.of(leases), OperationResources::close, failure);
            throw failure;
        }
    }

    Closeable start(ServerStart launch, CommandExecution.Completion completion) throws IOException {
        var server = leases.reserve();
        try {
            server.attach(launch.start((code, output, error) -> {
                if (error != null) ResourceCleanup.all(java.util.List.of(leases), OperationResources::close, error);
                else try { close(); }
                catch (RuntimeException cleanup) { completion.complete(-1, output, cleanup); return; }
                completion.complete(code, output, error);
            }));
            return this;
        } catch (IOException | RuntimeException | Error failure) {
            ResourceCleanup.all(java.util.List.of(leases), OperationResources::close, failure);
            throw failure;
        }
    }

    String exports() { return audio.exports() + (gamepads == null ? "" : gamepads.exports())
            + (automation == null ? "" : automation.exports()) + (venus == null ? "" : venus.exports()); }

    CommandExecution.Completion observe(CommandExecution.Completion done) {
        return venus == null ? done : venus.observe(done);
    }

    String command(String command, String shell) {
        if (!nativeEnvironment || automation == null) return command;
        return LinuxAutomationEnvironment.command(command, shell);
    }

    @Override public void close() {
        leases.close();
    }
}
