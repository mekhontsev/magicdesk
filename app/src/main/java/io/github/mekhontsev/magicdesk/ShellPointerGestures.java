package io.github.mekhontsev.magicdesk;

import android.os.IBinder;
import android.os.RemoteException;
import android.view.MotionEvent;

/** The service owns the injected stream, including cancellation if the app dies mid-drag. */
final class ShellPointerGestures implements AutoCloseable {
    private Gesture active;
    private boolean closed;

    IPointerGesture open(DesktopDisplayInfo display, int button, IBinder owner) {
        if (button != MotionEvent.BUTTON_PRIMARY && button != MotionEvent.BUTTON_SECONDARY || owner == null)
            throw new IllegalArgumentException("Invalid pointer gesture");
        return new Gesture(display, button, owner);
    }

    private final class Gesture extends IPointerGesture.Stub implements IBinder.DeathRecipient {
        final DesktopDisplayInfo display;
        final int button;
        final IBinder owner;
        DesktopPointerInjector.Stream stream;
        int x, y;

        Gesture(DesktopDisplayInfo display, int button, IBinder owner) {
            this.display = display;
            this.button = button;
            this.owner = owner;
        }

        @Override public void press(int x, int y) throws RemoteException {
            synchronized (ShellPointerGestures.this) {
                if (closed || active != null || stream != null) throw new IllegalStateException("Pointer unavailable");
                position(x, y);
                try { stream = new DesktopPointerInjector.Stream(display.id, true); }
                catch (ReflectiveOperationException error) { throw new IllegalStateException("Pointer unavailable", error); }
                owner.linkToDeath(this, 0);
                active = this;
                try { stream.down(x, y, button); }
                catch (ReflectiveOperationException | RuntimeException error) { throw abort(error); }
            }
        }

        @Override public void move(int x, int y) {
            synchronized (ShellPointerGestures.this) {
                if (active != this) throw new IllegalStateException("Pointer is not pressed");
                try {
                    position(x, y);
                    stream.send(x, y, MotionEvent.ACTION_MOVE, button, 0);
                } catch (ReflectiveOperationException | RuntimeException error) { throw abort(error); }
            }
        }

        private void position(int x, int y) {
            if (x < 0 || x >= display.width || y < 0 || y >= display.height)
                throw new IllegalArgumentException("Pointer is outside display");
            this.x = x;
            this.y = y;
        }

        private IllegalStateException abort(Exception error) {
            release();
            stream.cancel(x, y, error);
            return new IllegalStateException("Pointer injection failed", error);
        }

        private void release() {
            active = null;
            owner.unlinkToDeath(this, 0);
        }

        @Override public void finish(boolean cancel) {
            synchronized (ShellPointerGestures.this) {
                if (active != this) return;
                release();
                try {
                    if (cancel) stream.send(x, y, MotionEvent.ACTION_CANCEL, 0, 0);
                    else stream.up(x, y, button);
                } catch (ReflectiveOperationException error) {
                    throw new IllegalStateException("Pointer release failed", error);
                }
            }
        }

        @Override public void binderDied() {
            try { finish(true); }
            catch (RuntimeException error) { android.util.Log.w("MagicDeskInput", "Gesture cancellation failed", error); }
        }
    }

    @Override public synchronized void close() {
        closed = true;
        if (active != null) active.finish(true);
    }
}
