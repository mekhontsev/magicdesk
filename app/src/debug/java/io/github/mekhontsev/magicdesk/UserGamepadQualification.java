package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.ContextWrapper;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Looper;
import java.io.File;
import java.util.Arrays;

/** Standalone ART check: an app UID can connect without a shell service or physical input. */
public final class UserGamepadQualification {
    public static void main(String[] args) {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        new Thread(() -> {
            try {
                File root = new File(args[0]);
                Context context = new ContextWrapper(null) {
                    @Override public Context getApplicationContext() { return this; }
                    @Override public File getDataDir() { return root; }
                    @Override public String getSystemServiceName(Class<?> service) { return Context.INPUT_SERVICE; }
                    @Override public Object getSystemService(String name) { return null; }
                };
                var executor = new CommandExecution(context, DesktopExecBackend.APP);
                if (executor.uid < 10000) throw new AssertionError("Run as an Android application UID");
                try (var gamepads = LinuxGamepads.prepare(context, executor); var client = new LocalSocket()) {
                    var address = java.util.regex.Pattern.compile("magicdesk-[0-9a-f]{64}").matcher(gamepads.exports());
                    if (!address.find()) throw new AssertionError("Missing gamepad endpoint");
                    client.connect(new LocalSocketAddress(address.group(), LocalSocketAddress.Namespace.ABSTRACT));
                    client.setSoTimeout(5000);
                    var input = client.getInputStream();
                    if (!Arrays.equals(ByteStreams.readUpTo(input, GamepadWire.HEADER), GamepadWire.packet(GamepadWire.READY, 0, 0).array()))
                        throw new AssertionError("Expected the ready frame for an empty device set");
                    gamepads.close();
                    byte[] tail = ByteStreams.readUpTo(input, GamepadWire.HEADER + 1);
                    if (tail.length != 0 && !Arrays.equals(tail, GamepadWire.packet(GamepadWire.NEUTRAL, 0, 0).array()))
                        throw new AssertionError("Unexpected data after revocation");
                }
                System.out.println("PASS User gamepad admission, ready and revocation; UID=" + executor.uid);
                System.exit(0);
            } catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
        }, "GamepadQualification").start();
        Looper.loop();
    }
    private UserGamepadQualification() { }
}
