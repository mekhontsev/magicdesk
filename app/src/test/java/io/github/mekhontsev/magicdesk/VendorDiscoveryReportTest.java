package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class VendorDiscoveryReportTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void savedAndPreviouslyOversizedReportsRetainTheTruncationMarker() throws Exception {
        String marker = "\n[report truncated]\n";
        String prefix = "\u20ac".repeat(60_000 - marker.length() - 1);
        String oversized = prefix + "\ud83d\ude00" + "a".repeat(100);
        var dir = temp.getRoot();
        var output = new StringBuilder();
        VendorDiscoveryReport.save(dir, oversized);
        VendorDiscoveryReport.appendSaved(output, dir);
        assertEquals(prefix + marker, output.toString());
        var file = dir.toPath().resolve("vendor-discovery.txt");
        assertEquals(output.toString(), Files.readString(file));
        Files.writeString(file, oversized);
        output.setLength(0);
        VendorDiscoveryReport.appendSaved(output, dir);
        assertEquals(prefix + marker, output.toString());
        String exact = "x".repeat(59_999) + "\n";
        VendorDiscoveryReport.save(dir, exact);
        assertEquals(exact, Files.readString(file));
    }
}
