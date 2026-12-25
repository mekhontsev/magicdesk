package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Map;
import java.util.zip.ZipFile;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class LauncherApkTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private Path template() { return Path.of(System.getProperty("magicdesk.launcherTemplate")); }

    private byte[] apk(String label) throws Exception {
        byte[] icon;
        try (var zip = new ZipFile(template().toFile())) {
            var image = zip.stream().filter(entry -> entry.getName().startsWith("res/") && entry.getName().endsWith(".png"))
                    .findFirst().orElseThrow();
            try (var input = zip.getInputStream(image)) { icon = input.readAllBytes(); }
        }
        try (var input = Files.newInputStream(template())) {
            return LauncherApk.assemble(input, "example.magicdesk", "example.magicdesk.launcher.e" + "a".repeat(32), label, icon);
        }
    }

    @Test public void independentAndroidVerifierAcceptsSignatureAndRejectsTampering() throws Exception {
        Path keys = temporary.getRoot().toPath().resolve("test.p12");
        String exe = System.getProperty("os.name").startsWith("Windows") ? ".exe" : "";
        run(true, Path.of(System.getProperty("java.home"), "bin", "keytool" + exe).toString(), "-genkeypair", "-keystore", keys.toString(),
                "-storetype", "PKCS12", "-storepass", "password", "-keypass", "password", "-alias", "test", "-keyalg", "RSA",
                "-keysize", "2048", "-dname", "CN=LauncherTest", "-validity", "1");
        var store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(keys)) { store.load(input, "password".toCharArray()); }
        byte[] signed = LauncherApk.sign(apk("GIMP \u4e2d\u6587 \ud83d\udd27"), (PrivateKey) store.getKey("test", "password".toCharArray()),
                (X509Certificate) store.getCertificate("test"));
        Path output = temporary.getRoot().toPath().resolve("launcher.apk");
        Files.write(output, signed);
        verify(true, output);
        // Modify an entry byte without touching ZIP layout, independently exercising the content digest.
        signed[150] ^= 1;
        Files.write(output, signed);
        verify(false, output);
    }

    @Test public void rebuiltTemplateKeepsDexAndAlignedResourcesWithoutDependencies() throws Exception {
        byte[] unsigned = apk("Very long \u0440\u0443\u0441\u0441\u043a\u043e\u0435 name");
        Path output = temporary.getRoot().toPath().resolve("unsigned.apk");
        Files.write(output, unsigned);
        try (var before = new ZipFile(template().toFile()); var after = new ZipFile(output.toFile())) {
            assertArrayEquals(before.getInputStream(before.getEntry("classes.dex")).readAllBytes(),
                    after.getInputStream(after.getEntry("classes.dex")).readAllBytes());
            assertEquals(java.util.zip.ZipEntry.STORED, after.getEntry("resources.arsc").getMethod());
        }
        assertAligned(unsigned);
    }

    private static void assertAligned(byte[] unsigned) {
        var in = ByteBuffer.wrap(unsigned).order(ByteOrder.LITTLE_ENDIAN);
        for (int at = 0; in.getInt(at) == 0x04034b50;) {
            int size = in.getInt(at + 18), name = Short.toUnsignedInt(in.getShort(at + 26));
            int extra = Short.toUnsignedInt(in.getShort(at + 28));
            int start = at + 30 + name + extra;
            String path = new String(unsigned, at + 30, name, java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(path, 0, start % (path.startsWith("lib/") ? 16384 : 4));
            at = start + size;
        }
    }

    @Test public void bothTemplatesStayAlignedAndReproducibleAcrossTimeZones() throws Exception {
        var previous = java.util.TimeZone.getDefault();
        var template = Path.of(System.getProperty("magicdesk.guestTemplate"));
        var root = temporary.getRoot().toPath();
        var library = Files.write(root.resolve("runtime.so"), new byte[]{42});
        var markers = LauncherManifest.capsule("example.linux.test", "Alpine", CapsuleType.LINUX);
        byte[] referenceShortcut = null, referenceCapsule = null;
        try {
            for (String id : java.util.List.of("America/Los_Angeles", "Asia/Bangkok", "UTC")) {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(id));
                byte[] shortcut = apk("Example");
                var file = root.resolve("capsule.apk");
                try (var input = Files.newInputStream(template)) {
                    LauncherApk.assemble(input, markers, new byte[]{1}, Map.of("libtest.so", library), new byte[0], file);
                }
                var capsule = Files.readAllBytes(file);
                assertAligned(shortcut);
                assertAligned(capsule);
                if (referenceShortcut != null) {
                    assertArrayEquals(id, referenceShortcut, shortcut);
                    assertArrayEquals(id, referenceCapsule, capsule);
                }
                referenceShortcut = shortcut;
                referenceCapsule = capsule;
            }
        } finally { java.util.TimeZone.setDefault(previous); }
    }

    @Test public void runtimePayloadIsAlignedAndStreamingSignatureCoversAllChunks() throws Exception {
        Path root=temporary.getRoot().toPath(), keys=root.resolve("runtime.p12");
        run(true,Path.of(System.getProperty("java.home"),"bin","keytool").toString(),"-genkeypair","-keystore",keys.toString(),
                "-storetype","PKCS12","-storepass","password","-keypass","password","-alias","test","-keyalg","RSA",
                "-keysize","2048","-dname","CN=RuntimeTest","-validity","1");
        var store=KeyStore.getInstance("PKCS12");
        try (var input=Files.newInputStream(keys)) { store.load(input,"password".toCharArray()); }
        Path template=Path.of(System.getProperty("magicdesk.guestTemplate")), library=root.resolve("runtime.so");
        byte[] payload=new byte[3*1024*1024+357]; new java.util.Random(7).nextBytes(payload); Files.write(library,payload);
        byte[] icon;
        try (var zip=new ZipFile(template.toFile())) {
            var entry=zip.stream().filter(item -> item.getName().endsWith(".png")).findFirst().orElseThrow();
            icon=zip.getInputStream(entry).readAllBytes();
        }
        Path unsigned=root.resolve("runtime-unsigned.apk"), signed=root.resolve("runtime.apk");
        var target = "example.linux.e"+"b".repeat(32);
        var markers = LauncherManifest.capsule(target, "Alpine", CapsuleType.LINUX);
        var original=CapsulePackage.create(CapsuleType.LINUX,"example","source-id","Alpine",icon);
        try (var input=Files.newInputStream(template)) {
            LauncherApk.assemble(input,markers,icon,Map.of("libtest.so",library),original.configuration(),unsigned);
        }
        try (var zip=new ZipFile(unsigned.toFile())) {
            assertArrayEquals(payload,zip.getInputStream(zip.getEntry("lib/arm64-v8a/libtest.so")).readAllBytes());
        }
        assertAligned(Files.readAllBytes(unsigned));
        var key=(PrivateKey)store.getKey("test","password".toCharArray());
        var cert=(X509Certificate)store.getCertificate("test");
        var limited=new GeneratedContentStore("apk-exports",dir -> 2L*1024*1024);
        var quota=assertThrows(java.io.IOException.class,() -> limited.publish(root.toFile(),output -> {
            try { LauncherApk.sign(unsigned,output,key,cert); }
            catch (java.security.GeneralSecurityException e) { throw new AssertionError(e); }
        },System.currentTimeMillis()));
        assertEquals("temporary export storage is full",quota.getMessage());
        try (var files=Files.list(limited.directory(root.toFile()).toPath())) { assertEquals(0,files.count()); }
        try (var output=Files.newOutputStream(signed)) { LauncherApk.sign(unsigned,output,key,cert); }
        verify(true,signed);
        var permissions=permissions(signed);
        assertTrue(permissions.remove("uses-permission: name='android.permission.INTERNET'"));
        assertTrue(permissions.remove("uses-permission: name='android.permission.ACCESS_LOCAL_NETWORK'"));
        var offline=root.resolve("offline.apk");
        try (var input=Files.newInputStream(template); var installed=new ZipFile(signed.toFile())) {
            var update=CapsulePackage.read(installed,CapsuleType.LINUX,"example","Alpine");
            var manifest=Files.readAllBytes(Path.of(System.getProperty("magicdesk.offlineManifest")));
            LauncherApk.assemble(input,markers,update.icon(),Map.of("libtest.so",library),update.configuration(),Map.of(),manifest,unsigned);
        }
        try (var output=Files.newOutputStream(offline)) { LauncherApk.sign(unsigned,output,key,cert); }
        verify(true,offline);
        assertEquals(permissions,permissions(offline));
        String aapt=Path.of(System.getProperty("magicdesk.apksigner")).resolveSibling("aapt2").toString();
        for (var apk : java.util.List.of(signed, offline)) {
            var xml = run(true,aapt,"dump","xmltree","--file","AndroidManifest.xml",apk.toString());
            assertTrue(xml.contains(target+".linux.documents"));
            assertFalse(xml.contains("guesttemplate.linux.documents"));
            assertTrue(xml.contains("guestapp.CapsuleShareActivity"));
            assertTrue(xml.contains("android.intent.action.SEND\""));
            assertTrue(xml.contains("android.intent.action.SEND_MULTIPLE"));
            try (var installed=new ZipFile(apk.toFile())) {
                var content=CapsulePackage.read(installed,CapsuleType.LINUX,"example","Alpine");
                assertArrayEquals(original.configuration(),content.configuration());
                assertArrayEquals(original.icon(),content.icon());
            }
        }
        var nativeInfo=CapsulePackage.create(CapsuleType.NATIVE,"example","id","Tools",icon);
        for (boolean online:new boolean[]{false,true}) {
            var apk=root.resolve("native-"+online+".apk");
            var overlay=Path.of(System.getProperty("magicdesk.offlineManifest")).resolveSibling(nativeInfo.manifest(online));
            var name="example.capsule.e"+"a".repeat(32);
            try (var input=Files.newInputStream(template)) {
                LauncherApk.assemble(input,LauncherManifest.capsule(name,"Tools",CapsuleType.NATIVE),icon,
                        Map.of("libtest.so",library),nativeInfo.configuration(),Map.of(),Files.readAllBytes(overlay),unsigned);
            }
            try (var output=Files.newOutputStream(apk)) { LauncherApk.sign(unsigned,output,key,cert); }
            verify(true,apk);
            var xml=run(true,aapt,"dump","xmltree","--file","AndroidManifest.xml",apk.toString());
            assertTrue(xml.contains(name));
            assertTrue(xml.contains("guestapp.EnvironmentActivity"));
            for (var absent:java.util.List.of("linux.documents","guestapp.CapsuleShareActivity",
                    "MANAGE_EXTERNAL_STORAGE","NetworkSettingsActivity","AndroidFoldersActivity","android.intent.action.SEND"))
                assertFalse(absent,xml.contains(absent));
            assertEquals(online,xml.contains("android.permission.INTERNET"));
            assertEquals(online,xml.contains("android.permission.ACCESS_LOCAL_NETWORK"));
            try (var installed=new ZipFile(apk.toFile())) {
                var read=CapsulePackage.read(installed,CapsuleType.NATIVE,"example","Tools");
                assertArrayEquals(nativeInfo.configuration(),read.configuration());
            }
        }
        try (var file=new java.io.RandomAccessFile(signed.toFile(),"rw")) {
            long at=2*1024*1024; file.seek(at); int value=file.read(); file.seek(at); file.write(value^1);
        }
        verify(false,signed);
    }

    @Test public void malformedOrUnexpectedTemplatesAreRejected() throws Exception {
        assertThrows(java.io.IOException.class, () -> LauncherManifest.replace(new byte[7], Map.of()));
        try (var zip = new ZipFile(template().toFile())) {
            byte[] manifest = zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readAllBytes();
            assertThrows(java.io.IOException.class, () -> LauncherManifest.replace(manifest, Map.of("missing", "value")));
            byte[] bad = manifest.clone(); bad[4] ^= 1;
            assertThrows(java.io.IOException.class, () -> LauncherManifest.replace(bad, Map.of()));
            assertThrows(java.io.IOException.class, () -> LauncherManifest.replace(manifest,
                    Map.of("MAGICDESK_LAUNCHER_LABEL", "bad\0label")));
        }
        assertThrows(java.io.IOException.class, () -> LauncherApk.assemble(new ByteArrayInputStream(new byte[0]), "a", "b", "c", new byte[0]));
    }

    @Test public void manifestBudgetIncludesUnchangedChunksAndFinalAlignment() throws Exception {
        try (var zip = new ZipFile(template().toFile());
             var input = zip.getInputStream(zip.getEntry("AndroidManifest.xml"))) {
            // Use the already UTF-16 template so input and output string widths match.
            byte[] xml = LauncherManifest.replace(input.readAllBytes(), Map.of("MAGICDESK_LAUNCHER_LABEL", "X"));
            int limit = 256 * 1024, tail = limit - xml.length;
            var padded = ByteBuffer.allocate(limit).order(ByteOrder.LITTLE_ENDIAN);
            padded.put(xml).putShort((short) 0x7f).putShort((short) 8).putInt(tail);
            padded.putInt(4, limit);
            assertArrayEquals(padded.array(), LauncherManifest.replace(padded.array(), Map.of()));
            assertThrows(java.io.IOException.class, () -> LauncherManifest.replace(padded.array(), Map.of("X", "XYZ")));
        }
    }

    private static void verify(boolean expected, Path apk) throws Exception {
        String signer = System.getProperty("magicdesk.apksigner");
        if (signer.endsWith(".bat")) run(expected, "cmd", "/c", signer, "verify", "--min-sdk-version", "34", apk.toString());
        else run(expected, signer, "verify", "--min-sdk-version", "34", apk.toString());
    }

    private static java.util.Set<String> permissions(Path apk) throws Exception {
        String aapt=Path.of(System.getProperty("magicdesk.apksigner")).resolveSibling("aapt2").toString();
        var lines=run(true,aapt,"dump","permissions",apk.toString()).lines().toList();
        return new java.util.HashSet<>(lines);
    }

    private static String run(boolean expected, String... command) throws Exception {
        var result = FixtureCommand.run(new ProcessBuilder(command).redirectErrorStream(true), 30_000);
        String output = new String(result.stdout, java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(output, expected, result.exitCode == 0);
        return output;
    }
}
