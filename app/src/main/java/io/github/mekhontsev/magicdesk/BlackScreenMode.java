package io.github.mekhontsev.magicdesk;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/** Foreground-only window policy; no service, privileged access or global power settings. */
final class BlackScreenMode {
    private final Window window;
    private final View panel;
    private final View decor;
    private final ColorDrawable black = new ColorDrawable(Color.BLACK);
    private final View.OnLayoutChangeListener resize = (view, l, t, r, b, oldL, oldT, oldR, oldB) ->
            black.setBounds(0, 0, r - l, b - t);
    private WindowManager.LayoutParams previous;
    private int visibleBars;
    private int barsBehavior;
    private final VolumeKeyAction volumeKey = new VolumeKeyAction();
    private Runnable onVolumeExit;

    BlackScreenMode(Window window, View panel) {
        this.window = window;
        this.panel = panel;
        decor = window.getDecorView();
    }

    boolean active() { return previous != null; }

    void confirmFrame(java.util.concurrent.CompletableFuture<Boolean> result) {
        var observer = decor.getViewTreeObserver();
        var listener = new android.view.ViewTreeObserver.OnDrawListener() {
            @Override public void onDraw() {
                // Window attributes have been submitted by traversal. Remove listeners after drawing.
                decor.post(() -> {
                    if (active() && decor.hasWindowFocus()) result.complete(true);
                    else result.completeExceptionally(new IllegalStateException("Black-screen window lost focus"));
                });
            }
        };
        observer.addOnDrawListener(listener);
        result.whenComplete((unused, error) -> decor.post(() -> {
            if (observer.isAlive()) observer.removeOnDrawListener(listener);
        }));
        decor.invalidate();
    }

    void enter() { enter(null); }

    void enter(Runnable onVolumeExit) {
        if (active()) return;
        this.onVolumeExit = onVolumeExit;
        volumeKey.reset();
        previous = new WindowManager.LayoutParams();
        previous.copyFrom(window.getAttributes());
        var insets = decor.getRootWindowInsets();
        visibleBars = 0;
        for (int type : new int[] {WindowInsets.Type.statusBars(), WindowInsets.Type.navigationBars(),
                WindowInsets.Type.captionBar()}) {
            if (insets == null || insets.isVisible(type)) visibleBars |= type;
        }
        var controller = window.getInsetsController();
        barsBehavior = controller == null ? WindowInsetsController.BEHAVIOR_DEFAULT : controller.getSystemBarsBehavior();
        var attributes = window.getAttributes();
        attributes.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        attributes.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF;
        attributes.buttonBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF;
        attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        window.setAttributes(attributes);
        panel.setVisibility(View.INVISIBLE);
        // Content can remain inset at the cutout even with both system bars hidden.
        black.setBounds(0, 0, decor.getWidth(), decor.getHeight());
        decor.addOnLayoutChangeListener(resize);
        decor.getOverlay().add(black);
        hideBars();
    }

    void hideBars() {
        if (!active()) return;
        var controller = window.getInsetsController();
        if (controller != null) {
            controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controller.hide(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
        }
    }

    void exit() {
        if (!active()) return;
        var attributes = window.getAttributes();
        // Restore only this mode's fields, retaining unrelated window changes.
        int keepOn = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        attributes.flags = (attributes.flags & ~keepOn) | (previous.flags & keepOn);
        attributes.screenBrightness = previous.screenBrightness;
        attributes.buttonBrightness = previous.buttonBrightness;
        attributes.layoutInDisplayCutoutMode = previous.layoutInDisplayCutoutMode;
        previous = null;
        volumeKey.reset();
        onVolumeExit = null;
        window.setAttributes(attributes);
        var controller = window.getInsetsController();
        if (controller != null) {
            controller.setSystemBarsBehavior(barsBehavior);
            controller.hide(WindowInsets.Type.systemBars() & ~visibleBars);
            controller.show(visibleBars);
        }
        decor.removeOnLayoutChangeListener(resize);
        decor.getOverlay().remove(black);
        panel.setVisibility(View.VISIBLE);
    }

    boolean dispatchKeyEvent(KeyEvent event) {
        return volumeKey.dispatch(event, active(), () -> {
            Runnable target = onVolumeExit;
            exit();
            if (target != null) target.run();
        });
    }
}
