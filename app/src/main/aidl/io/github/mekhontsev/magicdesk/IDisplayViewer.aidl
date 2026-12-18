package io.github.mekhontsev.magicdesk;

import android.view.Surface;
import android.view.SurfaceControl;
import android.view.MotionEvent;
import android.view.KeyEvent;

/** A revocable presentation/input lease, not ownership of the source display. */
interface IDisplayViewer {
    void attach(in Surface surface, in SurfaceControl parent);
    /** False when the input system refused this event; the lease and presentation remain. */
    boolean motion(in MotionEvent event);
    boolean key(in KeyEvent event);
    void close();
    void releaseInput();
}
