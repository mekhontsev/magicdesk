package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

public class CapsulePackageTest {
    @Test public void originalCapsulesRemainLinux() throws Exception {
        assertEquals(CapsuleType.LINUX,CapsuleType.fromConfiguration(new org.json.JSONObject().put("format",1)));
    }

    @Test public void librariesFollowTypeNotNetworkGrants() {
        var dir=java.nio.file.Path.of("lib");
        var linux=GuestApplicationExports.libraries(CapsuleType.LINUX,dir).keySet();
        var host=GuestApplicationExports.libraries(CapsuleType.NATIVE,dir).keySet();
        for (var files:java.util.List.of(linux,host)) {
            assertTrue(files.containsAll(GuestRuntimeArtifacts.HOST));
            assertFalse(files.contains("libmagicdesk_command_client.so"));
        }
        for (String file:java.util.List.of("libmagicdesk_curl.so","libmagicdesk_ssh.so")) {
            assertTrue(host.contains(file));
            assertFalse(linux.contains(file));
        }
        assertTrue(linux.containsAll(GuestRuntimeArtifacts.LINUX));
        assertTrue(java.util.Collections.disjoint(host,GuestRuntimeArtifacts.LINUX));
        assertFalse(host.contains("libmagicdesk_guest_files.so"));
        assertTrue(linux.contains("libmagicdesk_video.so"));
        assertFalse(host.contains("libmagicdesk_video.so"));
    }

    @Test public void runtimeUpdateNeedsOnlyInstalledMetadataAndRetainsIdentity() throws Exception {
        var path=Files.createTempFile("capsule",".apk");
        var content=CapsulePackage.create(CapsuleType.LINUX,"host","source","Work",new byte[]{7,3});
        try {
            for (boolean duplicate : new boolean[]{false,true}) {
                try (var zip=new ZipOutputStream(Files.newOutputStream(path))) {
                    zip.putNextEntry(new ZipEntry("assets/environment.json")); zip.write(content.configuration());
                    zip.putNextEntry(new ZipEntry("res/a.png")); zip.write(content.icon());
                    if (duplicate) { zip.putNextEntry(new ZipEntry("res/b.png")); zip.write(content.icon()); }
                }
                try (var apk=new ZipFile(path.toFile())) {
                    if (duplicate) {
                        assertThrows(IOException.class,() -> CapsulePackage.read(apk,CapsuleType.LINUX,"host","Work"));
                        continue;
                    }
                    assertThrows(IOException.class,() -> CapsulePackage.read(apk,CapsuleType.NATIVE,"host","Work"));
                    var installed=CapsulePackage.read(apk,CapsuleType.LINUX,"host","Work");
                    assertArrayEquals(content.configuration(),installed.configuration());
                    assertArrayEquals(content.icon(),installed.icon());
                    assertThrows(IOException.class,() -> CapsulePackage.read(apk,CapsuleType.LINUX,"another","Work"));
                    assertThrows(IOException.class,() -> CapsulePackage.read(apk,CapsuleType.LINUX,"host","Other"));
                }
            }
        } finally { Files.deleteIfExists(path); }
    }
}
