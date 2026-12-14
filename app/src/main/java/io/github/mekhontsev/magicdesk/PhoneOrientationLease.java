package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.provider.Settings;
import android.view.Display;

import java.io.IOException;

/** Freezes the phone at its current rotation and restores the exact user mode. */
final class PhoneOrientationLease implements AutoCloseable {
    private static final String WM = "/system/bin/wm";
    private static final String SETTINGS = "/system/bin/settings";

    private record Rotation(int auto, int angle) {
        static Rotation read(Context context) throws IOException {
            int auto = Settings.System.getInt(context.getContentResolver(),
                    Settings.System.ACCELEROMETER_ROTATION, -1);
            int angle = Settings.System.getInt(context.getContentResolver(), Settings.System.USER_ROTATION, -1);
            if (auto < 0 || auto > 1 || angle < 0 || angle > 3) {
                throw new IOException("phone rotation settings are unavailable");
            }
            return new Rotation(auto, angle);
        }
    }

    private final Context mContext;
    private final SettingChange<Rotation> mRotation;
    private boolean mClosed;

    private PhoneOrientationLease(Context context, Rotation previous, int angle) {
        mContext = context;
        mRotation = new SettingChange<>(previous, new Rotation(0, angle));
    }

    static PhoneOrientationLease open(final Context context)
            throws IOException {
        if (context == null) {
            throw new IOException("application context is unavailable");
        }
        final DisplayManager displays =
                context.getSystemService(DisplayManager.class);
        final Display phone = displays == null
                ? null : displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (phone == null) {
            throw new IOException("phone display is unavailable");
        }
        final PhoneOrientationLease lease = new PhoneOrientationLease(
                context, Rotation.read(context), phone.getRotation());
        if (lease.mRotation.previous().equals(lease.mRotation.applied())) return lease;
        try {
            ShellAccess.run(WM + " user-rotation -d 0 lock "
                    + lease.mRotation.applied().angle());
            return lease;
        } catch (IOException | RuntimeException error) {
            try {
                lease.close();
            } catch (IOException | RuntimeException restoreError) {
                ResourceCleanup.combine(error, restoreError);
            }
            throw error;
        }
    }

    String detail() {
        return "rotation=" + mRotation.applied().angle()
                + ", previous-auto=" + mRotation.previous().auto()
                + ", previous-user=" + mRotation.previous().angle();
    }

    @Override
    public void close() throws IOException {
        if (mClosed) {
            return;
        }
        Rotation previous = mRotation.previous();
        if (previous.equals(mRotation.applied()) || !mRotation.owns(Rotation.read(mContext))) {
            mClosed = true;
            return;
        }
        Throwable failure = null;
        for (String command : java.util.List.of(
                WM + " user-rotation -d 0 " + (previous.auto() == 1 ? "free" : "lock " + previous.angle()),
                SETTINGS + " put system user_rotation " + previous.angle(),
                SETTINGS + " put system accelerometer_rotation " + previous.auto())) {
            try {
                ShellAccess.run(command);
            } catch (IOException | RuntimeException error) {
                failure = ResourceCleanup.combine(failure, error);
            }
        }
        if (failure instanceof IOException error) throw error;
        ResourceCleanup.rethrowUnchecked(failure);
        mClosed = true;
    }
}
