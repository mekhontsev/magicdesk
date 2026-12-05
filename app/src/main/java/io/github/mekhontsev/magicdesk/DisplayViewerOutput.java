package io.github.mekhontsev.magicdesk;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Color;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.KeyEvent;
import android.view.WindowInsets;
import android.widget.FrameLayout;

/** Fullscreen output for displays which can present content but cannot host the Viewer task. */
final class DisplayViewerOutput extends Presentation implements DisplayPresentations.Listener {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final DisplayPresentations.Session session;
    private FrameLayout frame;
    private DisplayViewerContent content;

    private DisplayViewerOutput(Context context, Display display, DisplayPresentations.Session session) {
        super(context, display);
        this.session = session;
    }

    static void onLaunchFailure(Context context, DisplayPresentations.Session session, Throwable error) {
        recover(context, session, error, false);
    }

    static void misplaced(Context context, DisplayPresentations.Session session) {
        recover(context, session, new IllegalStateException("Android placed the Viewer on another display"), true);
    }

    private static void recover(Context context, DisplayPresentations.Session session, Throwable error,
            boolean misplaced) {
        if (session.closed || session.presentationWindow || session.listener != null) return;
        if (!session.outputAttachment || !session.fullscreen || session.output.isBuiltIn()
                || !misplaced && !(error instanceof DisplayActivityDeniedException)) {
            reject(session, error);
            return;
        }
        // Only a placement rejection can select another window type. Recheck both
        // exact identities and the content policy before exposing a new surface.
        final Context app = context.getApplicationContext();
        TaskCommandQueue.execute(() -> {
            try {
                final var catalog = DesktopDisplayCatalog.read();
                final var source = session.source;
                final DesktopDisplayInfo output = DesktopDisplayCatalog.require(catalog, session.output.id, session.output.uniqueId);
                DesktopDisplayCatalog.require(catalog, source.id, source.uniqueId).requirePresentationOutput(output);
                final var manager = app.getSystemService(DisplayManager.class);
                for (Display display : manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
                    if (display.getDisplayId() != output.id) continue;
                    MAIN.post(() -> {
                        if (session.closed || session.presentationWindow || session.listener != null) return;
                        if (!session.fullscreen || !session.source.uniqueId.equals(source.uniqueId)
                                || !display.isValid()) { reject(session, error); return; }
                        try {
                            session.presentationWindow = true;
                            new DisplayViewerOutput(app, display, session).open();
                        } catch (RuntimeException failure) {
                            failure.addSuppressed(error);
                            reject(session, failure);
                        }
                    });
                    return;
                }
                postFailure(session, error);
            } catch (Exception failure) {
                failure.addSuppressed(error);
                postFailure(session, failure);
            }
        });
    }

    private static void postFailure(DisplayPresentations.Session session, Throwable error) {
        MAIN.post(() -> {
            if (session.listener == null && !session.presentationWindow) reject(session, error);
        });
    }

    private static void reject(DisplayPresentations.Session session, Throwable error) {
        DisplayPresentations.failed(session, error);
        if (!session.closed) DisplayPresentations.detach(session);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        frame = new FrameLayout(getContext());
        frame.setBackgroundColor(Color.BLACK);
        setContentView(frame);
        getWindow().setTitle("MagicDesk Viewer " + session.id);
        getWindow().setDecorFitsSystemWindows(false);
        var controller = getWindow().getInsetsController();
        if (controller != null) controller.hide(WindowInsets.Type.systemBars());
    }

    private void open() {
        // Dialog.onStart precedes WindowManager admission. Acquire resources
        // only after show() returns, so a rejected window leaves no listener.
        show();
        try {
            session.listener = this;
            DisplayPresentations.visibilityChanged(session, true);
            content = new DisplayViewerContent(frame);
            changed();
        } catch (RuntimeException error) {
            DisplayPresentations.failed(session, error);
            dismiss();
            throw error;
        }
    }

    @Override public void changed() {
        if (session.closed) dismiss();
        else if (content != null) content.bind(session);
    }

    @Override public void show(BuiltInWindowLauncher.Callback completion) {
        completion.onComplete(isShowing() && !session.closed ? null
                : new IllegalStateException("Presentation is no longer visible"));
    }

    @Override public void detach(BuiltInWindowLauncher.Callback completion) {
        if (content == null) completion.onComplete(null);
        else content.detach(completion);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return content != null && content.key(event, null) || super.dispatchKeyEvent(event);
    }

    @Override protected void onStop() {
        if (session.listener == this) {
            session.listener = null;
            DisplayPresentations.visibilityChanged(session, false);
            if (!session.closed) DisplayPresentations.detach(session);
        }
        if (content != null) { content.close(); content = null; }
        super.onStop();
    }
}
