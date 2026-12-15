package io.github.mekhontsev.magicdesk;

import android.view.Surface;
import io.github.mekhontsev.magicdesk.hosted.HostedTextState;
import io.github.mekhontsev.magicdesk.hosted.HostedTouchPhase;
import io.github.mekhontsev.magicdesk.wayland.WaylandSession;

/** Android gestures enter a Wayland seat through normalized output coordinates. */
final class WaylandSurfaceOutput implements HostedShellOutput {
    private final WaylandSession.Output output;
    private final boolean directTouch;
    private int surfaceWidth, surfaceHeight;
    private float appliedScale;
    float scale = 1;
    WaylandSurfaceOutput(WaylandSession.Output output, boolean directTouch) {
        this.output = output;
        this.directTouch = directTouch;
    }
    @Override public void setSurface(Surface surface, int width, int height) {
        surfaceWidth = width;
        surfaceHeight = height;
        appliedScale = scale;
        output.setSurface(surface, width, height, scale);
    }

    // SurfaceView may deliver surfaceChanged before or after its parent's layout callback.
    // Only send a standalone scale change if the existing surface still fits this layout.
    void laidOut(int width, int height) {
        if (scale == appliedScale || width != surfaceWidth || height != surfaceHeight || width == 0 || height == 0) return;
        appliedScale = scale;
        output.scale(scale);
    }
    @Override public java.util.concurrent.CompletableFuture<Void> present(Surface surface, ShellBounds viewport) {
        return output.setSurface(surface, new io.github.mekhontsev.magicdesk.wayland.WaylandViewport(
                viewport.left(), viewport.top(), viewport.width(), viewport.height()));
    }
    @Override public void focus() { output.focus(true); }
    @Override public void blur() { output.focus(false); }
    @Override public void pointer(float x, float y) { output.pointer(x, y); }
    @Override public boolean supportsTouch() { return directTouch; }
    @Override public void touch(int contact, HostedTouchPhase phase, float x, float y, float pressure) {
        output.touch(contact, phase, x, y);
    }
    @Override public void touchFrame() { output.touchFrame(); }
    @Override public void cancelContacts() { output.cancelTouch(); }
    @Override public void captureListener(java.util.function.LongConsumer listener) { output.captureListener(listener); }
    @Override public void pointerCapture(long serial, boolean captured) { output.pointerCapture(serial, captured); }
    @Override public void relative(long serial, float dx, float dy) { output.relative(serial, dx, dy); }
    @Override public void button(float x, float y, Button button, boolean down) {
        output.button(x, y, switch (button) {
            case PRIMARY -> 0;
            case MIDDLE -> 1;
            case SECONDARY -> 2;
            case BACK -> 3;
            case FORWARD -> 4;
        }, down);
    }
    @Override public void scroll(float x, float y, float horizontal, float vertical) {
        // Android axes point right/up; Wayland axes point right/down.
        output.scroll(x, y, horizontal * 15, -vertical * 15);
    }
    @Override public void key(int androidKey, int scanCode, boolean down) { output.key(androidKey, scanCode, down); }
    @Override public boolean supportsText() { return output.supportsText(); }
    @Override public HostedTextState textState() { return output.textState(); }
    @Override public boolean deleteText(HostedTextState snapshot, int before, int after, boolean codePoints, String preedit, int cursor) {
        return output.deleteText(snapshot, before, after, codePoints, preedit, cursor);
    }
    @Override public boolean replaceText(HostedTextState snapshot, int before, int after, String text) {
        return output.replaceText(snapshot, before, after, text);
    }
    @Override public void text(HostedTextState editor, String text) { output.text(editor, text, false, text.length()); }
    @Override public boolean preedit(HostedTextState editor, String text, int cursor) {
        if (editor == null) return false;
        output.text(editor, text, true, cursor);
        return true;
    }
    @Override public void close() { output.close(); }
}
