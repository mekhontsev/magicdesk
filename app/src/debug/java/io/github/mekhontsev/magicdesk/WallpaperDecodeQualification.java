package io.github.mekhontsev.magicdesk;

import android.graphics.Bitmap;
import android.os.Looper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Exercises real platform image headers, decoded pixels and cached bundle admission. */
final class WallpaperDecodeQualification {
    private static byte[] png(int width, int height) throws IOException {
        Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try (var output = new ByteArrayOutputStream()) {
            if (!image.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("PNG encoder");
            return output.toByteArray();
        } finally { image.recycle(); }
    }

    private static byte[] partial(byte[] png) {
        ByteBuffer chunks = ByteBuffer.wrap(png);
        for (int i = 8; i + 12 <= png.length; i += 12 + chunks.getInt(i)) {
            if (chunks.getInt(i + 4) == 0x49444154) return Arrays.copyOf(png, i + 10);
        }
        throw new AssertionError("PNG has no image data");
    }

    private static ByteArrayInputStream bundle(byte[]... wallpapers) throws IOException {
        var archive = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(archive)) {
            zip.putNextEntry(new ZipEntry("theme.json"));
            zip.write(new byte[]{'{', '}'});
            for (int i = 0; i < wallpapers.length; i++) {
                zip.putNextEntry(new ZipEntry("wallpapers/" + i + ".png"));
                zip.write(wallpapers[i]);
            }
        }
        return new ByteArrayInputStream(archive.toByteArray());
    }

    private static void expectBudget(ThemeAssets assets, byte[]... images) throws IOException {
        try { assets.store().importBundle(bundle(images)); }
        catch (IOException error) {
            if ("Theme image exceeds dimension/pixel budget".equals(error.getMessage())) return;
            throw new AssertionError("Expected rejection from header/cache, not pixel decoding", error);
        }
        throw new AssertionError("Over-budget wallpaper accepted");
    }

    private static void verify(Path root) throws Exception {
        var limits = new ThemeBundleLimits(65536, 65536, 8, 16384, 1024, 1024, 200,
                64, 1024, 1024, 1024, 8, 65536);
        var assets = new ThemeAssets(root, limits);
        byte[] small = png(32, 32), wide = png(128, 16);
        var personal = WallpaperAsset.decode(wide, 8, 2);
        if (personal.width() != 128 || personal.poster().getWidth() >= 128)
            throw new AssertionError("Personal wallpaper was not sampled");
        assets.store().importBundle(bundle(small));
        // One cached image fits exactly; the second identical image no longer fits.
        expectBudget(assets, small, small);
        byte[] incomplete = partial(wide);
        try {
            WallpaperAsset.decode(incomplete, 8, 2);
            throw new AssertionError("Incomplete control image unexpectedly decoded");
        } catch (IOException expected) { /* The standalone decoder must request the missing pixels. */ }
        expectBudget(assets, incomplete);
    }

    private static void verifyVideo(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        var accepted = WallpaperAsset.decode(bytes, 64, 32);
        if (accepted.kind() != WallpaperAsset.Kind.VIDEO) throw new AssertionError("Not a video");
        IOException denied = new IOException("Video dimensions denied");
        try {
            WallpaperAsset.decode(bytes, 64, 32, (width, height) -> {
                if (width < 1 || height < 1) throw new AssertionError("Missing track dimensions");
                throw denied;
            });
            throw new AssertionError("Video poster accepted after denial");
        } catch (IOException expected) { if (expected != denied) throw expected; }
    }

    public static void main(String[] args) {
        try {
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            var run = new FutureTask<Void>(() -> {
                Path root = Files.createTempDirectory(Path.of(args[0]), "wallpaper-decode-");
                try {
                    verify(root);
                    if (args.length > 1) verifyVideo(Path.of(args[1]));
                } finally { ThemeBundleFiles.deleteTree(root); }
                return null;
            });
            new Thread(run, "theme-decoder-test").start();
            run.get();
            System.out.println("PASS wallpaper header admission, cached allowance and standalone sampling"
                    + (args.length > 1 ? ", video poster and track admission" : ""));
        } catch (Throwable error) { error.printStackTrace(); System.exit(1); }
    }
}
