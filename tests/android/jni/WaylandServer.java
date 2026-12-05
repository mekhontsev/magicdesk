package io.github.mekhontsev.magicdesk.wayland;

/** No window callback: initialization must fail before allocating the compositor. */
public final class WaylandServer {
    private native long nativeStart(int width, int height, double scale, boolean softwareOnly);

    public static void main(String[] args) {
        System.load(args[0]);
        try { new WaylandServer().nativeStart(128, 128, 1, true); }
        catch (NoSuchMethodError expected) {
            if (expected.getMessage().contains("onWindow")) return;
            throw expected;
        }
        throw new AssertionError("accepted missing Wayland callbacks");
    }
}
