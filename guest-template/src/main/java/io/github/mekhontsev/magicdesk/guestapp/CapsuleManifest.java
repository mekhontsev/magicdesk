package io.github.mekhontsev.magicdesk.guestapp;

import android.content.Context;
import io.github.mekhontsev.magicdesk.CapsuleType;
import io.github.mekhontsev.magicdesk.GuestNetworkProfile;
import io.github.mekhontsev.magicdesk.GuestSessionOptions;
import io.github.mekhontsev.magicdesk.StandaloneNetwork;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/** Portable intent only. Connections, published ports and device grants are never replayed. */
sealed interface CapsuleManifest {
    String FILE="capsule.json", APK="capsule.apk", NATIVE="native.tar.zst", LINUX="linux.tar.zst";
    int LIMIT=65536;

    String packageName();
    CapsuleType type();
    void apply(Context context) throws IOException;
    void write(JSONObject json) throws JSONException;

    record Native(String packageName,boolean full) implements CapsuleManifest {
        public CapsuleType type() { return CapsuleType.NATIVE; }
        public void apply(Context context) { (full ? CapsuleProfile.FULL : CapsuleProfile.NATIVE).saveNative(context); }
        public void write(JSONObject json) throws JSONException { json.put("full",full); }
    }

    record Linux(String packageName,CapsuleLaunch launch,GuestSessionOptions session,
            GuestNetworkProfile.Mode network) implements CapsuleManifest {
        public Linux {
            if (network==GuestNetworkProfile.Mode.ROUTED) throw new IllegalArgumentException("Invalid network");
        }
        public CapsuleType type() { return CapsuleType.LINUX; }
        public void apply(Context context) throws IOException {
            StandaloneNetwork.write(context,GuestNetworkProfile.forSettings(network,List.of()));
            EnvironmentCommand.settings(context).save(session);
            launch.save(context);
        }
        public void write(JSONObject json) throws JSONException {
            json.put("launch",new JSONObject().put("mode",launch.mode().name()).put("protocol",launch.protocol())
                    .put("command",launch.command()).put("user",session.user()).put("boot",session.boot())
                    .put("network",network.name()));
        }
    }

    static CapsuleManifest capture(Context context,CapsuleType type) {
        String name=context.getPackageName();
        return type==CapsuleType.NATIVE ? new Native(name,CapsuleProfile.read(context,type)==CapsuleProfile.FULL)
                : new Linux(name,CapsuleLaunch.read(context),EnvironmentCommand.settings(context).defaults(),
                        StandaloneNetwork.read(context).mode());
    }

    default byte[] encode() throws JSONException {
        var json=new JSONObject().put("format",1).put("package",packageName()).put("type",type().name());
        write(json);
        return json.toString().getBytes(StandardCharsets.UTF_8);
    }

    static CapsuleManifest parse(byte[] bytes,String expected,CapsuleType type) throws JSONException,IOException {
        if (bytes.length>LIMIT) throw new IOException("Oversized capsule manifest");
        var json=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
        if (!Integer.valueOf(1).equals(json.get("format")) || !expected.equals(json.get("package"))
                || !type.name().equals(json.get("type")))
            throw new IOException("Wrong capsule package, type or format");
        if (type==CapsuleType.NATIVE) return new Native(expected,flag(json,"full"));
        var data=json.getJSONObject("launch");
        return new Linux(expected,new CapsuleLaunch(CapsuleLaunch.Mode.valueOf(data.getString("mode")),
                data.getString("protocol"),data.getString("command")),
                new GuestSessionOptions(data.getString("user"),flag(data,"boot")),
                GuestNetworkProfile.Mode.valueOf(data.getString("network")));
    }

    private static boolean flag(JSONObject json,String name) throws JSONException,IOException {
        if (json.get(name) instanceof Boolean value) return value;
        throw new IOException("Missing capsule flag: "+name);
    }
}
