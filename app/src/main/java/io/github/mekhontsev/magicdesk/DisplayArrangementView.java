package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.Map;

/** Drag-to-arrange editor: each live display is a rectangle in the shared arrangement plane. */
final class DisplayArrangementView extends View {
    private final Map<String, String> mLabels;
    private DisplayArrangement mArrangement;
    private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float mDensity;
    private float mScale = 1f;
    private float mOffsetX;
    private float mOffsetY;
    private String mDragging;
    private float mDragStartX;
    private float mDragStartY;
    private float mDragDeltaX;
    private float mDragDeltaY;
    private boolean mFrameFrozen;

    DisplayArrangementView(final Context context, final DisplayArrangement arrangement,
            final Map<String, String> labels) {
        super(context);
        mArrangement = arrangement;
        mLabels = labels;
        mDensity = context.getResources().getDisplayMetrics().density;
        mStroke.setStyle(Paint.Style.STROKE);
        mStroke.setStrokeWidth(2 * mDensity);
        mText.setTextAlign(Paint.Align.CENTER);
        mText.setTextSize(13 * mDensity);
        setMinimumHeight((int) (220 * mDensity));
    }

    DisplayArrangement arrangement() {
        return mArrangement;
    }

    @Override
    protected void onDraw(final Canvas canvas) {
        if (!mFrameFrozen) updateFrame();
        for (final DisplayArrangement.Screen screen : mArrangement.screens()) {
            final boolean dragging = screen.key().equals(mDragging);
            final RectF rect = rect(screen);
            if (dragging) rect.offset(mDragDeltaX, mDragDeltaY);
            mFill.setColor(UiAppearance.color(getContext(),
                    dragging ? UiColor.ACCENT_CONTAINER : UiColor.SURFACE_HIGH));
            mStroke.setColor(UiAppearance.color(getContext(), dragging ? UiColor.ACCENT : UiColor.OUTLINE));
            mText.setColor(UiAppearance.color(getContext(),
                    dragging ? UiColor.ON_ACCENT_CONTAINER : UiColor.TEXT));
            final float radius = 6 * mDensity;
            canvas.drawRoundRect(rect, radius, radius, mFill);
            canvas.drawRoundRect(rect, radius, radius, mStroke);
            final String label = mLabels.getOrDefault(screen.key(), screen.key());
            final String size = screen.width() + " × " + screen.height();
            final float centerY = rect.centerY();
            canvas.drawText(ellipsize(label, rect.width() - 8 * mDensity), rect.centerX(), centerY, mText);
            canvas.drawText(size, rect.centerX(), centerY + mText.getTextSize() * 1.3f, mText);
        }
    }

    /** Fits the whole arrangement with padding; frozen while dragging so the plane does not jump. */
    private void updateFrame() {
        int left = Integer.MAX_VALUE, top = Integer.MAX_VALUE;
        int right = Integer.MIN_VALUE, bottom = Integer.MIN_VALUE;
        for (final DisplayArrangement.Screen screen : mArrangement.screens()) {
            left = Math.min(left, screen.x());
            top = Math.min(top, screen.y());
            right = Math.max(right, screen.right());
            bottom = Math.max(bottom, screen.bottom());
        }
        if (left == Integer.MAX_VALUE) return;
        // Leave room for one more display width around the plane so the user can drag outward.
        final float pad = 24 * mDensity;
        final float spanX = (right - left) * 1.6f;
        final float spanY = (bottom - top) * 1.6f;
        mScale = Math.min((getWidth() - 2 * pad) / spanX, (getHeight() - 2 * pad) / spanY);
        mOffsetX = getWidth() / 2f - (left + right) / 2f * mScale;
        mOffsetY = getHeight() / 2f - (top + bottom) / 2f * mScale;
    }

    private RectF rect(final DisplayArrangement.Screen screen) {
        return new RectF(mOffsetX + screen.x() * mScale, mOffsetY + screen.y() * mScale,
                mOffsetX + screen.right() * mScale, mOffsetY + screen.bottom() * mScale);
    }

    @Override
    public boolean onTouchEvent(final MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                mDragging = null;
                for (final DisplayArrangement.Screen screen : mArrangement.screens()) {
                    if (rect(screen).contains(event.getX(), event.getY())) mDragging = screen.key();
                }
                if (mDragging == null || mArrangement.screens().size() < 2) {
                    mDragging = null;
                    return false;
                }
                getParent().requestDisallowInterceptTouchEvent(true);
                mFrameFrozen = true;
                mDragStartX = event.getX();
                mDragStartY = event.getY();
                mDragDeltaX = 0;
                mDragDeltaY = 0;
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (mDragging == null) return false;
                mDragDeltaX = event.getX() - mDragStartX;
                mDragDeltaY = event.getY() - mDragStartY;
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mDragging == null) return false;
                final DisplayArrangement.Screen screen = mArrangement.screen(mDragging);
                final int proposedX = screen.x() + Math.round(mDragDeltaX / mScale);
                final int proposedY = screen.y() + Math.round(mDragDeltaY / mScale);
                // Snap edges that land within 16 dp on screen.
                final int snap = Math.round(16 * mDensity / mScale);
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    mArrangement = mArrangement.place(mDragging, proposedX, proposedY, snap);
                }
                mDragging = null;
                mFrameFrozen = false;
                invalidate();
                return true;
            }
            default -> {
                return mDragging != null;
            }
        }
    }

    private String ellipsize(final String value, final float width) {
        if (mText.measureText(value) <= width) return value;
        String text = value;
        while (text.length() > 1 && mText.measureText(text + "…") > width) {
            text = text.substring(0, text.length() - 1);
        }
        return text + "…";
    }
}
