package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.os.Bundle;

/** Shared Start UI lifecycle, independent of Desktop admission. */
abstract class FullscreenStartActivity extends Activity {
    FullscreenStartController mStart;

    abstract FullscreenStartController.HostMode hostMode();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        mStart = new FullscreenStartController(this, hostMode());
    }
    @Override protected void onStart() { super.onStart(); mStart.start(); }
    @Override protected void onResume() { super.onResume(); mStart.resume(); }
    @Override protected void onStop() { ResourceCleanup.run(mStart::stop, super::onStop); }
    @Override protected void onDestroy() { ResourceCleanup.run(mStart::destroy, super::onDestroy); }
}
