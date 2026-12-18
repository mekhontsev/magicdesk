package io.github.mekhontsev.magicdesk;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import android.graphics.drawable.Drawable;
import android.view.Choreographer;
import java.util.function.Consumer;

/** A borrowed Android render target. Frames update uniforms from memory, never device services. */
@android.annotation.TargetApi(33)
final class ShaderWallpaperDrawable extends Drawable implements Choreographer.FrameCallback {
    private final RuntimeShader shader;
    private final Paint paint = new Paint();
    private final float[] time = new float[1];
    private final WallpaperFrameClock clock;
    private final Choreographer frames = Choreographer.getInstance();
    private final Consumer<Throwable> failure;
    private final int fallbackColor;
    private final ShaderSignalBindings signals;
    private boolean running, broken;

    ShaderWallpaperDrawable(RuntimeShader shader, int fps, int fallbackColor,
            ShaderSignalBindings signals, Consumer<Throwable> failure) {
        this.shader = shader; this.failure = failure;
        this.fallbackColor = fallbackColor;
        this.signals = signals;
        clock = new WallpaperFrameClock(fps);
        paint.setShader(shader);
    }
    void start() {
        if (running || broken) return;
        try {
            if (signals != null) signals.start();
            running = true; frames.postFrameCallback(this);
        } catch (RuntimeException error) { fail(error); }
    }
    void close() {
        running = false; frames.removeFrameCallback(this); setCallback(null);
        if (signals != null) signals.close();
    }

    @Override public void doFrame(long frameTimeNanos) {
        if (!running) return;
        try {
            if (clock.frame(frameTimeNanos)) {
                time[0] = clock.seconds();
                shader.setFloatUniform("md_time", time);
                if (signals != null) {
                    signals.update(frameTimeNanos);
                    for (int i = 0; i < signals.size(); i++) shader.setFloatUniform(signals.name(i), signals.value(i));
                }
                invalidateSelf();
            }
            frames.postFrameCallback(this);
        } catch (RuntimeException error) { fail(error); }
    }
    @Override public void draw(Canvas canvas) {
        if (broken || !canvas.isHardwareAccelerated()) { canvas.drawColor(fallbackColor); return; }
        try { canvas.drawRect(getBounds(), paint); }
        catch (RuntimeException error) { canvas.drawColor(fallbackColor); fail(error); }
    }
    private void fail(RuntimeException error) {
        if (broken) return;
        broken = true; close(); failure.accept(error);
    }
    @Override protected void onBoundsChange(Rect bounds) {
        if (broken || bounds.isEmpty()) return;
        try { shader.setFloatUniform("md_resolution", bounds.width(), bounds.height()); }
        catch (RuntimeException error) { fail(error); }
    }
    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter colorFilter) { paint.setColorFilter(colorFilter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
