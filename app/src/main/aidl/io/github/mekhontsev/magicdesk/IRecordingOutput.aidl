package io.github.mekhontsev.magicdesk;

import android.view.Surface;
import android.view.SurfaceControl;

/** One recording owner. Only a logical scene needs a window on the private encoder output. */
interface IRecordingOutput {
    SurfaceControl attach(in Surface encoder, int width, int height, int sourceWidth, int sourceHeight);
}
