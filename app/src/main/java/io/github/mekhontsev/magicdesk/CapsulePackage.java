package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipFile;
import org.json.JSONException;
import org.json.JSONObject;

/** The two pieces of the APK owned by the distribution rather than the runtime template. */
record CapsulePackage(byte[] configuration, byte[] icon) {
    static CapsulePackage create(String host, String sourceId, String name, byte[] icon) throws JSONException {
        return new CapsulePackage(new JSONObject().put("format",1).put("sourceId",sourceId).put("name",name)
                .put("hostPackage",host).toString().getBytes(StandardCharsets.UTF_8), icon);
    }

    static CapsulePackage read(ZipFile apk, String host, String name) throws IOException, JSONException {
        byte[] configuration = read(apk, LauncherApk.CONFIGURATION, LauncherApk.MAX_CONFIGURATION_BYTES);
        var config = new JSONObject(new String(configuration, StandardCharsets.UTF_8));
        if (config.getInt("format") != 1 || !host.equals(config.getString("hostPackage"))
                || !name.equals(config.getString("name")) || config.getString("sourceId").isBlank())
            throw new IOException("Installed capsule identity changed");
        var icons = apk.stream().map(java.util.zip.ZipEntry::getName)
                .filter(LauncherApk::isIcon).limit(2).toList();
        if (icons.size()!=1) throw new IOException("Expected one capsule icon");
        return new CapsulePackage(configuration, read(apk, icons.get(0), LauncherApk.MAX_BYTES));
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
