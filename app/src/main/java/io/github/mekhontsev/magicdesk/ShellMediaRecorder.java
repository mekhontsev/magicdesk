package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.MediaRecorder;
import android.system.Os;
import android.util.Log;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Shell recorder attribution and process identity are shared by all sources. */
final class ShellMediaRecorder {
    private static final String TAG = "MagicDeskRecording";
    private static final int SHELL_UID = 2_000;
    private static final Object ACTIVITY_THREAD_LOCK = new Object();

    private ShellMediaRecorder() { }

    static MediaRecorder create(Context context) throws IOException {
        return createRecorder(attributionContext(context));
    }

    private static Context attributionContext(Context context) throws IOException {
        if (context == null) {
            throw new IOException("recording context is unavailable");
        }
        if (Os.getuid() != SHELL_UID) {
            return context;
        }
        try {
            return ShellIdentityContext.create(context);
        } catch (PackageManager.NameNotFoundException error) {
            throw new IOException("Android shell package is unavailable", error);
        }
    }

    @SuppressWarnings("deprecation")
    private static MediaRecorder createRecorder(final Context context)
            throws IOException {
        synchronized (ACTIVITY_THREAD_LOCK) {
            Object activityThread = null;
            Field boundApplicationField = null;
            Object previousBoundApplication = null;
            boolean identityInstalled = false;
            try {
                final Class<?> activityThreadClass = Class.forName(
                        "android.app.ActivityThread");
                final Method currentActivityThread = activityThreadClass
                        .getDeclaredMethod("currentActivityThread");
                currentActivityThread.setAccessible(true);
                activityThread = currentActivityThread.invoke(null);
                if (activityThread == null) {
                    throw new IOException("Android activity thread is unavailable");
                }

                boundApplicationField = activityThreadClass.getDeclaredField(
                        "mBoundApplication");
                boundApplicationField.setAccessible(true);
                previousBoundApplication = boundApplicationField.get(activityThread);
                final Method currentPackageName = activityThreadClass
                        .getDeclaredMethod("currentPackageName");
                currentPackageName.setAccessible(true);
                if (currentPackageName.invoke(null) == null) {
                    // UserService has an Application but no AppBindData. Android 16's
                    // MediaRecorder JNI aborts instead of rejecting a null package.
                    final Class<?> bindDataClass = Class.forName(
                            "android.app.ActivityThread$AppBindData");
                    final Constructor<?> constructor =
                            bindDataClass.getDeclaredConstructor();
                    constructor.setAccessible(true);
                    final Object bindData = constructor.newInstance();
                    final Field appInfoField = bindDataClass.getDeclaredField(
                            "appInfo");
                    appInfoField.setAccessible(true);
                    final ApplicationInfo appInfo = context.getApplicationInfo();
                    appInfoField.set(bindData, appInfo);
                    boundApplicationField.set(activityThread, bindData);
                    identityInstalled = true;
                }
                return android.os.Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(context) : new MediaRecorder();
            } catch (ReflectiveOperationException | RuntimeException error) {
                throw new IOException("cannot initialize media recorder", error);
            } finally {
                if (identityInstalled) {
                    try {
                        boundApplicationField.set(
                                activityThread, previousBoundApplication);
                    } catch (IllegalAccessException error) {
                        Log.w(TAG,
                                "cannot restore recording process identity",
                                error);
                    }
                }
            }
        }
    }
}
