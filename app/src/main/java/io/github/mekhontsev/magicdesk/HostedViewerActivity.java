package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.res.Configuration;
import android.view.Display;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

/** System bars belong to the Android window, not its current X11 or Wayland client. */
abstract class HostedViewerActivity extends Activity {
    private boolean clientFullscreen, hidden, imeVisible, edgeToEdge;
    private int restoreBars, restoreBehavior;

    public abstract boolean wholeDesktopViewer();

    final void installViewerInsets(View root) {
        SystemBarInsets.addToPadding(root, true, this, this::applyViewerInsets);
    }

    final void clientFullscreen(boolean requested) {
        if (clientFullscreen == requested) return;
        clientFullscreen = requested;
        View decor = getWindow().getDecorView();
        WindowInsets insets = decor.getRootWindowInsets();
        if (insets != null) applyViewerInsets(insets);
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        getWindow().getDecorView().requestApplyInsets();
    }

    private boolean applyViewerInsets(WindowInsets insets) {
        Display display = getDisplay();
        boolean whole = wholeDesktopViewer() && !isInMultiWindowMode()
                && display != null && display.getDisplayId() == Display.DEFAULT_DISPLAY;
        WindowInsetsController bars = getWindow().getInsetsController();
        if (bars == null) return false;
        if (edgeToEdge != whole) {
            edgeToEdge = whole;
            getWindow().setDecorFitsSystemWindows(!whole);
        }
        boolean ime = insets.isVisible(WindowInsets.Type.ime());
        boolean hide = whole || clientFullscreen;
        if (hide && !hidden) {
            restoreBehavior = bars.getSystemBarsBehavior();
            restoreBars = 0;
            if (insets.isVisible(WindowInsets.Type.statusBars())) restoreBars |= WindowInsets.Type.statusBars();
            if (insets.isVisible(WindowInsets.Type.navigationBars())) restoreBars |= WindowInsets.Type.navigationBars();
            if (insets.isVisible(WindowInsets.Type.captionBar())) restoreBars |= WindowInsets.Type.captionBar();
            bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            bars.hide(WindowInsets.Type.systemBars());
        } else if (!hide && hidden) {
            bars.setSystemBarsBehavior(restoreBehavior);
            if (restoreBars != 0) bars.show(restoreBars);
        } else if (whole && imeVisible && !ime && insets.isVisible(WindowInsets.Type.navigationBars())) {
            // Closing the IME may leave navigation visible. A user's transient swipe is not an IME exit.
            bars.hide(WindowInsets.Type.navigationBars());
        }
        hidden = hide;
        imeVisible = ime;
        return whole;
    }
}
