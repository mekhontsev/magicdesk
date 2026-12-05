package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

final class HardwareKeyboardLayoutController {
    private static final String TAG = "MagicDeskDesktopOps";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean REFRESH_QUEUED = new AtomicBoolean();
    private static final ShellChangeListeners listeners = new ShellChangeListeners();
    private static HardwareKeyboardLayouts.Selection current = HardwareKeyboardLayouts.Selection.NONE;

    private HardwareKeyboardLayoutController() { }

    static HardwareKeyboardLayouts.Selection current() { return current; }

    static void observe(UiSubscriptions.Scope scope, Runnable changed) {
        scope.acquire(() -> listeners.add(changed), () -> listeners.remove(changed));
    }

    private static void publish(HardwareKeyboardLayouts.Selection value) {
        if (current.equals(value)) return;
        current = value;
        listeners.publish();
    }

    static void toggle() {
        if (ShellAccess.isReady()) DesktopOperations.executeSerialized(() -> apply("next", null));
    }

    static void load(final java.util.function.BiConsumer<HardwareKeyboardLayouts, Throwable> completion) {
        DesktopOperations.executeSerialized(() -> {
            final HardwareKeyboardLayouts layouts;
            try { layouts = ShellAccess.getHardwareKeyboardLayouts(); }
            catch (IOException | RuntimeException error) { completion.accept(null, error); return; }
            completion.accept(layouts, null);
        });
    }

    static void select(final String descriptor, final java.util.function.Consumer<Throwable> completion) {
        DesktopOperations.executeSerialized(() -> {
            Throwable failure = apply("select", descriptor);
            completion.accept(failure);
        });
    }

    static void refresh() {
        if (!ShellAccess.isReady() || !REFRESH_QUEUED.compareAndSet(false, true)) return;
        DesktopOperations.executeSerialized(() -> {
            // An IME change during the read needs another snapshot.
            REFRESH_QUEUED.set(false);
            apply("sync", null);
        });
    }

    private static Throwable apply(String mode, String descriptor) {
        try {
            var value = ShellAccess.updateHardwareKeyboardLayout(mode, descriptor);
            MAIN.post(() -> publish(value));
            if (descriptor != null && !descriptor.equals(value.descriptor())) {
                return new IOException("Hardware keyboard selection is no longer available");
            }
            return null;
        } catch (IOException | RuntimeException error) {
            if ("sync".equals(mode)) MAIN.post(() -> publish(HardwareKeyboardLayouts.Selection.NONE));
            Log.w(TAG, "Cannot " + mode + " hardware keyboard layout", error);
            return error;
        }
    }

}
