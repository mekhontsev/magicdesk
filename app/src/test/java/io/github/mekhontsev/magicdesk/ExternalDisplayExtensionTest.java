package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;

import java.io.IOException;
import org.junit.Test;

public final class ExternalDisplayExtensionTest {
    private static final class Mode implements ExternalDisplayExtension.MirrorMode {
        SystemSettingSwitch.Value value;
        int reads;
        int writes;

        Mode(SystemSettingSwitch.Value value) { this.value = value; }

        @Override public SystemSettingSwitch.Value read() {
            reads++;
            return value;
        }

        @Override public void write(SystemSettingSwitch.Value next) {
            writes++;
            value = next;
        }
    }

    @Test public void explicitExternalStartDisablesSharedMirroringOnce() throws IOException {
        var mode = new Mode(SystemSettingSwitch.Value.ON);

        ExternalDisplayExtension.extendIfMirroring(true, mode);
        ExternalDisplayExtension.extendIfMirroring(true, mode);

        assertEquals(2, mode.reads);
        assertEquals(1, mode.writes);
        assertEquals(SystemSettingSwitch.Value.OFF, mode.value);
    }

    @Test public void nonExternalStartAndAlreadyExtendedModeDoNotWrite() throws IOException {
        var mirrored = new Mode(SystemSettingSwitch.Value.ON);
        ExternalDisplayExtension.extendIfMirroring(false, mirrored);
        assertEquals(0, mirrored.reads);
        assertEquals(0, mirrored.writes);

        var extended = new Mode(SystemSettingSwitch.Value.OFF);
        ExternalDisplayExtension.extendIfMirroring(true, extended);
        assertEquals(1, extended.reads);
        assertEquals(0, extended.writes);

        var absent = new Mode(SystemSettingSwitch.Value.ABSENT);
        ExternalDisplayExtension.extendIfMirroring(true, absent);
        assertEquals(1, absent.reads);
        assertEquals(0, absent.writes);
    }

    @Test public void failedReadOrWriteIsNotSilentlyIgnoredOrReplayed() {
        var readFailure = new IOException("read failed");
        ExternalDisplayExtension.MirrorMode unreadable = new ExternalDisplayExtension.MirrorMode() {
            @Override public SystemSettingSwitch.Value read() throws IOException { throw readFailure; }
            @Override public void write(SystemSettingSwitch.Value value) { fail("write after failed read"); }
        };
        assertSame(readFailure, assertThrows(IOException.class,
                () -> ExternalDisplayExtension.extendIfMirroring(true, unreadable)));

        var writeFailure = new IOException("write failed");
        int[] writes = {0};
        ExternalDisplayExtension.MirrorMode unwritable = new ExternalDisplayExtension.MirrorMode() {
            @Override public SystemSettingSwitch.Value read() { return SystemSettingSwitch.Value.ON; }
            @Override public void write(SystemSettingSwitch.Value value) throws IOException {
                writes[0]++;
                throw writeFailure;
            }
        };
        assertSame(writeFailure, assertThrows(IOException.class,
                () -> ExternalDisplayExtension.extendIfMirroring(true, unwritable)));
        assertEquals(1, writes[0]);
    }
}
