package io.github.mekhontsev.magicdesk;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.function.Consumer;

/** Exports a PNG without transferring ownership of the source image. */
final class LauncherExportIcon {
    static final int SIZE = 192;

    static byte[] encode(Bitmap artwork, Consumer<Canvas> fallback) throws IOException {
        return encode(artwork, SIZE, fallback);
    }

    static byte[] encode(Bitmap artwork, int size, Consumer<Canvas> fallback) throws IOException {
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap);
            if (artwork == null) fallback.accept(canvas);
            else {
                float ratio = (float) size / Math.max(artwork.getWidth(), artwork.getHeight());
                float x = (size - artwork.getWidth() * ratio) / 2, y = (size - artwork.getHeight() * ratio) / 2;
                canvas.drawBitmap(artwork, null, new RectF(x, y, size - x, size - y), new Paint(Paint.FILTER_BITMAP_FLAG));
            }
            var output = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("Cannot encode launcher icon");
            return output.toByteArray();
        } finally { bitmap.recycle(); }
    }

    private LauncherExportIcon() { }
}
