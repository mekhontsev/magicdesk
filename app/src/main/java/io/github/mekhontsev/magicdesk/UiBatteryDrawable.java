package io.github.mekhontsev.magicdesk;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.text.style.ReplacementSpan;

/** Battery level artwork; its host retains battery observation and semantic tint. */
final class UiBatteryDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private ColorStateList tint = ColorStateList.valueOf(0xff808080);
    private int percent = -1, alpha = 255;
    void setPercent(int value) { if (percent != value) { percent = value; invalidateSelf(); } }
    @Override public void draw(Canvas canvas) { draw(canvas, tint.getColorForState(getState(), tint.getDefaultColor())); }
    private void draw(Canvas canvas, int color) {
        var b = getBounds();
        if (b.isEmpty()) return;
        int save = canvas.save();
        canvas.translate(b.left, b.top); canvas.scale(b.width() / 28f, b.height() / 16f);
        paint.setColor(color);
        paint.setAlpha(Math.round((paint.getColor() >>> 24) * alpha / 255f));
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.5f);
        canvas.drawRoundRect(1, 1, 24, 15, 2, 2, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawRect(25, 5, 27, 11, paint);
        if (percent > 0) canvas.drawRect(3, 3, 3 + 19 * Math.min(100, percent) / 100f, 13, paint);
        if (percent < 0) canvas.drawRect(10, 7, 15, 9, paint);
        canvas.restoreToCount(save);
    }
    @Override public void setTintList(ColorStateList colors) { tint = colors == null ? ColorStateList.valueOf(0xff808080) : colors; invalidateSelf(); }
    @Override public boolean isStateful() { return tint.isStateful(); }
    @Override protected boolean onStateChange(int[] state) { invalidateSelf(); return true; }
    @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    /**
     * Places the artwork in a line of text, so a centered TextView centers it with any
     * percentage that follows. It takes the text's color, including hover and pressed states.
     */
    ReplacementSpan inline(int width, int height, int gap) {
        return new ReplacementSpan() {
            @Override public int getSize(Paint text, CharSequence content, int start, int end, Paint.FontMetricsInt metrics) {
                if (metrics != null) {
                    text.getFontMetricsInt(metrics);
                    int extra = extraLineHeight(metrics.ascent, metrics.descent, height);
                    metrics.ascent -= extra / 2; metrics.top = Math.min(metrics.top, metrics.ascent);
                    metrics.descent += extra - extra / 2; metrics.bottom = Math.max(metrics.bottom, metrics.descent);
                }
                return width + gap;
            }
            @Override public void draw(Canvas canvas, CharSequence content, int start, int end, float x,
                                       int top, int baseline, int bottom, Paint text) {
                Paint.FontMetricsInt metrics = text.getFontMetricsInt();
                int left = Math.round(x), glyphTop = centeredTop(baseline, metrics.ascent, metrics.descent, height);
                setBounds(left, glyphTop, left + width, glyphTop + height);
                UiBatteryDrawable.this.draw(canvas, text.getColor());
            }
        };
    }

    /** Top of artwork centered on the ascent-to-descent span of a text line. */
    static int centeredTop(int baseline, int ascent, int descent, int height) {
        return baseline + (ascent + descent) / 2 - height / 2;
    }

    /** Height a line grows, evenly around its center, to fit taller artwork. */
    static int extraLineHeight(int ascent, int descent, int height) {
        return Math.max(0, height - (descent - ascent));
    }
}
