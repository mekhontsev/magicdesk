package com.termux.terminal;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

import java.util.IdentityHashMap;
import java.util.List;
import java.io.IOException;
import java.io.OutputStream;

/** Android codecs retain a single Bitmap per raster, shared by all attached terminal views. */
public final class AndroidTerminalImages {
    private final IdentityHashMap<TerminalImage, Bitmap> bitmaps = new IdentityHashMap<>();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect source = new Rect();
    private final RectF destination = new RectF();

    public static final TerminalImage.Factory FACTORY = new TerminalImage.Factory() {
        @Override public TerminalImage fromArgb(int width, int height, int[] pixels) {
            TerminalImage.checkSize(width, height);
            return new BitmapImage(Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888));
        }
        @Override public TerminalImage fromPng(byte[] data) { return decodePng(data); }
    };

    private static final class BitmapImage extends TerminalImage {
        final Bitmap bitmap;
        BitmapImage(Bitmap bitmap) { super(bitmap.getWidth(), bitmap.getHeight()); this.bitmap = bitmap; }
        @Override public int pixelAt(int x, int y) { return bitmap.getPixel(x, y); }
    }

    private static TerminalImage decodePng(byte[] data) {
        byte[] signature = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
        if (data.length < signature.length) throw new IllegalArgumentException("EINVAL: PNG signature");
        for (int i = 0; i < signature.length; i++) if (data[i] != signature[i])
            throw new IllegalArgumentException("EINVAL: PNG signature");
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, options);
        TerminalImage.checkSize(options.outWidth, options.outHeight);
        options.inJustDecodeBounds = false;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        options.inScaled = false;
        Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (bitmap == null) throw new IllegalArgumentException("EINVAL: PNG data");
        return new BitmapImage(bitmap);
    }

    /** Exports the original raster, not the scaled or clipped terminal placement. */
    public static void writePng(TerminalImage image, OutputStream output) throws IOException {
        Bitmap bitmap = image instanceof BitmapImage nativeImage ? nativeImage.bitmap : copyBitmap(image);
        try {
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("PNG encoding failed");
        } finally {
            if (!(image instanceof BitmapImage)) bitmap.recycle();
        }
    }

    private static Bitmap copyBitmap(TerminalImage image) {
        Bitmap bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888);
        try {
            int[] row = new int[image.width];
            for (int y = 0; y < image.height; y++) {
                for (int x = 0; x < image.width; x++) row[x] = image.pixelAt(x, y);
                bitmap.setPixels(row, 0, image.width, 0, y, image.width, 1);
            }
            return bitmap;
        } catch (RuntimeException | Error failure) {
            bitmap.recycle();
            throw failure;
        }
    }

    private Bitmap bitmap(TerminalImage image) {
        if (image instanceof BitmapImage nativeImage) return nativeImage.bitmap;
        return bitmaps.computeIfAbsent(image, AndroidTerminalImages::copyBitmap);
    }

    void retain(List<TerminalFrame.ImagePlacement> placements) {
        if (bitmaps.isEmpty()) return;
        bitmaps.keySet().removeIf(image -> placements.stream().noneMatch(p -> p.image == image));
        // Dropped bitmaps are left to Android, which may still reference them in a hardware display list.
    }

    void draw(Canvas canvas, List<TerminalFrame.ImagePlacement> placements, int layer,
            int topRow, float cellWidth, float cellHeight) {
        for (TerminalFrame.ImagePlacement p : placements) {
            if (p.virtual) continue;
            int imageLayer = p.z < -1073741824 ? 0 : p.z < 0 ? 1 : 2;
            if (imageLayer != layer) continue;
            Bitmap bitmap = bitmap(p.image);
            source.set(p.sourceX, p.sourceY, p.sourceX + p.sourceWidth, p.sourceY + p.sourceHeight);
            destination.set(p.column * cellWidth, (p.row - topRow) * cellHeight,
                    (p.column + p.columns) * cellWidth, (p.row + p.rows - topRow) * cellHeight);
            int save = canvas.save();
            canvas.clipRect((p.column + p.clipLeft) * cellWidth, (p.row + p.clipTop - topRow) * cellHeight,
                    (p.column + p.clipRight) * cellWidth, (p.row + p.clipBottom - topRow) * cellHeight);
            canvas.drawBitmap(bitmap, source, destination, paint);
            canvas.restoreToCount(save);
        }
    }

    void drawPlaceholder(Canvas canvas, TerminalFrame frame, KittyImagePlaceholder cell,
            int column, int row, float cw, float ch) {
        TerminalFrame.ImagePlacement p = frame.virtualPlacement(cell.imageId, cell.placementId);
        if (p == null || cell.column >= p.columns || cell.row >= p.rows) return;
        Bitmap bitmap = bitmap(p.image);
        float scale = p.virtualScale(cw, ch);
        float width = p.sourceWidth * scale, height = p.sourceHeight * scale;
        float left = (column - cell.column) * cw + (p.columns * cw - width) / 2;
        float top = (row - cell.row) * ch + (p.rows * ch - height) / 2;
        source.set(p.sourceX, p.sourceY, p.sourceX + p.sourceWidth, p.sourceY + p.sourceHeight);
        destination.set(left, top, left + width, top + height);
        int save = canvas.save();
        canvas.clipRect(column * cw, row * ch, (column + 1) * cw, (row + 1) * ch);
        canvas.drawBitmap(bitmap, source, destination, paint);
        canvas.restoreToCount(save);
    }
}
