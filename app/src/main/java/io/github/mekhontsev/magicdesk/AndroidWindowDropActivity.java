package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager.LayoutParams;
import android.widget.ImageView;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Android requires a real application window on the source display for a global drag.
 * The activity stays behind the selected task. Only its non-focusing presentation
 * participates in the drag, and the task observer never grants it input or frames. */
public final class AndroidWindowDropActivity extends Activity {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String OWNER = "windowOwner";
    private Presentation presentation;
    private AndroidWindowDrag drag;

    static Intent intent(Context context, IBinder owner) {
        Bundle extras = new Bundle();
        extras.putBinder(OWNER, owner);
        return new Intent(context, AndroidWindowDropActivity.class).putExtras(extras)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS | Intent.FLAG_ACTIVITY_NO_ANIMATION);
    }

    // Only the original app process can receive its own Binder back as a local Ticket.
    // No registry keyed by a reusable display number and no guest-supplied extras.
    static final class Ticket extends Binder {
        private Runnable start;
        private int displayId, task = -1;
        private AndroidWindowDrag drag;
        private AndroidWindowDropActivity receiver;

        synchronized void prepare(int id, AndroidWindowDrag drag, Handler worker, Runnable next) {
            displayId = id;
            this.drag = drag;
            start = () -> worker.post(next);
            // EVENT_WAIT: a missing receiver disables export only; the app can still start.
            MAIN.postDelayed(expiry, 3000);
        }

        private final Runnable expiry = this::unavailable;

        synchronized void unavailable() {
            if (start == null) return;
            MAIN.removeCallbacks(expiry);
            start.run();
            start = null;
            drag = null;
        }

        synchronized boolean owns(int id) { return task >= 0 && task == id; }

        synchronized boolean attach(AndroidWindowDropActivity activity) {
            Display display = activity.getDisplay();
            if (start == null || display == null || display.getDisplayId() != displayId
                    || (display.getFlags() & Display.FLAG_PRIVATE) == 0) return false;
            task = activity.getTaskId();
            receiver = activity;
            try { activity.install(display, drag); }
            catch (RuntimeException error) {
                android.util.Log.w("AndroidWindows", "No private drag target", error);
                return false;
            } finally { unavailable(); }
            return true;
        }

        void close() {
            AndroidWindowDropActivity activity;
            synchronized (this) {
                MAIN.removeCallbacks(expiry);
                start = null;
                drag = null;
                activity = receiver;
                receiver = null;
            }
            if (activity == null) return;
            if (Looper.myLooper() == MAIN.getLooper()) { activity.retire(); return; }
            // The shell's transition barrier must follow removal of this
            // separate window, not race an asynchronous Dialog.dismiss().
            var removed = new CountDownLatch(1);
            MAIN.post(() -> {
                try { activity.retire(); }
                finally { removed.countDown(); }
            });
            try {
                // EVENT_WAIT: a stalled UI falls back to display-owned cleanup.
                if (!removed.await(3000, TimeUnit.MILLISECONDS))
                    android.util.Log.w("AndroidWindows", "Drag receiver removal still pending");
            } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        var extras = getIntent().getExtras();
        if (extras == null || !(extras.getBinder(OWNER) instanceof Ticket ticket) || !ticket.attach(this))
            finishAndRemoveTask();
    }

    private void install(Display display, AndroidWindowDrag owner) {
        drag = owner;
        presentation = new Presentation(this, display, android.R.style.Theme_Material_Dialog_NoActionBar);
        var window = presentation.getWindow();
        window.addFlags(LayoutParams.FLAG_NOT_FOCUSABLE);
        window.clearFlags(LayoutParams.FLAG_DIM_BEHIND);
        window.setWindowAnimations(0);
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        var target = new ImageView(presentation.getContext());
        target.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        target.setOnDragListener((v, event) -> owner.event(this, window, target, event));
        presentation.setContentView(target);
        setReceiving(window, false);
        presentation.show();
        int extent = Math.round(32 * target.getResources().getDisplayMetrics().density);
        window.setLayout(extent, extent);
    }

    static void setReceiving(Window window, boolean active) {
        // Android checks the window's opacity, not its transparent background,
        // before passing a touch through to another UID.
        var attrs = window.getAttributes();
        attrs.alpha = active ? 1f : 0f;
        if (active) attrs.flags &= ~LayoutParams.FLAG_NOT_TOUCHABLE;
        else attrs.flags |= LayoutParams.FLAG_NOT_TOUCHABLE;
        window.setAttributes(attrs);
    }

    private void retire() {
        if (presentation != null) presentation.dismiss();
        presentation = null;
        if (drag != null) drag.lost();
        drag = null;
    }

    @Override protected void onDestroy() {
        retire();
        super.onDestroy();
    }
}
