package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * The window that follows the pointer while a framed window moves or resizes. Android lets no
 * other process move an application's surface with the pointer, and moving its task on each event
 * would run a transition each time, so the window itself moves once, when the drag ends. Until
 * then this proxy shows where it goes: an outline, and once captured, the window's content as the
 * drag found it under its title bar. A snap shows only the outline of the area it fills. The proxy
 * is an accessibility overlay above every window of the display, present only during a drag;
 * without that overlay a drag shows nothing until it ends. Main thread only.
 */
final class WindowFrameProxy {
    private static final String TAG = "MagicDeskFrames";

    private final WindowManager mWindows;
    private final Outline mView;

    private WindowFrameProxy(final WindowManager windows, final Outline view) {
        mWindows = windows;
        mView = view;
    }

    /** Shows the outline at window {@code bounds} on a display, or returns null without an overlay. */
    static WindowFrameProxy show(final int displayId, final Rect bounds) {
        final Context overlay = DesktopShortcutService.switcherContext(displayId);
        final WindowManager windows = overlay == null ? null : overlay.getSystemService(WindowManager.class);
        if (windows == null) return null;
        final WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        params.setFitInsetsTypes(0);
        params.setTitle("MagicDesk window outline");
        final Outline view = new Outline(overlay, bounds);
        try {
            windows.addView(view, params);
        } catch (RuntimeException error) {
            Log.w(TAG, "cannot show the window outline on display " + displayId, error);
            return null;
        }
        return new WindowFrameProxy(windows, view);
    }

    /**
     * Moves the proxy to window {@code bounds}, in display coordinates; a {@code snap} shows the
     * area a snap fills rather than the window.
     */
    void move(final Rect bounds, final boolean snap) {
        mView.setTarget(bounds, snap);
    }

    /**
     * Shows the window's {@code content}, drawn {@code scale} times its size, inside
     * {@code frame}'s border and below its {@code title} bar, which a resize shows from its start.
     */
    void setContent(final Bitmap title, final Bitmap content, final WindowFrameGeometry frame,
            final float scale) {
        mView.setContent(title, content, frame, scale);
    }

    void dismiss() {
        try {
            mWindows.removeViewImmediate(mView);
        } catch (RuntimeException error) {
            Log.w(TAG, "cannot remove the window outline", error);
        }
        mView.setContent(null, null, null, 1);
    }

    /** Draws the target in display coordinates; the overlay fills the display. */
    private static final class Outline extends View {
        /** Opacity of the content a moving window shows. */
        private static final int CONTENT_ALPHA = 0xE0;
        private final Rect mTarget = new Rect();
        private final RectF mShape = new RectF();
        private final RectF mContentArea = new RectF();
        private final RectF mContentImage = new RectF();
        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mTitle = new Paint();
        private final Paint mBackground = new Paint();
        private final Paint mImage = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final int[] mOrigin = new int[2];
        private final float mRadius;
        private boolean mSnap;
        private Bitmap mTitleBar;
        private Bitmap mContent;
        private WindowFrameGeometry mFrame;
        private float mScale = 1;

        Outline(final Context context, final Rect target) {
            super(context);
            final float density = context.getResources().getDisplayMetrics().density;
            mRadius = 8 * density;
            final int accent = UiAppearance.color(context, UiColor.ACCENT);
            mFill.setColor(accent);
            mFill.setAlpha(40);
            mStroke.setColor(accent);
            mStroke.setStyle(Paint.Style.STROKE);
            mStroke.setStrokeWidth(2 * density);
            mTitle.setColor(UiAppearance.color(context, UiColor.SURFACE_HIGH));
            mTitle.setAlpha(CONTENT_ALPHA);
            mBackground.setColor(UiAppearance.color(context, UiColor.SURFACE));
            mBackground.setAlpha(CONTENT_ALPHA);
            mImage.setAlpha(CONTENT_ALPHA);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            mTarget.set(target);
        }

        void setTarget(final Rect target, final boolean snap) {
            if (mTarget.equals(target) && mSnap == snap) return;
            mTarget.set(target);
            mSnap = snap;
            invalidate();
        }

        void setContent(final Bitmap title, final Bitmap content, final WindowFrameGeometry frame,
                final float scale) {
            mTitleBar = title;
            mContent = content;
            mFrame = frame;
            mScale = scale;
            invalidate();
        }

        @Override protected void onDraw(final Canvas canvas) {
            getLocationOnScreen(mOrigin);
            final float left = mTarget.left - mOrigin[0];
            final float top = mTarget.top - mOrigin[1];
            final float right = mTarget.right - mOrigin[0];
            final float bottom = mTarget.bottom - mOrigin[1];
            final float inset = mStroke.getStrokeWidth() / 2;
            if (mSnap || mContent == null || mFrame == null) {
                mShape.set(left + inset, top + inset, right - inset, bottom - inset);
                canvas.drawRoundRect(mShape, mRadius, mRadius, mFill);
                canvas.drawRoundRect(mShape, mRadius, mRadius, mStroke);
                return;
            }
            // The window as it will be: its title bar, and its content as the drag found it,
            // which fills a resized window from its top left.
            final float border = mFrame.border();
            mShape.set(left + border, top, right - border, bottom - border);
            mContentArea.set(mShape.left, Math.min(mShape.bottom, top + mFrame.title()),
                    mShape.right, mShape.bottom);
            canvas.drawRect(mShape.left, mShape.top, mShape.right, mContentArea.top, mTitle);
            if (mTitleBar != null) {
                canvas.save();
                canvas.clipRect(mShape.left, mShape.top, mShape.right, mContentArea.top);
                canvas.drawBitmap(mTitleBar, mShape.left, mShape.top, mImage);
                canvas.restore();
            }
            canvas.save();
            canvas.clipRect(mContentArea);
            canvas.drawRect(mContentArea, mBackground);
            mContentImage.set(mContentArea.left, mContentArea.top,
                    mContentArea.left + mContent.getWidth() * mScale,
                    mContentArea.top + mContent.getHeight() * mScale);
            canvas.drawBitmap(mContent, null, mContentImage, mImage);
            canvas.restore();
            mShape.inset(-inset, -inset);
            canvas.drawRect(mShape, mStroke);
        }
    }
}
