package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.WindowManager;

import java.util.List;

/**
 * The borders of a window that MagicDesk frames: strips along its left, right and bottom edges,
 * outside the application, which the frame Activity adds as panels of its title bar window. A
 * border shows the window's shadow and outline and resizes the window when pressed; the title
 * bar window draws the same border beside the title bar. Main thread only.
 */
final class WindowFrameEdges {
    private static final String TAG = "MagicDeskFrames";
    /** The title of every border window, which names its input window and surface. */
    static final String WINDOW_TITLE = "MagicDesk window border";
    private static final int LEFT = 0;
    private static final int RIGHT = 1;
    private static final int BOTTOM = 2;
    /** Shadow opacity at the application's edge, for the active window and for the others. */
    private static final int ACTIVE_SHADOW_ALPHA = 0x48;
    private static final int INACTIVE_SHADOW_ALPHA = 0x24;

    /** Receives the pointer events of every border. */
    interface Host {
        void onFrameTouch(MotionEvent event);

        PointerIcon pointerIcon(MotionEvent event, int pointerIndex);
    }

    private final Activity mActivity;
    private final Host mHost;
    private final Strip[] mStrips = new Strip[3];
    private boolean mActive;

    WindowFrameEdges(final Activity activity, final Host host) {
        mActivity = activity;
        mHost = host;
    }

    /**
     * Places the borders of a window {@code width} by {@code height} with a title bar
     * {@code title} high, or removes them when {@code border} is 0. Does nothing until the title
     * bar window is attached; call again then.
     */
    void layout(final int width, final int height, final int title, final int border) {
        final List<ShellBounds> borders = new WindowFrameGeometry(title, border)
                .borders(new ShellBounds(0, 0, width, height));
        if (borders.isEmpty()) {
            remove();
            return;
        }
        if (mActivity.getWindow().getDecorView().getWindowToken() == null) return;
        for (final int side : new int[] {LEFT, RIGHT, BOTTOM}) {
            final ShellBounds strip = borders.get(side);
            place(side, strip.left(), strip.top(), strip.width(), strip.height(), border);
        }
    }

    void setActive(final boolean active) {
        if (mActive == active) return;
        mActive = active;
        for (final Strip strip : mStrips) {
            if (strip != null) strip.invalidate();
        }
    }

    void remove() {
        for (int side = 0; side < mStrips.length; side++) {
            final Strip strip = mStrips[side];
            mStrips[side] = null;
            if (strip == null) continue;
            try {
                mActivity.getWindowManager().removeViewImmediate(strip);
            } catch (RuntimeException error) {
                Log.w(TAG, "cannot remove a window border", error);
            }
        }
    }

    private void place(final int side, final int x, final int y, final int width, final int height,
            final int border) {
        Strip strip = mStrips[side];
        final boolean added = strip != null;
        final WindowManager.LayoutParams params = added
                ? (WindowManager.LayoutParams) strip.getLayoutParams() : panel();
        if (added && params.x == x && params.y == y && params.width == width
                && params.height == height && strip.mBorder == border) {
            return;
        }
        params.x = x;
        params.y = y;
        params.width = width;
        params.height = height;
        if (!added) {
            strip = new Strip(mActivity, this, side);
            strip.mBorder = border;
            try {
                mActivity.getWindowManager().addView(strip, params);
            } catch (RuntimeException error) {
                Log.w(TAG, "cannot add a window border", error);
                return;
            }
            mStrips[side] = strip;
        } else {
            strip.mBorder = border;
            mActivity.getWindowManager().updateViewLayout(strip, params);
            strip.invalidate();
        }
    }

    /** A panel of the title bar window, laid out in the frame task's coordinates. */
    private static WindowManager.LayoutParams panel() {
        final WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.windowAnimations = 0;
        params.setFitInsetsTypes(0);
        params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        params.setTitle(WINDOW_TITLE);
        return params;
    }

    /**
     * Paints a side border {@code border} wide between {@code top} and {@code bottom}: the
     * shadow fading out from the application's edge at {@code inner}, and the outline along it.
     */
    static void paintSide(final Canvas canvas, final Paint shadow, final Paint outline,
            final float inner, final float outer, final float top, final float bottom,
            final boolean active) {
        shadow.setShader(new LinearGradient(inner, 0, outer, 0, shadowColor(active),
                Color.TRANSPARENT, Shader.TileMode.CLAMP));
        canvas.drawRect(Math.min(inner, outer), top, Math.max(inner, outer), bottom, shadow);
        final float line = inner < outer ? inner : inner - 1;
        canvas.drawRect(line, top, line + 1, bottom, outline);
    }

    static Paint outlinePaint(final Context context) {
        final Paint paint = new Paint();
        paint.setColor(UiAppearance.color(context, UiColor.OUTLINE));
        return paint;
    }

    private static int shadowColor(final boolean active) {
        return Color.argb(active ? ACTIVE_SHADOW_ALPHA : INACTIVE_SHADOW_ALPHA, 0, 0, 0);
    }

    /** One border strip window. */
    private static final class Strip extends View {
        private final WindowFrameEdges mEdges;
        private final int mSide;
        private final Paint mShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mOutline;
        int mBorder;

        Strip(final Context context, final WindowFrameEdges edges, final int side) {
            super(context);
            mEdges = edges;
            mSide = side;
            mOutline = outlinePaint(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override public boolean onTouchEvent(final MotionEvent event) {
            mEdges.mHost.onFrameTouch(event);
            return true;
        }

        @Override public PointerIcon onResolvePointerIcon(final MotionEvent event, final int pointerIndex) {
            final PointerIcon icon = mEdges.mHost.pointerIcon(event, pointerIndex);
            return icon != null ? icon : super.onResolvePointerIcon(event, pointerIndex);
        }

        @Override protected void onDraw(final Canvas canvas) {
            final int width = getWidth();
            final int height = getHeight();
            final boolean active = mEdges.mActive;
            switch (mSide) {
                case LEFT -> paintSide(canvas, mShadow, mOutline, width, 0, 0, height, active);
                case RIGHT -> paintSide(canvas, mShadow, mOutline, 0, width, 0, height, active);
                default -> paintBottom(canvas, width, height, active);
            }
        }

        /** The bottom border, with the rounded shadow of both lower corners. */
        private void paintBottom(final Canvas canvas, final int width, final int height,
                final boolean active) {
            final int border = Math.max(1, Math.min(mBorder, width / 2));
            mShadow.setShader(new LinearGradient(0, 0, 0, height, shadowColor(active),
                    Color.TRANSPARENT, Shader.TileMode.CLAMP));
            canvas.drawRect(border, 0, width - border, height, mShadow);
            for (final int corner : new int[] {border, width - border}) {
                mShadow.setShader(new RadialGradient(corner, 0, border, shadowColor(active),
                        Color.TRANSPARENT, Shader.TileMode.CLAMP));
                canvas.drawRect(corner == border ? 0 : corner, 0,
                        corner == border ? border : width, height, mShadow);
            }
            canvas.drawRect(border - 1, 0, width - border + 1, 1, mOutline);
        }
    }
}
