package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Deterministic window used only by the manually started desktop self-test. */
public class DesktopSelfTestActivity extends Activity {
    static final String EXTRA_DISPLAY_ID = "self_test_display_id";
    static final String EXTRA_TOKEN = "self_test_token";
    static final String EXTRA_ALLOW_DISPLAY_MOVE = "self_test_allow_display_move";
    static final String ACTION_SET_IMMERSIVE =
            BuildConfig.APPLICATION_ID + ".action.SELF_TEST_SET_IMMERSIVE";
    static final String ACTION_LAUNCH_CHILD =
            BuildConfig.APPLICATION_ID + ".action.SELF_TEST_LAUNCH_CHILD";
    static final String ACTION_RECREATE =
            BuildConfig.APPLICATION_ID + ".action.SELF_TEST_RECREATE";
    static final String ACTION_MOVE_TO_BACK =
            BuildConfig.APPLICATION_ID + ".action.SELF_TEST_MOVE_TO_BACK";
    static final String ACTION_FINISH =
            BuildConfig.APPLICATION_ID + ".action.SELF_TEST_FINISH";
    static final String EXTRA_CHILD_TOKEN = "self_test_child_token";
    private static final int CHILD_REQUEST_CODE = 1;
    static final String EXTRA_IMMERSIVE = "self_test_immersive";
    static final String EXTRA_TARGET_TOKEN = "self_test_target_token";
    static final String FIRST_FRAME_MARKER_FILE =
            "desktop-self-test-first-frame.txt";
    static final String TEXT_MARKER_FILE = "desktop-self-test-text.txt";
    static final String IMMERSIVE_MARKER_FILE =
            "desktop-self-test-immersive.txt";
    static final String IMMERSIVE_SURFACE_MARKER_FILE =
            "desktop-self-test-immersive-surface.txt";
    static final String WINDOW_MODE_MARKER_FILE =
            "desktop-self-test-window-mode.txt";
    static final String CHILD_RESULT_MARKER_FILE =
            "desktop-self-test-child-result.txt";
    private int mExpectedDisplayId = Display.INVALID_DISPLAY;
    private String mToken = "";
    private boolean mAllowDisplayMove;
    private boolean mCommandReceiverRegistered;
    private boolean mImmersiveEnabled;
    private DesktopSelfTestFixtureAppearance mAppearance =
            DesktopSelfTestFixtureAppearance.PRIMARY;
    private final BroadcastReceiver mCommandReceiver =
            new BroadcastReceiver() {
                @Override
                public void onReceive(
                        final Context context,
                        final Intent intent) {
                    if (intent == null || !mToken.equals(
                            intent.getStringExtra(EXTRA_TARGET_TOKEN))) {
                        return;
                    }
                    if (ACTION_SET_IMMERSIVE.equals(intent.getAction())) {
                        final boolean enabled = intent.getBooleanExtra(
                                EXTRA_IMMERSIVE, false);
                        applyImmersive(enabled);
                        recordImmersiveFrame(enabled);
                    } else if (ACTION_RECREATE.equals(intent.getAction())) {
                        recreate();
                    } else if (ACTION_MOVE_TO_BACK.equals(intent.getAction())) {
                        // An application minimizes itself, as a Linux client's host does.
                        moveTaskToBack(true);
                    } else if (ACTION_FINISH.equals(intent.getAction())) {
                        // An application closes itself, as its last Activity finishes.
                        finish();
                    } else if (ACTION_LAUNCH_CHILD.equals(intent.getAction())) {
                        // Exercise the app-owned ActivityStarter/result path,
                        // not MagicDesk's new-task launch gateway.
                        startActivityForResult(new Intent(
                                DesktopSelfTestActivity.this,
                                DesktopSelfTestActivity.class)
                                .putExtra(EXTRA_DISPLAY_ID, displayId())
                                .putExtra(EXTRA_TOKEN, intent.getStringExtra(
                                        EXTRA_CHILD_TOKEN)), CHILD_REQUEST_CODE);
                    }
                }
            };

    private static Intent command(Context context, String action, String token) {
        return new Intent(action).setPackage(context.getPackageName()).putExtra(EXTRA_TARGET_TOKEN, token);
    }

    static void requestRecreation(Context context, String token) {
        context.sendBroadcast(command(context, ACTION_RECREATE, token));
    }

    static void requestImmersive(Context context, String token, boolean enabled) {
        context.sendBroadcast(command(context, ACTION_SET_IMMERSIVE, token).putExtra(EXTRA_IMMERSIVE, enabled));
    }

    static void requestChild(Context context, String token, String childToken) {
        context.sendBroadcast(command(context, ACTION_LAUNCH_CHILD, token).putExtra(EXTRA_CHILD_TOKEN, childToken));
    }

    /** Has the fixture minimize itself, as an application that moves its task to the back does. */
    static void requestMoveToBack(Context context, String token) {
        context.sendBroadcast(command(context, ACTION_MOVE_TO_BACK, token));
    }

    /** Has the fixture finish its Activity, as an application that closes itself does. */
    static void requestFinish(Context context, String token) {
        context.sendBroadcast(command(context, ACTION_FINISH, token));
    }

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // The fixture never asks for a soft keyboard. On a large screen Android
        // still shows one for a focused editor when the window opens, whatever
        // showSoftInputOnFocus says, and it can cover the desktop under test.
        getWindow().setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        mExpectedDisplayId = getIntent().getIntExtra(
                EXTRA_DISPLAY_ID, Display.INVALID_DISPLAY);
        mAllowDisplayMove = getIntent().getBooleanExtra(
                EXTRA_ALLOW_DISPLAY_MOVE, false);
        mAppearance = DesktopSelfTestFixtureAppearance.from(getIntent());
        mToken = getIntent().getStringExtra(EXTRA_TOKEN);
        if (mToken == null) {
            mToken = "";
        }
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_TOKEN, mToken));

        final FrameLayout content = createContent();
        recordFirstFrame(content);
        setContentView(content);
        final IntentFilter commands = new IntentFilter(ACTION_SET_IMMERSIVE);
        commands.addAction(ACTION_LAUNCH_CHILD);
        commands.addAction(ACTION_RECREATE);
        commands.addAction(ACTION_MOVE_TO_BACK);
        commands.addAction(ACTION_FINISH);
        registerReceiver(mCommandReceiver, commands, Context.RECEIVER_NOT_EXPORTED);
        mCommandReceiverRegistered = true;
        finishIfMoved();
    }

    @Override
    protected void onDestroy() {
        if (mCommandReceiverRegistered) {
            unregisterReceiver(mCommandReceiver);
            mCommandReceiverRegistered = false;
        }
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(final Bundle outState) {
        outState.putBoolean(EXTRA_IMMERSIVE, mImmersiveEnabled);
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onRestoreInstanceState(final Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);
        if (savedInstanceState.getBoolean(EXTRA_IMMERSIVE, false)) {
            // Input-device changes can recreate the fixture after its first
            // fullscreen frame. Restore the request and the new client surface,
            // not just the task mode or a marker left by the previous instance.
            applyImmersive(true);
            recordImmersiveFrame(true);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        finishIfMoved();
    }

    @Override
    protected void onActivityResult(
            final int requestCode, final int resultCode, final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == CHILD_REQUEST_CODE) {
            writeMarker(CHILD_RESULT_MARKER_FILE,
                    mToken + "|" + displayId() + "|" + resultCode + "|"
                            + (data == null ? "" : data.getStringExtra(EXTRA_TOKEN)));
        }
    }

    private void finishIfMoved() {
        if (mAllowDisplayMove) {
            return;
        }
        final Display display = getDisplay();
        final int displayId = display == null
                ? Display.INVALID_DISPLAY : display.getDisplayId();
        if (mExpectedDisplayId <= Display.DEFAULT_DISPLAY
                || displayId == mExpectedDisplayId) {
            return;
        }
        finishAndRemoveTask();
        overridePendingTransition(0, 0);
    }

    private void applyImmersive(final boolean enabled) {
        mImmersiveEnabled = enabled;
        applyImmersiveBars(enabled);
        configureImmersiveWindow(enabled);
    }

    protected final boolean isImmersiveEnabled() {
        return mImmersiveEnabled;
    }

    protected final void applyImmersiveBars(final boolean enabled) {
        final WindowInsetsController controller =
                getWindow().getInsetsController();
        if (controller == null) {
            return;
        }
        if (enabled) {
            enterBrowserImmersiveMode(controller);
        } else {
            exitBrowserImmersiveMode(controller);
        }
    }

    protected void configureImmersiveWindow(final boolean enabled) {
        // Browser-shaped fixtures can reproduce their additional window relayout.
    }

    protected View immersiveInsetsView() {
        return getWindow().getDecorView();
    }

    private void enterBrowserImmersiveMode(
            final WindowInsetsController controller) {
        hideSystemBars(controller);
        immersiveInsetsView().setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    if (insets.isVisible(WindowInsets.Type.statusBars())) {
                        hideSystemBars(controller);
                    }
                    return view.onApplyWindowInsets(insets);
                });
    }

    private void exitBrowserImmersiveMode(
            final WindowInsetsController controller) {
        controller.show(WindowInsets.Type.systemBars());
        immersiveInsetsView().setOnApplyWindowInsetsListener(null);
    }

    private static void hideSystemBars(
            final WindowInsetsController controller) {
        controller.hide(WindowInsets.Type.systemBars());
        controller.setSystemBarsBehavior(
                WindowInsetsController
                        .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }

    protected void recordImmersiveFrame(final boolean enabled) {
        final android.view.View decor = getWindow().getDecorView();
        decor.requestApplyInsets();
        decor.getViewTreeObserver().addOnPreDrawListener(
                new ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        final ViewTreeObserver observer =
                                decor.getViewTreeObserver();
                        if (observer.isAlive()) {
                            observer.removeOnPreDrawListener(this);
                        }
                        writeMarker(IMMERSIVE_MARKER_FILE,
                                mToken + "|" + displayId() + "|" + enabled);
                        return true;
                    }
                });
        decor.invalidate();
    }

    protected final void recordWindowModeTransition(
            final boolean multiWindow) {
        writeMarker(WINDOW_MODE_MARKER_FILE,
                mToken + "|" + displayId() + "|"
                        + (multiWindow ? "freeform" : "fullscreen"));
    }

    protected FrameLayout createContent() {
        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(fixtureSurfaceColor());
        root.setFocusableInTouchMode(true);

        final EditText input = new EditText(this);
        // Panel-coverage probes must see the fixture surface, not a themed editor underline.
        input.setBackground(null);
        input.setGravity(Gravity.CENTER);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        input.setShowSoftInputOnFocus(false);
        input.setTextColor(Color.WHITE);
        input.setTextSize(22);
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(
                    final CharSequence text,
                    final int start,
                    final int count,
                    final int after) {
            }

            @Override
            public void onTextChanged(
                    final CharSequence text,
                    final int start,
                    final int before,
                    final int count) {
                if (count > 0) {
                    writeTextMarker(text.subSequence(start, start + count));
                }
            }

            @Override
            public void afterTextChanged(final Editable text) {
            }
        });
        final FrameLayout.LayoutParams inputLayout =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
        final int margin = DesktopSelfTestGeometry.FIXTURE_EDITOR_MARGIN_PX;
        inputLayout.setMargins(margin, margin, margin, margin);
        root.addView(input, inputLayout);
        // Keep a deterministic editor focused inside each fixture. The
        // desktop taskbar can focus a window, but it must not guess which
        // child view an application wants to receive keyboard input.
        input.requestFocus();
        return root;
    }

    protected final int fixtureSurfaceColor() {
        return mAppearance.color();
    }

    protected final void recordImmersiveSurfaceBounds(final Rect bounds) {
        if (bounds == null || bounds.isEmpty()) {
            return;
        }
        writeMarker(IMMERSIVE_SURFACE_MARKER_FILE,
                mToken + "|" + displayId() + "|"
                        + bounds.left + "|" + bounds.top + "|"
                        + bounds.right + "|" + bounds.bottom);
    }

    private void recordFirstFrame(final FrameLayout content) {
        content.getViewTreeObserver().addOnPreDrawListener(
                new ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        final ViewTreeObserver observer =
                                content.getViewTreeObserver();
                        if (observer.isAlive()) {
                            observer.removeOnPreDrawListener(this);
                        }
                        writeMarker(FIRST_FRAME_MARKER_FILE,
                                mToken + "|" + displayId() + "|"
                                        + (isInMultiWindowMode()
                                                ? "freeform" : "fullscreen"));
                        return true;
                    }
                });
    }

    private void writeTextMarker(final CharSequence inserted) {
        writeMarker(TEXT_MARKER_FILE,
                mToken + "|" + displayId() + "|" + inserted);
    }

    private int displayId() {
        final Display display = getDisplay();
        return display == null
                ? Display.INVALID_DISPLAY : display.getDisplayId();
    }

    private void writeMarker(final String fileName, final String value) {
        try (FileOutputStream output = openFileOutput(
                fileName, MODE_PRIVATE)) {
            output.write(value.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // The controller reports a missing marker as the input test failure.
        }
    }
}
