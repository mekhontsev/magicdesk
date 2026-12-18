package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

public class CapsulePackageTest {
    @Test public void runtimeUpdateNeedsOnlyInstalledMetadataAndRetainsIdentity() throws Exception {
        var path=Files.createTempFile("capsule",".apk");
        var content=CapsulePackage.create("host","source","Work",new byte[]{7,3});
        try {
            for (boolean duplicate : new boolean[]{false,true}) {
                try (var zip=new ZipOutputStream(Files.newOutputStream(path))) {
                    zip.putNextEntry(new ZipEntry("assets/environment.json")); zip.write(content.configuration());
                    zip.putNextEntry(new ZipEntry("res/a.png")); zip.write(content.icon());
                    if (duplicate) { zip.putNextEntry(new ZipEntry("res/b.png")); zip.write(content.icon()); }
                }
                try (var apk=new ZipFile(path.toFile())) {
                    if (duplicate) {
                        assertThrows(IOException.class,() -> CapsulePackage.read(apk,"host","Work"));
                        continue;
                    }
                    var installed=CapsulePackage.read(apk,"host","Work");
                    assertArrayEquals(content.configuration(),installed.configuration());
                    assertArrayEquals(content.icon(),installed.icon());
                    assertThrows(IOException.class,() -> CapsulePackage.read(apk,"another","Work"));
                    assertThrows(IOException.class,() -> CapsulePackage.read(apk,"host","Other"));
                }
            }
        } finally { Files.deleteIfExists(path); }
    }
}
