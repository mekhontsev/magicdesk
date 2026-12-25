package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.junit.Test;

public class GuestActivityStreamTest {
    @Test public void arbitraryChunksAndBackpressureKeepTheBaselineAndBurst() throws Exception {
        var queued = new ArrayList<Runnable>();
        var output = new ArrayList<String>();
        var stream = new GuestActivityStream(queued::add, output::add);
        byte[] data = ".{\"v\":1}\n{\"v\":2}\n{\"v\":3}\n".getBytes(StandardCharsets.US_ASCII);
        for (int i=1; i<data.length-1; ++i) stream.write(data,i,1);
        assertEquals(1, queued.size());
        queued.remove(0).run();
        assertEquals("{\"v\":1}\n{\"v\":2}", output.get(0));
        stream.write(data,data.length-1,1);
        queued.remove(0).run();
        assertEquals("{\"v\":3}", output.get(1));
    }

    private static void frame(GuestActivityStream stream, int count) throws IOException {
        byte[] data = ("{\"trace\":" + count + "}\n").getBytes(StandardCharsets.US_ASCII);
        stream.write(data, 0, data.length);
    }

    @Test public void switchingToTheConsoleRetainsABurstUntilTheViewerReturns() throws Exception {
        var queued = new ArrayList<Runnable>();
        var output = new ArrayList<String>();
        var stream = new GuestActivityStream(queued::add, output::add);
        frame(stream, 0);
        stream.setVisible(false);
        queued.remove(0).run();
        frame(stream, 19);
        frame(stream, 19);
        stream.finish(() -> output.add("end"));
        assertTrue(queued.isEmpty());
        assertTrue(output.isEmpty());
        stream.setVisible(true);
        assertEquals(java.util.List.of("{\"trace\":0}\n{\"trace\":19}\n{\"trace\":19}", "end"), output);
        stream.setVisible(false);
        stream.setVisible(true);
        assertEquals(2, output.size());
    }

    @Test public void longAbsencePreservesTheBaselineAndOnlyRecentHistory() throws Exception {
        var output = new ArrayList<String>();
        var stream = new GuestActivityStream(Runnable::run, output::add);
        stream.setVisible(false);
        for (int i = 0; i <= 1000; ++i) frame(stream, i);
        stream.setVisible(true);
        String[] lines = output.get(0).split("\n");
        assertEquals(202, lines.length);
        assertEquals("{\"trace\":0}", lines[0]);
        assertEquals("{\"trace\":800}", lines[1]);
        assertEquals("{\"trace\":1000}", lines[201]);
        frame(stream, 1001);
        assertEquals("{\"trace\":1001}", output.get(1));
    }

    @Test public void rejectNoiseAndUnboundedRecords() {
        var stream = new GuestActivityStream(Runnable::run, frame -> fail(frame));
        assertThrows(IOException.class, () -> stream.write("log\n".getBytes(StandardCharsets.US_ASCII),0,4));
        byte[] bad = new byte[513];
        java.util.Arrays.fill(bad,(byte)'x');
        assertThrows(IOException.class, () -> stream.write(bad,0,bad.length));
    }

    @Test public void viewerRequiresALaunchNotAnIndependentShortcutOrPrivilegedService() {
        var entry = BuiltInDesktopAppCatalog.findComponent(GuestActivityViewer.class.getName());
        assertFalse(BuiltInDesktopAppCatalog.searchEntries().contains(entry));
        assertFalse(BuiltInDesktopAppCatalog.launcherEntries().contains(entry));
        assertFalse(entry.pinnable);
        assertTrue(entry.multipleWindows);
        assertEquals(RuntimeCapabilities.Service.BUILTIN_UI, BuiltInDesktopAppCatalog.requiredService(entry.launchTarget));
    }
}
