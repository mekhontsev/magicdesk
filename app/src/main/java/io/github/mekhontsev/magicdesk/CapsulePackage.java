package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipFile;
import org.json.JSONException;
import org.json.JSONObject;

/** The signed configuration and icon survive updates independently of the source. */
record CapsulePackage(CapsuleType type, byte[] configuration, byte[] icon) {
    static CapsulePackage create(CapsuleType type, String host, String sourceId, String name, byte[] icon) throws JSONException {
        return new CapsulePackage(type,new JSONObject().put("format",1).put("type",type.name()).put("sourceId",sourceId).put("name",name)
                .put("hostPackage",host).toString().getBytes(StandardCharsets.UTF_8), icon);
    }

    static CapsulePackage read(ZipFile apk, CapsuleType type, String host, String name) throws IOException, JSONException {
        byte[] configuration = read(apk, LauncherApk.CONFIGURATION, LauncherApk.MAX_CONFIGURATION_BYTES);
        var config = new JSONObject(new String(configuration, StandardCharsets.UTF_8));
        if (CapsuleType.fromConfiguration(config) != type || !host.equals(config.getString("hostPackage"))
                || !name.equals(config.getString("name")) || config.getString("sourceId").isBlank())
            throw new IOException("Installed capsule identity changed");
        var icons = apk.stream().map(java.util.zip.ZipEntry::getName)
                .filter(LauncherApk::isIcon).limit(2).toList();
        if (icons.size()!=1) throw new IOException("Expected one capsule icon");
        return new CapsulePackage(type,configuration, read(apk, icons.get(0), LauncherApk.MAX_BYTES));
    }

    String manifest(boolean network) {
        if (type==CapsuleType.LINUX) return network ? null : "guest-offline-manifest.bin";
        return network ? "guest-host-manifest.bin" : "guest-host-offline-manifest.bin";
    }

    private static byte[] read(ZipFile apk, String name, int limit) throws IOException {
        var entry=apk.getEntry(name);
        if (entry==null || entry.getSize()<=0 || entry.getSize()>limit) throw new IOException("Invalid capsule asset: "+name);
        try (var input=apk.getInputStream(entry)) {
            byte[] data=ByteStreams.readUpTo(input,limit+1);
            if (data.length!=entry.getSize()) throw new IOException("Incomplete capsule asset: "+name);
            return data;
        }
    }
}
