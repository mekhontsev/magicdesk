package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Insets;
import android.graphics.Rect;
import android.view.View;
import android.view.WindowInsets;

/** Keeps full-screen activity content clear of phone system bars and cutouts. */
final class SystemBarInsets {
    private static final String CAPTION_HANDOFF = "magicdesk_caption_handoff";
    private SystemBarInsets() {
    }

    /**
     * A whole Linux desktop shown fullscreen owns the screen: Android's bars are hidden (swipe to
     * reveal them transiently), so no padding band remains around the desktop. In a window, or for
     * individual application windows, the bars stay and the padding keeps content clear of them.
     */
    static void applyWholeScreen(final Activity activity, final boolean wholeDesktop) {
        final android.view.WindowInsetsController controller = activity.getWindow().getInsetsController();
        if (controller == null) return;
        final View decor = activity.getWindow().getDecorView();
        final boolean whole = wholeDesktop && !activity.isInMultiWindowMode();
        decor.setTag(R.id.whole_screen_desktop, whole);
        if (whole) {
            controller.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controller.hide(WindowInsets.Type.systemBars());
            if (decor.getTag(R.id.whole_screen_listener) == null) {
                decor.setTag(R.id.whole_screen_listener, Boolean.TRUE);
                // The soft keyboard brings the navigation bar back and leaves it showing after it closes;
                // hide the bars again once the keyboard is gone.
                decor.setOnApplyWindowInsetsListener((view, insets) -> {
                    if (Boolean.TRUE.equals(view.getTag(R.id.whole_screen_desktop))
                            && !insets.isVisible(WindowInsets.Type.ime())
                            && insets.isVisible(WindowInsets.Type.navigationBars())) {
                        view.post(() -> {
                            if (Boolean.TRUE.equals(view.getTag(R.id.whole_screen_desktop))) {
                                controller.hide(WindowInsets.Type.systemBars());
                            }
                        });
                    }
                    return view.onApplyWindowInsets(insets);
                });
            }
        } else {
            controller.show(WindowInsets.Type.systemBars());
        }
    }

    static void addToPadding(final View view) {
        addToPadding(view, false);
    }

    static void addToPadding(final View view, final boolean includeIme) {
        addToPadding(view, includeIme, null);
    }

    static void preserveCaption(Activity source, Intent replacement) {
        WindowInsets insets = source.getWindow().getDecorView().getRootWindowInsets();
        if (!source.isInMultiWindowMode() || insets == null) return;
        Insets caption = insets.getInsets(WindowInsets.Type.captionBar());
        if (!Insets.NONE.equals(caption)) replacement.putExtra(CAPTION_HANDOFF,
                new Rect(caption.left, caption.top, caption.right, caption.bottom));
    }

    static void addToPadding(final View view, final boolean includeIme, final Activity host) {
        Rect previous = host == null ? null
                : host.getIntent().getParcelableExtra(CAPTION_HANDOFF, Rect.class);
        final CaptionInsetsHandoff handoff = new CaptionInsetsHandoff(previous == null ? Insets.NONE
                : Insets.of(Math.max(0, previous.left), Math.max(0, previous.top),
                        Math.max(0, previous.right), Math.max(0, previous.bottom)));
        final int left = view.getPaddingLeft();
        final int top = view.getPaddingTop();
        final int right = view.getPaddingRight();
        final int bottom = view.getPaddingBottom();
        view.setOnApplyWindowInsetsListener((target, windowInsets) -> {
            // A fullscreen whole desktop extends under bars Android keeps showing (for example the
            // navigation bar while a minimized keyboard is still active); only the keyboard is avoided.
            final boolean wholeScreen = host != null && Boolean.TRUE.equals(
                    host.getWindow().getDecorView().getTag(R.id.whole_screen_desktop));
            Insets safeArea = windowInsets.getInsets(wholeScreen
                    ? (includeIme ? WindowInsets.Type.ime() : 0)
                    : WindowInsets.Type.systemBars()
                            | WindowInsets.Type.displayCutout()
                            | (includeIme ? WindowInsets.Type.ime() : 0));
            // DecorView may already have consumed the caption before dispatching to this child.
            WindowInsets published = target.getRootWindowInsets();
            safeArea = Insets.max(safeArea, handoff.resolve(published == null ? Insets.NONE
                            : published.getInsets(WindowInsets.Type.captionBar()),
                    host != null && host.isInMultiWindowMode()));
            target.setPadding(
                    left + safeArea.left,
                    top + safeArea.top,
                    right + safeArea.right,
                    bottom + safeArea.bottom);
            return windowInsets;
        });
    }
}
