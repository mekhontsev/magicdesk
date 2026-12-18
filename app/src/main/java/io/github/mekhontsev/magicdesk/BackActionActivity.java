package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.os.Build;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/** One current window action. With no action, Back belongs to the platform. */
abstract class BackActionActivity extends Activity {
    private Runnable backAction;
    private Runnable unregister;

    final void setBackAction(Runnable action) {
        backAction = action;
        if (action == null) {
            if (unregister != null) unregister.run();
            unregister = null;
        } else if (unregister == null && Build.VERSION.SDK_INT >= 33) {
            unregister = PredictiveBack.register(this, this::dispatchBack);
        }
    }

    private void dispatchBack() {
        if (backAction != null) backAction.run();
    }

    // Android 11/12 dispatch here. On 13+ the registered predictive callback owns gestures.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override @SuppressWarnings("deprecation")
    public final void onBackPressed() {
        if (backAction != null) dispatchBack();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        try { setBackAction(null); }
        finally { super.onDestroy(); }
    }

    @android.annotation.TargetApi(33)
    private static final class PredictiveBack {
        static Runnable register(Activity activity, Runnable action) {
            OnBackInvokedDispatcher dispatcher = activity.getOnBackInvokedDispatcher();
            OnBackInvokedCallback callback = action::run;
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            return () -> dispatcher.unregisterOnBackInvokedCallback(callback);
        }
    }
}
