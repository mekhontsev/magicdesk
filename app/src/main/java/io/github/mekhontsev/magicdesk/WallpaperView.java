package io.github.mekhontsev.magicdesk;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Size;
import android.view.Display;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Per-output playback host. No input, focus or window transactions. */
final class WallpaperView extends FrameLayout {
    private interface Playback { void close(); }

    private final ImageView image;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Executor decoder;
    private final DisplayManager displays;
    private final PowerManager power;
    private WallpaperAsset asset;
    private Playback playback;
    private Consumer<Throwable> failure = error -> { };
    private Consumer<String> state = value -> { };
    private int generation, playbackGeneration;
    private boolean preparing, failed, closed;
    private ShellResources.WallpaperFit fit;
    private final UiSubscriptions subscriptions = new UiSubscriptions();

    WallpaperView(Context context, Executor decoder) {
        super(context);
        this.decoder = decoder;
        displays = context.getSystemService(DisplayManager.class);
        power = context.getSystemService(PowerManager.class);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        image = new ImageView(context);
        addView(image, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    Size decodeTarget() {
        if (getWidth() > 0 && getHeight() > 0) return new Size(getWidth(), getHeight());
        var metrics = getResources().getDisplayMetrics();
        return new Size(Math.max(1, metrics.widthPixels), Math.max(1, metrics.heightPixels));
    }

    void show(WallpaperAsset value, Runnable rendered,
            Consumer<String> state, Consumer<Throwable> failure) {
        if (closed) return;
        endPlayback();
        asset = value;
        updateFit();
        this.state = state; this.failure = failure; failed = false;
        int token = ++generation;
        showPoster();
        getViewTreeObserver().registerFrameCommitCallback(() -> main.post(() -> {
            if (!closed && generation == token) rendered.run();
        }));
        invalidate();
        refresh();
    }

    private void appearanceChanged() {
        updateFit();
        refresh();
    }

    private void updateFit() {
        ShellResources.WallpaperFit updated = AppearanceStore.current(getContext()).resources().fit();
        if (updated != fit) {
            fit = updated;
            image.setScaleType(fit == ShellResources.WallpaperFit.CONTAIN
                    ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
            if (playback instanceof VideoPlayback video) video.surface.requestLayout();
        }
    }

    private void setImage(Drawable drawable) {
        image.setImageDrawable(drawable);
        image.setVisibility(VISIBLE);
    }

    private void showPoster() {
        if (asset != null) setImage(new BitmapDrawable(getResources(), asset.poster()));
    }

    private boolean shouldPlay() {
        if (closed || failed || !subscriptions.isActive() || asset == null || asset.kind() == WallpaperAsset.Kind.IMAGE
                || (asset.kind() == WallpaperAsset.Kind.SHADER && (android.os.Build.VERSION.SDK_INT < 33 || !isHardwareAccelerated()))) return false;
        Display display = getDisplay();
        var motion = AppearanceStore.current(getContext()).motion();
        return WallpaperPolicy.animate(motion.wallpaper(), motion.reduced(), ValueAnimator.areAnimatorsEnabled(),
                        power != null && power.isPowerSaveMode(), isShown() && getWindowVisibility() == VISIBLE,
                        display != null && display.getState() == Display.STATE_ON);
    }

    private void refresh() {
        if (image == null) return;
        if (!shouldPlay()) { endPlayback(); return; }
        if (preparing || playback != null) return;
        preparing = true;
        int token = ++playbackGeneration;
        WallpaperAsset selected = asset;
        if (selected.kind() == WallpaperAsset.Kind.VIDEO) {
            try {
                VideoPlayback video = new VideoPlayback(token, selected);
                playback = video;
                video.attach();
            }
            catch (RuntimeException error) { failed(token, error); }
            return;
        }
        if (selected.kind() == WallpaperAsset.Kind.SHADER) {
            prepareShader(token, selected);
            return;
        }
        var target = decodeTarget();
        decode(token, () -> {
            final AnimatedImageDrawable animation = selected.animation(target.getWidth(), target.getHeight());
            return () -> {
                if (!acceptPlayback(token)) { animation.stop(); animation.setCallback(null); return; }
                preparing = false;
                playback = () -> { animation.stop(); animation.clearAnimationCallbacks(); animation.setCallback(null); };
                setImage(animation);
                animation.start();
                state.accept("playing");
            };
        });
    }

    @android.annotation.TargetApi(33)
    private void prepareShader(int token, WallpaperAsset selected) {
        decode(token, () -> {
            var shader = selected.shader().createShader();
            return () -> {
                if (!acceptPlayback(token)) return;
                ShaderWallpaperDrawable drawable = new ShaderWallpaperDrawable(shader,
                        selected.shader().spec.fps(), selected.shader().spec.fallbackColor(),
                        selected.shader().spec.signals().isEmpty() ? null : new ShaderSignalBindings(
                                selected.shader().spec.signals(), requested -> AppearanceSignalSources.acquire(getContext(), requested)),
                        error -> main.post(() -> failed(token, error)));
                preparing = false;
                playback = drawable::close;
                setImage(drawable);
                drawable.start();
                image.getViewTreeObserver().registerFrameCommitCallback(() -> main.post(() -> {
                    if (token == playbackGeneration && shouldPlay()) state.accept("playing");
                }));
            };
        });
    }

    private void decode(int token, java.util.concurrent.Callable<Runnable> prepare) {
        try {
            decoder.execute(() -> {
                final Runnable attach;
                try { attach = prepare.call(); }
                catch (Exception error) { main.post(() -> failed(token, error)); return; }
                main.post(() -> {
                    try { attach.run(); }
                    catch (RuntimeException error) { failed(token, error); }
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException error) { failed(token, error); }
    }

    private boolean acceptPlayback(int token) {
        if (token != playbackGeneration) return false;
        if (shouldPlay()) return true;
        endPlayback();
        return false;
    }

    private void failed(int token, Throwable error) {
        if (token != playbackGeneration || closed) return;
        failed = true;
        endPlayback();
        state.accept("fallback");
        failure.accept(error);
    }

    private void endPlayback() {
        if (playback == null && !preparing) return;
        ++playbackGeneration;
        preparing = false;
        Playback previous = playback; playback = null;
        if (previous != null) previous.close();
        showPoster();
        state.accept("paused");
    }

    void close() {
        if (closed) return;
        closed = true; ++generation;
        ResourceCleanup.run(subscriptions::stop, this::endPlayback, () -> {
            asset = null;
            state = value -> { }; failure = error -> { };
            image.setImageDrawable(null);
        });
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (closed) return;
        subscriptions.start(scope -> {
            final Runnable appearance = () -> { if (scope.isActive()) appearanceChanged(); };
            scope.acquire(() -> AppearanceStore.listen(appearance), () -> AppearanceStore.unlisten(appearance));
            scope.observe(getContext().getContentResolver(), this::refresh,
                    Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE));
            scope.receive(getContext(), PowerManager.ACTION_POWER_SAVE_MODE_CHANGED, intent -> refresh());
            final var listener = new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int id) { changed(id); }
                @Override public void onDisplayRemoved(int id) { changed(id); }
                @Override public void onDisplayChanged(int id) { changed(id); }
                private void changed(int id) {
                    if (!scope.isActive()) return;
                    Display output = getDisplay();
                    if (output == null || output.getDisplayId() == id) refresh();
                }
            };
            if (displays != null) scope.acquire(() -> displays.registerDisplayListener(listener, main),
                    () -> displays.unregisterDisplayListener(listener));
            appearance.run();
        });
    }

    @Override protected void onDetachedFromWindow() {
        ResourceCleanup.run(subscriptions::stop, this::endPlayback, super::onDetachedFromWindow);
    }
    @Override protected void onWindowVisibilityChanged(int visibility) { super.onWindowVisibilityChanged(visibility); refresh(); }
    @Override protected void onVisibilityChanged(View changed, int visibility) { super.onVisibilityChanged(changed, visibility); refresh(); }

    private final class VideoSurface extends SurfaceView {
        private final WallpaperAsset source;

        VideoSurface(Context context, WallpaperAsset source) {
            super(context);
            this.source = source;
            if (android.os.Build.VERSION.SDK_INT >= 34)
                setSurfaceLifecycle(SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT);
            // Keep the wallpaper behind every ordered window, not just the first two.
            if (android.os.Build.VERSION.SDK_INT >= 36) setCompositionOrder(Integer.MIN_VALUE);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, heightSpec);
            int width = getMeasuredWidth(), height = getMeasuredHeight();
            if (fit == ShellResources.WallpaperFit.CONTAIN && width > 0 && height > 0) {
                float scale = Math.min(width / (float) source.width(), height / (float) source.height());
                setMeasuredDimension(Math.max(1, Math.round(source.width() * scale)),
                        Math.max(1, Math.round(source.height() * scale)));
            }
        }
    }

    private final class VideoPlayback implements Playback, SurfaceHolder.Callback {
        final int token;
        final WallpaperAsset selected;
        final SurfaceView surface;
        MediaPlayer player;
        Runnable timeout;
        boolean released;

        VideoPlayback(int token, WallpaperAsset selected) {
            this.token = token; this.selected = selected;
            surface = new VideoSurface(getContext(), selected);
        }
        void attach() {
            surface.getHolder().addCallback(this);
            addView(surface, 0, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        }
        @Override public void surfaceCreated(SurfaceHolder holder) {
            if (released || token != playbackGeneration) return;
            try {
                player = new MediaPlayer();
                player.setVolume(0, 0);
                player.setDisplay(holder);
                player.setDataSource(selected.openVideo());
                player.setOnPreparedListener(ready -> {
                    if (released || player != ready) return;
                    try {
                        ready.setLooping(true);
                        ready.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING);
                        ready.start();
                    } catch (RuntimeException error) { failed(token, error); }
                });
                player.setOnInfoListener((source, what, extra) -> {
                    if (!released && source == player && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                        preparing = false; main.removeCallbacks(timeout);
                        image.setVisibility(INVISIBLE);
                        state.accept("playing");
                    }
                    return false;
                });
                player.setOnErrorListener((source, what, extra) -> {
                    if (!released && source == player) {
                        failed(token, new IllegalStateException("Wallpaper codec error " + what + "/" + extra));
                    }
                    return true;
                });
                // EVENT_WAIT: prepared and first-video-frame callbacks; expiry keeps the static poster.
                timeout = () -> failed(token, new IllegalStateException("Wallpaper video produced no frame"));
                main.postDelayed(timeout, 10_000);
                player.prepareAsync();
            } catch (Exception error) { failed(token, error); }
        }
        @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }
        @Override public void surfaceDestroyed(SurfaceHolder holder) { releasePlayer(); showPoster(); }
        private void releasePlayer() {
            if (timeout != null) main.removeCallbacks(timeout);
            if (player != null) {
                MediaPlayer previous = player; player = null;
                previous.setOnPreparedListener(null); previous.setOnInfoListener(null); previous.setOnErrorListener(null);
                previous.release();
            }
        }
        @Override public void close() {
            released = true; surface.getHolder().removeCallback(this); releasePlayer(); removeView(surface);
        }
    }
}
