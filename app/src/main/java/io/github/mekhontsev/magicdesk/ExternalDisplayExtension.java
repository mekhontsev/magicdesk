package io.github.mekhontsev.magicdesk;

import java.io.IOException;

/** Applies Android's shared mirror preference only for an explicit external Desktop start. */
final class ExternalDisplayExtension {
    interface MirrorMode {
        SystemSettingSwitch.Value read() throws IOException;
        void write(SystemSettingSwitch.Value value) throws IOException;
    }

    private ExternalDisplayExtension() { }

    static void extendIfMirroring(boolean externalOutput) throws IOException {
        extendIfMirroring(externalOutput, new MirrorMode() {
            @Override public SystemSettingSwitch.Value read() throws IOException {
                return ShellAccess.readSystemSwitch(SystemSettingSwitch.Key.MIRROR);
            }

            @Override public void write(SystemSettingSwitch.Value value) throws IOException {
                ShellAccess.writeSystemSwitch(SystemSettingSwitch.Key.MIRROR, value);
            }
        });
    }

    static void extendIfMirroring(boolean externalOutput, MirrorMode mode) throws IOException {
        if (!externalOutput) return;
        if (mode.read() == SystemSettingSwitch.Value.ON) {
            mode.write(SystemSettingSwitch.Value.OFF);
        }
    }
}
