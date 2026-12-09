package io.github.mekhontsev.magicdesk;

import android.os.IBinder;
import android.os.RemoteException;

import java.io.Closeable;
import java.io.IOException;

final class ShellInputRoutingHandle implements Closeable {
    private final IShellCommandService mService;
    private final IBinder mOwnerToken;
    private final int[] mInitialState;
    private boolean mClosed;

    ShellInputRoutingHandle(
            final IShellCommandService service,
            final IBinder ownerToken,
            final int[] initialState) {
        mService = service;
        mOwnerToken = ownerToken;
        mInitialState = initialState.clone();
    }

    private int mDisplayId = -1;

    synchronized int displayId() {
        return mDisplayId >= 0 ? mDisplayId : mInitialState[0];
    }

    synchronized void retarget(final int displayId) throws IOException {
        if (mClosed) {
            throw new IOException("input routing is closed");
        }
        try {
            mService.retargetInputRouting(mOwnerToken, displayId);
            mDisplayId = displayId;
        } catch (RemoteException | RuntimeException error) {
            throw new IOException("input routing move failed: " + ShellAccess.usefulMessage(error), error);
        }
    }

    int associationCount() {
        return mInitialState[1];
    }

    synchronized void refresh() throws IOException {
        if (mClosed) {
            return;
        }
        try {
            mService.refreshInputRouting(mOwnerToken);
        } catch (RemoteException | RuntimeException error) {
            throw new IOException("input routing refresh failed: " + ShellAccess.usefulMessage(error), error);
        }
    }

    synchronized void setKeyboardPlacement(final boolean onAppDisplay) throws IOException {
        if (mClosed) {
            throw new IOException("input routing is closed");
        }
        try {
            mService.setInputKeyboardPlacement(mOwnerToken, onAppDisplay);
        } catch (RemoteException | RuntimeException error) {
            throw new IOException("keyboard placement failed: " + ShellAccess.usefulMessage(error), error);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (mClosed) {
            return;
        }
        try {
            mService.stopInputRouting(mOwnerToken);
            mClosed = true;
        } catch (RemoteException | RuntimeException error) {
            throw new IOException("input routing restoration failed", error);
        }
    }

    synchronized void requestKeyboard() throws IOException {
        if (mClosed) throw new IOException("input routing is closed");
        try {
            mService.requestInputKeyboard(mOwnerToken);
        } catch (RemoteException | RuntimeException error) {
            throw new IOException(ShellAccess.usefulMessage(error), error);
        }
    }
}
