package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.Display;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import java.util.ArrayList;
import java.util.List;

/**
 * The frame of a Desktop window that MagicDesk frames: the frame task of a window root that
 * {@link ShellWindowFrames} creates. The application task sits above it in that root, inside the
 * frame. Its task is not focusable, so the application keeps input focus. Its window covers only
 * the title strip across the top of its task, and {@link WindowFrameEdges} adds the borders.
 *
 * <p>Only the shell service starts it. The window it frames is the Desktop window whose frame task
 * is this Activity's task; every control acts through the Desktop window catalog, the gateway that
 * the title strip and taskbar use. Dragging the title bar moves the window and dragging a border
 * resizes it: an outline follows the pointer and the window changes once, through Desktop's window
 * commands, when the drag ends. A move that ends at the top of the work area maximizes the window,
 * and one at its left or right edge snaps it to that half.
 *
 * <p>The theme of its display ({@link ShellWindowFrame}) places the controls and the title and
 * paints the active window's title bar and the others'; Desktop sizes the title bar and border
 * from it, and the shell sends them with the window's frame.
 */
public final class WindowFrameActivity extends Activity implements WindowFrameEdges.Host {
    /** The log tag of window frames; at DEBUG it traces the cursor each frame resolves. */
    static final String TAG = "MagicDeskFrames";
    /** Begins each cursor trace line, which ends with the previous and the new cursor type. */
    static final String POINTER_TRACE = "WindowFrame: update pointer icon from ";
    private static final String SCHEME = "magicdesk-window-frame";
    private static final String EXTRA_TITLE = "title";
    private static final String EXTRA_BORDER = "border";
    private static final String CLASS_NAME = WindowFrameActivity.class.getName();
    static final ComponentName COMPONENT = new ComponentName(BuildConfig.APPLICATION_ID, CLASS_NAME);
    /** Live frames, main thread only; a Desktop publishes its catalog to those on its display. */
    private static final List<WindowFrameActivity> LIVE = new ArrayList<>();
    /** How much of a moved window stays in the work area, so its title bar can be reached. */
    private static final int REACH_DP = 96;
    /** How close to an edge of the work area the pointer snaps a moving window. */
    private static final int SNAP_DP = 4;
    /** How much of the top of the title bar resizes the window. */
    private static final int TOP_ZONE_DP = 4;
    /** How close to a corner a border resizes both edges that meet there. */
    private static final int CORNER_DP = 20;
    /** The smallest application a resize leaves: Android's minimum for resizable tasks. */
    private static final int MIN_CONTENT_DP = 220;
    /** The widest capture of a window's content that a drag shows. */
    private static final int CAPTURE_MAX_WIDTH = 1600;
    private static final int DEFAULT_TITLE_DP = 36;
    /** The width of a title bar control, and the gap between the controls and the bar's edge. */
    private static final int BUTTON_DP = 40;
    private static final int CONTROLS_EDGE_DP = 4;
    /** The gap between the title and the edge of the bar where no controls are. */
    private static final int TITLE_EDGE_DP = 10;

    private final Runnable mChanged = this::refresh;
    private final Runnable mAppearanceChanged = this::applyAppearance;
    private DesktopUiFactory mUi;
    private TitleSurface mSurface;
    private FrameLayout mBar;
    private LinearLayout mLabel;
    private LinearLayout mControls;
    private ImageView mIcon;
    private TextView mTitle;
    private ImageButton mMinimize;
    private ImageButton mMaximize;
    private ImageButton mClose;
    /** The theme's frame, which places and paints the title bar. */
    private ShellWindowFrame mStyle;
    private WindowFrameEdges mEdges;
    private GestureDetector mGestures;
    private ShellTaskCatalog mTasks;
    private ShellTaskCatalog.Window mWindow;
    private WindowFrameGeometry mGeometry = WindowFrameGeometry.NONE;
    private int mDisplayId = Display.INVALID_DISPLAY;
    private int mTitleHeight;
    private boolean mMaximized;
    private Boolean mActive;
    private int mTouchSlop;
    /** The edges the current press resizes, or {@link WindowFrameDrag#MOVE}. */
    private int mPressEdges = WindowFrameDrag.MOVE;
    /** The cursor this frame last resolved for a hover. */
    private int mPointerType = PointerIcon.TYPE_ARROW;
    private Drag mDrag;

    /** A press on the frame, which moves or resizes the window once it leaves the touch slop. */
    private static final class Drag {
        final int taskId;
        final ShellBounds start;
        final int edges;
        final float x;
        final float y;
        boolean moving;
        WindowFrameProxy outline;
        TaskPreviewSession<Bitmap> capture;
        Rect target;
        WindowFrameDrag.Snap snap = WindowFrameDrag.Snap.NONE;
        /** The shared display edge under the pointer, where a release lets the window cross. */
        DisplayArrangement.Edge crossing;

        Drag(final int taskId, final ShellBounds start, final int edges, final float x, final float y) {
            this.taskId = taskId;
            this.start = start;
            this.edges = edges;
            this.x = x;
            this.y = y;
        }

        void dismiss() {
            if (capture != null) capture.close();
            if (outline != null) outline.dismiss();
            outline = null;
        }
    }

    /** The shell's request for a frame with {@code frame}'s title bar and border; each is a new task. */
    static Intent createIntent(final int displayId, final int appTaskId, final WindowFrameGeometry frame) {
        return new Intent()
                .setComponent(COMPONENT)
                .setData(Uri.parse(frameData(displayId, appTaskId)))
                .putExtra(EXTRA_TITLE, frame.title())
                .putExtra(EXTRA_BORDER, frame.border())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                        | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION);
    }

    /**
     * The data of a frame's intent, which names the application it frames. Android keeps it in
     * the frame task's base intent, without the extras.
     */
    static String frameData(final int displayId, final int appTaskId) {
        return SCHEME + ":" + displayId + "/" + appTaskId;
    }

    /**
     * The application that a frame on {@code displayId} whose intent has {@code data} was started
     * for, or -1 when that is no frame's data for the display.
     */
    static int framedTaskId(final String data, final int displayId) {
        final String prefix = SCHEME + ":" + displayId + "/";
        if (data == null || !data.startsWith(prefix)) return -1;
        try {
            final int appTaskId = Integer.parseInt(data.substring(prefix.length()));
            return appTaskId >= 0 ? appTaskId : -1;
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    /** Whether a task's flattened component is a window frame. */
    static boolean isFrameComponentName(final String componentName) {
        return (BuildConfig.APPLICATION_ID + "/" + CLASS_NAME).equals(componentName)
                || (BuildConfig.APPLICATION_ID + "/.WindowFrameActivity").equals(componentName);
    }

    /** Offers a Desktop's window catalog to the frames on its display. Main thread only. */
    static void publish(final int displayId, final ShellTaskCatalog catalog) {
        for (final WindowFrameActivity frame : new ArrayList<>(LIVE)) {
            if (frame.mDisplayId == displayId && frame.mTasks != catalog) frame.attach(catalog);
        }
    }

    @Override protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Display display = getDisplay();
        mDisplayId = display == null ? Display.INVALID_DISPLAY : display.getDisplayId();
        mUi = new DesktopUiFactory(this);
        mTouchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        // The application keeps focus; the frame task is not focusable either.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        getWindow().setGravity(Gravity.TOP);
        // Back belongs to the application, which has focus; the frame never finishes on Back.
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> { });
        mBar = new FrameLayout(this);
        mLabel = new LinearLayout(this);
        mLabel.setOrientation(LinearLayout.HORIZONTAL);
        mLabel.setGravity(Gravity.CENTER_VERTICAL);
        mIcon = new ImageView(this);
        mIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        final LinearLayout.LayoutParams icon = new LinearLayout.LayoutParams(mUi.dp(18), mUi.dp(18));
        icon.setMarginEnd(mUi.dp(8));
        mLabel.addView(mIcon, icon);
        mTitle = new TextView(this);
        mTitle.setTextSize(13);
        mTitle.setSingleLine(true);
        mTitle.setEllipsize(TextUtils.TruncateAt.END);
        mLabel.addView(mTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        mBar.addView(mLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mControls = new LinearLayout(this);
        mControls.setOrientation(LinearLayout.HORIZONTAL);
        mMinimize = button(R.string.action_minimize_window, ShellTaskCatalog.Action.MINIMIZE);
        mMaximize = button(R.string.action_maximize_window, ShellTaskCatalog.Action.MAXIMIZE);
        mClose = button(R.string.action_close_window, ShellTaskCatalog.Action.CLOSE);
        mBar.addView(mControls, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mSurface = new TitleSurface(this);
        mSurface.addView(mBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // A double tap on the title bar maximizes or restores the window.
        mGestures = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(final MotionEvent event) {
                return true;
            }

            @Override public boolean onDoubleTap(final MotionEvent event) {
                if (mPressEdges != WindowFrameDrag.MOVE) return false;
                cancelDrag();
                request(mMaximized ? ShellTaskCatalog.Action.UNMAXIMIZE
                        : ShellTaskCatalog.Action.MAXIMIZE);
                return true;
            }

            @Override public void onLongPress(final MotionEvent event) {
                if (mPressEdges != WindowFrameDrag.MOVE || event.isFromSource(InputDevice.SOURCE_MOUSE)) return;
                cancelDrag();
                showWindowMenu(event);
            }
        });
        setContentView(mSurface);
        mEdges = new WindowFrameEdges(this, this);
        mTitleHeight = -1;
        applyGeometry(intentGeometry(getIntent()));
        AppearanceStore.listen(mAppearanceChanged);
        applyAppearance();
        setActive(false);
        LIVE.add(this);
        attach(DesktopRuntimeBridge.shellTasks(mDisplayId));
        // The borders are panels of the title bar window, which needs its token first.
        getWindow().getDecorView().post(this::layoutEdges);
    }

    @Override protected void onStart() {
        super.onStart();
        if (mTasks == null || mTasks.closed()) attach(DesktopRuntimeBridge.shellTasks(mDisplayId));
    }

    @Override public void onConfigurationChanged(final Configuration configuration) {
        super.onConfigurationChanged(configuration);
        layoutEdges();
    }

    @Override protected void onDestroy() {
        AppearanceStore.unlisten(mAppearanceChanged);
        cancelDrag();
        mEdges.remove();
        LIVE.remove(this);
        attach(null);
        super.onDestroy();
    }

    /** The frame the shell started this frame with, or the default title bar without a border. */
    private WindowFrameGeometry intentGeometry(final Intent intent) {
        final int title = intent.getIntExtra(EXTRA_TITLE, -1);
        final int border = intent.getIntExtra(EXTRA_BORDER, 0);
        return title > 0 && border >= 0 ? new WindowFrameGeometry(title, border)
                : new WindowFrameGeometry(mUi.dp(DEFAULT_TITLE_DP), 0);
    }

    // Pointer input on the title bar and borders.

    @Override public void onFrameTouch(final MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            request(ShellTaskCatalog.Action.ACTIVATE);
            // A secondary click on the frame opens the window's menu.
            if (event.isFromSource(InputDevice.SOURCE_MOUSE)
                    && event.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) {
                cancelDrag();
                showWindowMenu(event);
                return;
            }
        }
        drag(event);
        mGestures.onTouchEvent(event);
    }

    private void showWindowMenu(final MotionEvent event) {
        if (mWindow != null) {
            DesktopRuntimeBridge.showWindowMenu(mDisplayId, mWindow.task().taskId(),
                    event.getRawX(), event.getRawY());
        }
    }

    @Override public PointerIcon pointerIcon(final MotionEvent event, final int pointerIndex) {
        final int type = switch (edgesAt(event.getRawX(pointerIndex), event.getRawY(pointerIndex))) {
            case WindowFrameDrag.LEFT, WindowFrameDrag.RIGHT -> PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW;
            case WindowFrameDrag.TOP, WindowFrameDrag.BOTTOM -> PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW;
            case WindowFrameDrag.TOP | WindowFrameDrag.LEFT, WindowFrameDrag.BOTTOM | WindowFrameDrag.RIGHT ->
                    PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW;
            case WindowFrameDrag.TOP | WindowFrameDrag.RIGHT, WindowFrameDrag.BOTTOM | WindowFrameDrag.LEFT ->
                    PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW;
            default -> PointerIcon.TYPE_NULL;
        };
        tracePointerType(type == PointerIcon.TYPE_NULL ? PointerIcon.TYPE_ARROW : type);
        return type == PointerIcon.TYPE_NULL ? null : PointerIcon.getSystemIcon(this, type);
    }

    /**
     * Traces the cursor this frame resolves for a hover while {@link #TAG} logs DEBUG, as
     * WMShell's DESKTOP_MODE ProtoLog traces the cursor of Android's caption; the self-test's
     * cursor probe enables and reads either.
     */
    private void tracePointerType(final int type) {
        final int previous = mPointerType;
        mPointerType = type;
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, POINTER_TRACE + previous + " to " + type);
        }
    }

    /** The edges a press at display coordinates ({@code x}, {@code y}) resizes, or MOVE. */
    private int edgesAt(final float x, final float y) {
        final int border = mGeometry.border();
        if (border <= 0 || mMaximized) return WindowFrameDrag.MOVE;
        final ShellBounds window = windowBounds();
        return window == null ? WindowFrameDrag.MOVE : WindowFrameDrag.edgesAt(window,
                Math.round(x), Math.round(y), border, mUi.dp(TOP_ZONE_DP), mUi.dp(CORNER_DP));
    }

    private void drag(final MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> beginDrag(event);
            case MotionEvent.ACTION_MOVE -> continueDrag(event);
            case MotionEvent.ACTION_UP -> {
                // The release can be past the last move; the window goes where it was released.
                if (mDrag != null && mDrag.moving) track(mDrag, event);
                endDrag();
            }
            case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancelDrag();
            default -> { }
        }
    }

    private void beginDrag(final MotionEvent event) {
        cancelDrag();
        WindowEdgeDrag.clear();
        mPressEdges = edgesAt(event.getRawX(), event.getRawY());
        // A maximized window stays in place; a mouse drags with its primary button.
        if (mWindow == null || mMaximized || event.isFromSource(InputDevice.SOURCE_MOUSE)
                && !event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)) {
            return;
        }
        final ShellBounds window = windowBounds();
        if (window == null) return;
        mDrag = new Drag(mWindow.task().taskId(), window, mPressEdges, event.getRawX(), event.getRawY());
    }

    private void continueDrag(final MotionEvent event) {
        final Drag drag = mDrag;
        if (drag == null) return;
        final float dx = event.getRawX() - drag.x;
        final float dy = event.getRawY() - drag.y;
        if (!drag.moving) {
            if (dx * dx + dy * dy < (float) mTouchSlop * mTouchSlop) return;
            drag.moving = true;
            drag.outline = WindowFrameProxy.show(mDisplayId, rect(drag.start));
            captureContent(drag);
        }
        track(drag, event);
    }

    /** Shows the window, its title bar and captured content, in the drag's outline. */
    private void captureContent(final Drag drag) {
        final WindowFrameGeometry frame = mGeometry;
        final int width = drag.start.width() - 2 * frame.border();
        if (drag.outline == null || width <= 0) return;
        final Bitmap title = titleBarImage();
        final TaskPreviewSession<Bitmap> session = new TaskPreviewSession<>();
        drag.capture = session;
        TaskThumbnails.load(session, List.of(drag.taskId), Math.min(width, CAPTURE_MAX_WIDTH), 0,
                (taskId, content) -> runOnUiThread(() -> {
                    if (session.isOpen() && drag.outline != null && content.getWidth() > 0) {
                        drag.outline.setContent(title, content, frame, (float) width / content.getWidth());
                    }
                }));
    }

    /** The title bar as drawn now, or null while it has no size. */
    private Bitmap titleBarImage() {
        if (mBar.getWidth() <= 0 || mBar.getHeight() <= 0) return null;
        final Bitmap image = Bitmap.createBitmap(mBar.getWidth(), mBar.getHeight(), Bitmap.Config.ARGB_8888);
        mBar.draw(new Canvas(image));
        return image;
    }

    /** Where the window goes, and the outline that shows it, with the pointer at {@code event}. */
    private void track(final Drag drag, final MotionEvent event) {
        final int dx = Math.round(event.getRawX() - drag.x);
        final int dy = Math.round(event.getRawY() - drag.y);
        final Rect work = workArea();
        final ShellBounds area = new ShellBounds(work.left, work.top, work.right, work.bottom);
        final int border = mGeometry.border();
        final int content = mUi.dp(MIN_CONTENT_DP);
        drag.target = rect(WindowFrameDrag.bounds(drag.start, drag.edges, dx, dy, area,
                content + 2 * border, mGeometry.title() + content + border, mUi.dp(REACH_DP)));
        drag.snap = WindowFrameDrag.snap(drag.edges, Math.round(event.getRawX()),
                Math.round(event.getRawY()), area, mUi.dp(SNAP_DP));
        // At an edge shared with another display the pointer crosses instead of snapping.
        drag.crossing = drag.edges == WindowFrameDrag.MOVE ? WindowEdgeDrag.crossingEdge(mDisplayId,
                Math.round(event.getRawX()), Math.round(event.getRawY())) : null;
        if (drag.crossing != null) drag.snap = WindowFrameDrag.Snap.NONE;
        if (drag.outline != null) drag.outline.move(switch (drag.snap) {
            case LEFT -> NativeWindowBoundsController.snappedBounds(work, true, 0);
            case RIGHT -> NativeWindowBoundsController.snappedBounds(work, false, 0);
            case MAXIMIZE -> work;
            case NONE -> drag.target;
        }, drag.snap != WindowFrameDrag.Snap.NONE);
    }

    /** Moves the window where the drag left it; the outline stays until the window is there. */
    private void endDrag() {
        final Drag drag = mDrag;
        mDrag = null;
        if (drag == null) return;
        if (!drag.moving || drag.target == null) {
            drag.dismiss();
            return;
        }
        switch (drag.snap) {
            case LEFT -> MagicDeskRuntime.arrangeTask(mDisplayId, drag.taskId, DesktopWindowAction.SNAP_LEFT);
            case RIGHT -> MagicDeskRuntime.arrangeTask(mDisplayId, drag.taskId, DesktopWindowAction.SNAP_RIGHT);
            case MAXIMIZE -> request(ShellTaskCatalog.Action.MAXIMIZE);
            case NONE -> {
                if (drag.crossing != null) {
                    // The next hover on that edge crosses and carries this window along.
                    final Rect window = drag.target;
                    WindowEdgeDrag.released(new WindowEdgeDrag.Released(mDisplayId, drag.taskId, drag.crossing,
                            new WindowEdgeHandoff.Window(drag.taskId, window.left, window.top,
                                    window.right, window.bottom)));
                }
                MagicDeskRuntime.setWindowBounds(mDisplayId, drag.taskId, drag.target,
                        result -> runOnUiThread(drag::dismiss));
                return;
            }
        }
        drag.dismiss();
    }

    private void cancelDrag() {
        final Drag drag = mDrag;
        mDrag = null;
        if (drag != null) drag.dismiss();
    }

    /** This frame task's bounds, the window's outer bounds, or null while it has none. */
    private ShellBounds windowBounds() {
        final Rect bounds = getWindowManager().getCurrentWindowMetrics().getBounds();
        return bounds.isEmpty() ? null
                : new ShellBounds(bounds.left, bounds.top, bounds.right, bounds.bottom);
    }

    /** The Desktop's work area, or this display's bounds while the Desktop cannot say. */
    private Rect workArea() {
        final Rect work = DesktopRuntimeBridge.getDesktopWorkAreaBounds(mDisplayId);
        return work != null && !work.isEmpty() ? work
                : getWindowManager().getMaximumWindowMetrics().getBounds();
    }

    private static Rect rect(final ShellBounds bounds) {
        return new Rect(bounds.left(), bounds.top(), bounds.right(), bounds.bottom());
    }

    // The window this frame shows.

    /** A title bar control; {@link #paintBar()} gives it its symbol and color. */
    private ImageButton button(final int description, final ShellTaskCatalog.Action action) {
        final ImageButton button = mUi.taskbarIconButton(R.drawable.ic_close, description, true);
        button.setOnClickListener(view -> request(button == mMaximize && mMaximized
                ? ShellTaskCatalog.Action.UNMAXIMIZE : action));
        return button;
    }

    /** Follows the theme of this frame's display. */
    private void applyAppearance() {
        if (isDestroyed()) return;
        final ShellWindowFrame style = AppearanceStore.current(this).windowFrame();
        if (!style.equals(mStyle)) {
            mStyle = style;
            arrangeBar(style);
        }
        paintBar();
    }

    /**
     * Puts the controls on the theme's side, close first at the start and last at the end, and
     * the title at its alignment, clear of the controls.
     */
    private void arrangeBar(final ShellWindowFrame style) {
        final WindowTitleLayout layout = WindowTitleLayout.of(style,
                mUi.dp(3 * BUTTON_DP + 2 * CONTROLS_EDGE_DP), 0, mUi.dp(TITLE_EDGE_DP));
        mControls.removeAllViews();
        final ImageButton[] order = layout.controlsAtStart()
                ? new ImageButton[] {mClose, mMinimize, mMaximize}
                : new ImageButton[] {mMinimize, mMaximize, mClose};
        for (final ImageButton button : order) {
            mControls.addView(button, new LinearLayout.LayoutParams(
                    mUi.dp(BUTTON_DP), ViewGroup.LayoutParams.MATCH_PARENT));
        }
        final FrameLayout.LayoutParams controls = (FrameLayout.LayoutParams) mControls.getLayoutParams();
        controls.gravity = (layout.controlsAtStart() ? Gravity.START : Gravity.END) | Gravity.CENTER_VERTICAL;
        mControls.setLayoutParams(controls);
        mControls.setPaddingRelative(layout.controlsAtStart() ? mUi.dp(CONTROLS_EDGE_DP) : 0, 0,
                layout.controlsAtStart() ? 0 : mUi.dp(CONTROLS_EDGE_DP), 0);
        mIcon.setVisibility(layout.icon() ? View.VISIBLE : View.GONE);
        mTitle.setGravity(Gravity.CENTER_VERTICAL | switch (layout.title()) {
            case START -> Gravity.START;
            case CENTER -> Gravity.CENTER_HORIZONTAL;
            case END -> Gravity.END;
        });
        mLabel.setPaddingRelative(layout.paddingStart(), 0, layout.paddingEnd(), 0);
    }

    /**
     * Paints the title bar as the active window's or another's: its fill, rounded at the top
     * corners of a floating window, and its title and controls.
     */
    private void paintBar() {
        if (mStyle == null) return;
        final ShellWindowFrame.Paint paint = mStyle.paint(Boolean.TRUE.equals(mActive));
        final float radius = mMaximized ? 0 : mUi.dp(mStyle.radiusDp());
        final GradientDrawable fill = new GradientDrawable();
        fill.setColor(UiAppearance.color(this, paint.fill()));
        fill.setCornerRadii(new float[] {radius, radius, radius, radius, 0, 0, 0, 0});
        mBar.setBackground(fill);
        UiAppearance.text(mTitle, paint.content());
        paintControl(mMinimize, R.drawable.ic_window_minimize, paint.content());
        paintControl(mMaximize, mMaximized ? R.drawable.ic_window_restore
                : R.drawable.ic_window_maximize, paint.content());
        paintControl(mClose, R.drawable.ic_close, paint.content());
        mSurface.invalidate();
    }

    /** A control takes the title bar's content color in every state, whatever its theme style. */
    private static void paintControl(final ImageButton button, final int icon, final UiColor content) {
        UiAppearance.icon(button, icon, content);
        UiAppearance.componentContent(button, content);
    }

    /** The rounding of the title bar's top corners, which the borders beside it leave clear. */
    private int cornerRadius() {
        return mStyle == null || mMaximized ? 0 : mUi.dp(mStyle.radiusDp());
    }

    private void attach(final ShellTaskCatalog tasks) {
        if (mTasks != null) mTasks.unlisten(mChanged);
        mTasks = tasks;
        mWindow = null;
        if (tasks != null && !tasks.closed()) tasks.listen(mChanged);
        refresh();
    }

    private void request(final ShellTaskCatalog.Action action) {
        if (mTasks != null && mWindow != null) mTasks.request(mWindow.id(), action);
    }

    private void refresh() {
        if (isDestroyed()) return;
        mWindow = mTasks != null && mTasks.available() ? find(mTasks.snapshot(), getTaskId()) : null;
        if (mWindow == null) return;
        final ShellTaskCatalog.Task task = mWindow.task();
        mTitle.setText(task.title());
        mBar.setContentDescription(task.title());
        final AppItem app = DesktopRuntimeBridge.shellTaskApplication(mDisplayId, task.taskId());
        if (app != null) UiApplicationIcon.bind(mIcon, app, UiColor.TEXT);
        else mIcon.setImageDrawable(null);
        if (mMaximized != task.maximized()) {
            mMaximized = task.maximized();
            mMaximize.setContentDescription(getString(mMaximized
                    ? R.string.action_restore_window : R.string.action_maximize_window));
            mMaximize.setTooltipText(mMaximize.getContentDescription());
            paintBar();
        }
        setActive(task.active());
        applyGeometry(task.frame());
        publishControls(task);
    }

    /**
     * Publishes this window's title bar controls to the automation view of its display's
     * Desktop, under ids that name the window's task. A Desktop that starts again receives
     * them on its next catalog.
     */
    private void publishControls(final ShellTaskCatalog.Task task) {
        final String prefix = "window_frame.task." + task.taskId() + ".";
        publishControl(mMinimize, prefix + "minimize", task);
        publishControl(mMaximize, prefix + (mMaximized ? "restore" : "maximize"), task);
        publishControl(mClose, prefix + "close", task);
    }

    private void publishControl(final ImageButton control, final String id,
            final ShellTaskCatalog.Task task) {
        DesktopRuntimeBridge.registerAutomationUiElement(mDisplayId, control, id, "button",
                control.getContentDescription(), task.appId(), task.taskId());
    }

    /**
     * Shows {@code frame}'s title bar and border. A maximized window whose controls the title
     * strip hosts has neither; the application then covers this frame, which keeps its last
     * title bar height.
     */
    private void applyGeometry(final WindowFrameGeometry frame) {
        if (frame == null || frame.equals(mGeometry) && mTitleHeight >= 0) return;
        mGeometry = frame;
        if (frame.title() > 0 && frame.title() != mTitleHeight) {
            mTitleHeight = frame.title();
            getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, mTitleHeight);
        }
        // The title bar spans the application; the border beside it is part of the borders.
        final FrameLayout.LayoutParams bar = (FrameLayout.LayoutParams) mBar.getLayoutParams();
        if (bar.leftMargin != frame.border() || bar.rightMargin != frame.border()) {
            bar.leftMargin = frame.border();
            bar.rightMargin = frame.border();
            mBar.setLayoutParams(bar);
        }
        mSurface.invalidate();
        layoutEdges();
    }

    private void layoutEdges() {
        if (isDestroyed()) return;
        final ShellBounds window = windowBounds();
        if (window == null) {
            mEdges.remove();
            return;
        }
        mEdges.layout(window.width(), window.height(), Math.max(0, mTitleHeight), mGeometry.border());
    }

    private void setActive(final boolean active) {
        if (Boolean.valueOf(active).equals(mActive)) return;
        mActive = active;
        paintBar();
        mEdges.setActive(active);
    }

    private static ShellTaskCatalog.Window find(final List<ShellTaskCatalog.Window> windows,
            final int frameTaskId) {
        for (final ShellTaskCatalog.Window window : windows) {
            if (window.task().frameTaskId() == frameTaskId) return window;
        }
        return null;
    }

    /**
     * The title bar window: the title bar over the application, and the borders beside it.
     * Presses on its borders or along its top resize the window, even over the buttons.
     */
    private final class TitleSurface extends FrameLayout {
        private final Paint mShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mOutline;

        TitleSurface(final Context context) {
            super(context);
            mOutline = WindowFrameEdges.outlinePaint(context);
            setWillNotDraw(false);
        }

        @Override public boolean onInterceptTouchEvent(final MotionEvent event) {
            return event.getActionMasked() == MotionEvent.ACTION_DOWN
                    && edgesAt(event.getRawX(), event.getRawY()) != WindowFrameDrag.MOVE;
        }

        @Override public boolean onTouchEvent(final MotionEvent event) {
            onFrameTouch(event);
            return true;
        }

        @Override public PointerIcon onResolvePointerIcon(final MotionEvent event, final int pointerIndex) {
            final PointerIcon icon = pointerIcon(event, pointerIndex);
            return icon != null ? icon : super.onResolvePointerIcon(event, pointerIndex);
        }

        @Override protected void onDraw(final Canvas canvas) {
            final int border = mGeometry.border();
            if (border <= 0) return;
            final boolean active = Boolean.TRUE.equals(mActive);
            final int width = getWidth();
            final int height = getHeight();
            // The rounded corners of the title bar have no straight edge to shade.
            final int top = Math.min(height, cornerRadius());
            WindowFrameEdges.paintSide(canvas, mShadow, mOutline, border, 0, top, height, active);
            WindowFrameEdges.paintSide(canvas, mShadow, mOutline, width - border, width, top, height, active);
        }
    }
}
