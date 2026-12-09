package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.graphics.Rect;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowMetrics;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * Owns desktop viewport policy and keeps native panel chrome aligned with the
 * current display geometry.
 */
final class DesktopLayoutController {
    private static final String TAG = "MagicDeskLayout";

    interface RuntimeState {
        int displayId();
        int panelThickness(ShellPanel panel);
        int panelPreferredLength(ShellPanel panel);
        int panelMinimumLength(ShellPanel panel);
        boolean taskbarAutoHide();
        void onImeVisibilityChanged(boolean visible);
        void onViewportChanged();
        void onWorkAreaChanged();
    }

    private final Activity mActivity;
    private final RuntimeState mRuntimeState;

    private DesktopViewport mViewport;
    private final DesktopShellLayout mShellLayout = new DesktopShellLayout();
    private final Runnable mShellChanged = this::applyShellGeometry;
    private final Runnable mAppearanceChanged = this::refreshShellLayout;
    private final Runnable mOverlayChanged = this::refreshShellLayout;
    private ShellLayout.Snapshot mAppliedLayout;
    private View mWindowRoot;
    private View mDesktopContent;
    private View mStatusBarBackdrop;
    private View mNavigationBarBackdrop;
    private TaskbarController mPanels;
    private DesktopTaskbarHost mTaskbarHost;

    DesktopLayoutController(
            final Activity activity,
            final RuntimeState runtimeState) {
        mActivity = activity;
        mRuntimeState = runtimeState;
        if (runtimeState.displayId() == Display.DEFAULT_DISPLAY) {
            // Keep the HOME surface full-display so the explicit backdrop
            // views can cover stable system-bar insets without recropping the
            // wallpaper.
            activity.getWindow().setDecorFitsSystemWindows(false);
        }
        mViewport = readViewport();
        updateShellLayout();
        mAppliedLayout = mShellLayout.snapshot();
        mShellLayout.listen(mShellChanged);
        AppearanceStore.listen(mAppearanceChanged);
        DesktopShortcutService.addAvailabilityListener(mOverlayChanged);
    }

    void attachDesktopViews(
            final View windowRoot,
            final View desktopContent,
            final View statusBarBackdrop,
            final View navigationBarBackdrop) {
        mWindowRoot = windowRoot;
        mDesktopContent = desktopContent;
        mStatusBarBackdrop = statusBarBackdrop;
        mNavigationBarBackdrop = navigationBarBackdrop;
        applyViewportPadding();
        updateSystemBarBackdrops();
        if (windowRoot == null) {
            return;
        }
        windowRoot.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            final WindowMetrics metrics =
                    mActivity.getWindowManager().getCurrentWindowMetrics();
            final boolean imeVisible = windowInsets.isVisible(
                    WindowInsets.Type.ime());
            mRuntimeState.onImeVisibilityChanged(imeVisible);
            applyViewport(mRuntimeState.displayId() == Display.DEFAULT_DISPLAY
                    ? DesktopViewport.fromPhoneDesktopWindowMetrics(
                            mActivity.getResources(), metrics, windowInsets)
                    : DesktopViewport.fromDisplayBounds(metrics.getBounds()));
            return windowInsets;
        });
    }

    boolean attachPanels(
            final TaskbarController panels,
            final DesktopTaskbarHost taskbarHost) {
        updateShellLayout();
        mPanels = panels;
        mTaskbarHost = taskbarHost;
        if (panels == null || taskbarHost == null) {
            return false;
        }
        return taskbarHost.attachPanels(hostPanels());
    }

    DesktopViewport viewport() {
        return mViewport;
    }

    DesktopShellLayout shellLayout() { return mShellLayout; }

    /** The theme panel whose paint shell surfaces outside the panels reuse, or null without panels. */
    String paintPanelId() {
        final List<ShellPanel> panels = AppearanceStore.current(mActivity).composition().panels();
        return panels.isEmpty() ? null : panels.get(0).id();
    }

    Rect taskbarBounds() {
        final ShellLayout.Surface taskbar = mShellLayout.taskbar();
        return taskbar == null ? new Rect() : rect(taskbar.content());
    }

    Rect workAreaBounds() {
        return rect(mShellLayout.snapshot().workArea());
    }

    Rect panelAreaBounds() {
        return rect(mShellLayout.snapshot().panelArea());
    }

    void refreshShellLayout() {
        final var previous = mAppliedLayout;
        updateShellLayout();
        // A geometry commit notified us synchronously. Style-only changes still affect panel overflow.
        if (mAppliedLayout == previous) updatePanelBounds();
    }

    private void updateShellLayout() {
        final List<PanelGeometry> panels = new ArrayList<>();
        final float density = mActivity.getResources().getDisplayMetrics().density;
        // Android keeps the status bar shown with freeform windows and places them below it.
        // A top panel reclaims that strip only from the overlay layer above the status bar.
        final int statusInset = DesktopShortcutService.isOverlayAvailable() ? mViewport.insetTop() : 0;
        for (ShellPanel panel : AppearanceStore.current(mActivity).composition().panels()) {
            panels.add(PanelGeometry.resolve(panel, density, mViewport.contentWidth(), mViewport.contentHeight(),
                    mRuntimeState.panelThickness(panel), mRuntimeState.panelPreferredLength(panel),
                    mRuntimeState.panelMinimumLength(panel), statusInset));
        }
        mShellLayout.update(mViewport, panels, mRuntimeState.taskbarAutoHide());
    }

    private static Rect rect(final ShellBounds bounds) {
        return new Rect(bounds.left(), bounds.top(), bounds.right(), bounds.bottom());
    }

    void release() {
        DesktopShortcutService.removeAvailabilityListener(mOverlayChanged);
        AppearanceStore.unlisten(mAppearanceChanged);
        mShellLayout.unlisten(mShellChanged);
        if (mWindowRoot != null) {
            mWindowRoot.setOnApplyWindowInsetsListener(null);
        }
        mWindowRoot = null;
        mDesktopContent = null;
        mStatusBarBackdrop = null;
        mNavigationBarBackdrop = null;
        mPanels = null;
        mTaskbarHost = null;
        mShellLayout.release();
    }

    private void applyShellGeometry() {
        final ShellLayout.Snapshot previous = mAppliedLayout;
        final ShellLayout.Snapshot next = mShellLayout.snapshot();
        mAppliedLayout = next;
        if (previous == next) return;
        if (previous == null || !previous.panelArea().equals(next.panelArea())
                || !previous.output().equals(next.output())) applyViewportPadding();
        updatePanelBounds();
        if (previous != null && !previous.workArea().equals(next.workArea())) mRuntimeState.onWorkAreaChanged();
    }

    private DesktopViewport readViewport() {
        try {
            final WindowMetrics metrics =
                    mActivity.getWindowManager().getCurrentWindowMetrics();
            return mRuntimeState.displayId() == Display.DEFAULT_DISPLAY
                    ? DesktopViewport.fromPhoneDesktopWindowMetrics(
                            mActivity.getResources(), metrics, metrics.getWindowInsets())
                    : DesktopViewport.fromDisplayBounds(metrics.getBounds());
        } catch (RuntimeException e) {
            Log.w(TAG, "failed to read desktop viewport", e);
            final int width = Math.max(
                    1, mActivity.getResources().getDisplayMetrics().widthPixels);
            final int height = Math.max(
                    1, mActivity.getResources().getDisplayMetrics().heightPixels);
            return new DesktopViewport(
                    new Rect(0, 0, width, height), 0, 0, 0, 0);
        }
    }

    private void applyViewport(final DesktopViewport viewport) {
        if (viewport == null || viewport.equals(mViewport)) {
            return;
        }
        mViewport = viewport;
        updateShellLayout();
        updateSystemBarBackdrops();
        mRuntimeState.onViewportChanged();
    }

    private void applyViewportPadding() {
        if (mDesktopContent == null || mViewport == null) {
            return;
        }
        final ShellLayout.Snapshot layout = mShellLayout.snapshot();
        final ShellBounds area = layout.panelArea();
        final ShellBounds output = layout.output();
        mDesktopContent.setPadding(area.left() - output.left(), area.top() - output.top(),
                output.right() - area.right(), output.bottom() - area.bottom());
    }

    private List<DesktopTaskbarHost.Panel> hostPanels() {
        final List<DesktopTaskbarHost.Panel> result = new ArrayList<>();
        final var appearance = AppearanceStore.current(mActivity);
        final float density = mActivity.getResources().getDisplayMetrics().density;
        final boolean animate = !appearance.motion().reduced() && android.animation.ValueAnimator.areAnimatorsEnabled();
        for (ShellPanel panel : appearance.composition().panels()) {
            final ShellLayout.Surface surface = mShellLayout.panel(panel.id());
            final View view = mPanels.panelView(panel.id());
            if (surface == null || view == null) continue;
            int overflow = animate ? panel.style().hover().overflow(
                    panel.edge().vertical() ? surface.content().width() : surface.content().height(), density) : 0;
            result.add(new DesktopTaskbarHost.Panel(panel.id(), view, panel.edge(),
                    rect(surface.content()), rect(surface.paint()), rect(mViewport.outputGeometry()), overflow,
                    mShellLayout.statusBand(panel.id())));
        }
        return List.copyOf(result);
    }

    private void updatePanelBounds() {
        if (mPanels == null || mTaskbarHost == null || mViewport == null) {
            return;
        }
        mTaskbarHost.updatePanels(hostPanels());
    }

    private void updateSystemBarBackdrops() {
        if (mViewport == null) {
            return;
        }
        final boolean phone = mRuntimeState.displayId()
                == Display.DEFAULT_DISPLAY;
        updateHorizontalBackdrop(
                mStatusBarBackdrop,
                phone ? mViewport.insetTop() : 0,
                Gravity.TOP);
        updateHorizontalBackdrop(
                mNavigationBarBackdrop,
                phone ? mViewport.insetBottom() : 0,
                Gravity.BOTTOM);
    }

    private static void updateHorizontalBackdrop(
            final View backdrop,
            final int height,
            final int gravity) {
        if (backdrop == null) {
            return;
        }
        final ViewGroup.LayoutParams current = backdrop.getLayoutParams();
        if (!(current instanceof FrameLayout.LayoutParams)) {
            return;
        }
        final FrameLayout.LayoutParams layoutParams =
                (FrameLayout.LayoutParams) current;
        final int resolvedHeight = Math.max(0, height);
        if (layoutParams.height != resolvedHeight
                || layoutParams.gravity != gravity) {
            layoutParams.height = resolvedHeight;
            layoutParams.gravity = gravity;
            backdrop.setLayoutParams(layoutParams);
        }
        backdrop.setVisibility(
                resolvedHeight > 0 ? View.VISIBLE : View.GONE);
    }

}
