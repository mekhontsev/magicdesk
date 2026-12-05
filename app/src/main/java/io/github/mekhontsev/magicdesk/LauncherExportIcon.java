package io.github.mekhontsev.magicdesk;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.function.Consumer;

/** Encodes a private APK resource; the source image remains owned by its cache. */
final class LauncherExportIcon {
    static final int SIZE = 192;

    static byte[] encode(Bitmap artwork, Consumer<Canvas> fallback) throws IOException {
        Bitmap bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap);
            if (artwork == null) fallback.accept(canvas);
            else {
                float ratio = (float) SIZE / Math.max(artwork.getWidth(), artwork.getHeight());
                float x = (SIZE - artwork.getWidth() * ratio) / 2, y = (SIZE - artwork.getHeight() * ratio) / 2;
                canvas.drawBitmap(artwork, null, new RectF(x, y, SIZE - x, SIZE - y), new Paint(Paint.FILTER_BITMAP_FLAG));
            }
            var output = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("Cannot encode launcher icon");
            return output.toByteArray();
        } finally { bitmap.recycle(); }
    }

    private LauncherExportIcon() { }
}
