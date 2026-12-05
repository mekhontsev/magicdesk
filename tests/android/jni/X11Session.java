package io.github.mekhontsev.magicdesk.x11;

/** Deliberately incomplete callback ABI for the native binding probe, not an app class. */
public final class X11Session {
    private native long nativeCreate(boolean softwareOnly);
    private void onNativeFrame(int output, int window, int w, int h, int available) {}

    public static void main(String[] args) {
        System.load(args[0]);
        try { new X11Session().nativeCreate(true); }
        catch (NoSuchMethodError expected) {
            if (expected.getMessage().contains("onNativeShell")) return;
            throw expected;
        }
        throw new AssertionError("accepted missing X11 callbacks");
    }
}
