package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.res.Configuration;
import android.view.Display;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager.LayoutParams;

/** Android window policy shared by all X11 and Wayland viewers. */
abstract class HostedViewerActivity extends Activity implements HostedWindowPresentation.ContentHost {
    private HostedWindowPresentation owner;
    private HostedUiScale.Area area;
    private int areaDisplayId;
    private boolean clientFullscreen, hidden, imeVisible, edgeToEdge, started;
    private int restoreBars, restoreBehavior;
    private final RuntimeInputCoordinator.Listener inputListener = (devices, keyboard, mouse, inventory) -> {
        if (keyboard) updateKeyboard(devices.hardwareKeyboard);
    };
    private int restoreSoftInputState = -1;

    // Presentation, layout and the protocol binding consume the same snapshot. A catalog
    // change or focus handoff does not need another WindowManager insets query.
    static HostedUiScale.Area displayArea(Activity activity) {
        if (!(activity instanceof HostedViewerActivity viewer)) return HostedUiScale.measure(activity);
        Display display = viewer.getDisplay();
        int id = display == null ? Display.DEFAULT_DISPLAY : display.getDisplayId();
        if (viewer.area == null || viewer.areaDisplayId != id) {
            viewer.area = HostedUiScale.measure(viewer);
            viewer.areaDisplayId = id;
        }
        return viewer.area;
    }

    final void attachViewer(HostedWindowPresentation presentation) {
        owner = presentation;
        owner.host(this);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        // DecorView may consume all insets before the content gets its first dispatch.
        if (focused && !isFinishing()) refreshViewerInsets();
        if (focused && owner != null) owner.refreshHost(this);
        else if (owner != null) owner.viewerChanged();
    }

    final boolean viewerVisible() { return started && wholeDesktopViewer(); }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        if (owner != null) owner.viewerChanged();
        updateKeyboard(RuntimeInputCoordinator.shared(this).subscribe(inputListener).hardwareKeyboard);
    }

    @Override protected void onStop() {
        started = false;
        if (owner != null) owner.viewerChanged();
        RuntimeInputCoordinator.shared(this).unsubscribe(inputListener);
        updateKeyboard(false);
        super.onStop();
    }

    // Only the visibility bits are ours. Round-trip all other framework flags unchanged.
    @SuppressLint("WrongConstant")
    private void updateKeyboard(boolean physical) {
        LayoutParams attrs = getWindow().getAttributes();
        int current = attrs.softInputMode & LayoutParams.SOFT_INPUT_MASK_STATE;
        int state = LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        if (physical) {
            if (current == state) return;
            restoreSoftInputState = current;
        } else {
            state = restoreSoftInputState;
            restoreSoftInputState = -1;
            if (state < 0 || current != LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN) return;
        }
        attrs.softInputMode = (attrs.softInputMode & ~LayoutParams.SOFT_INPUT_MASK_STATE) | state;
        getWindow().setAttributes(attrs);
    }

    final void installViewerInsets(View root) {
        SystemBarInsets.addToPadding(root, true, this, this::applyViewerInsets);
    }

    final void clientFullscreen(boolean requested) {
        if (clientFullscreen == requested) return;
        clientFullscreen = requested;
        refreshViewerInsets();
    }

    private void refreshViewerInsets() {
        View decor = getWindow().getDecorView();
        WindowInsets insets = decor.getRootWindowInsets();
        if (insets != null) applyViewerInsets(insets);
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        area = null;
        super.onConfigurationChanged(configuration);
        if (owner != null) owner.refreshHost(this);
        if (isFinishing()) return;
        HostedStartupWindow.layout(this);
        RuntimeInputCoordinator.shared(this).scheduleRefresh();
        refreshViewerInsets();
        getWindow().getDecorView().requestApplyInsets();
    }

    private boolean applyViewerInsets(WindowInsets insets) {
        boolean whole = wholeDesktopViewer() && !isInMultiWindowMode() && getDisplay() != null;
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
