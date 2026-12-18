package io.github.mekhontsev.magicdesk;

import android.graphics.PixelFormat;
import android.view.Window;
import android.view.WindowManager;

/** Borrows the system wallpaper layer for this window only. */
@android.annotation.TargetApi(35)
final class AndroidWallpaperWindow implements AutoCloseable {
    private static final int WALLPAPER = WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER;
    private final Window window;
    private final boolean hadWallpaper, sentTouches;

    // The hardware renderer chooses whether to clear transparent regions on first attachment.
    // Keep the surface alpha-capable; request Android's wallpaper layer only while it is selected.
    static void prepare(Window window) {
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setFormat(PixelFormat.TRANSLUCENT);
    }

    AndroidWallpaperWindow(Window window) {
        this.window = window;
        var params = window.getAttributes();
        hadWallpaper = (params.flags & WALLPAPER) != 0;
        sentTouches = params.areWallpaperTouchEventsEnabled();
        params.setWallpaperTouchEventsEnabled(false);
        window.addFlags(WALLPAPER);
    }

    @Override public void close() {
        window.getAttributes().setWallpaperTouchEventsEnabled(sentTouches);
        window.setFlags(hadWallpaper ? WALLPAPER : 0, WALLPAPER);
    }
}
