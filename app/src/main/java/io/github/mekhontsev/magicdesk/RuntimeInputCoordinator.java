package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.view.InputDevice;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class RuntimeInputCoordinator implements InputManager.InputDeviceListener {
    interface Listener {
        void onInputStateChanged(
                Snapshot snapshot,
                boolean keyboardChanged,
                boolean mouseChanged,
                boolean inventoryChanged);
    }

    private static final long CHANGE_DEBOUNCE_MILLIS = 600;

    private final Resources mResources;
    private final Handler mHandler;
    private static RuntimeInputCoordinator sInventory;
    private final java.util.Set<Listener> mListeners = new java.util.LinkedHashSet<>();
    private final InputManager mInputManager;
    private final Runnable mRefresh = this::refresh;
    private Snapshot mSnapshot = new Snapshot(false, false, false, "");
    private boolean mStarted;

    // Main-thread inventory. Observing devices never acquires an input route.
    static RuntimeInputCoordinator shared(Context context) {
        if (sInventory == null) sInventory = new RuntimeInputCoordinator(context.getApplicationContext());
        return sInventory;
    }

    static boolean hasPhysicalKeyboard() {
        return sInventory != null && sInventory.mStarted && sInventory.mSnapshot.hardwareKeyboard;
    }

    private RuntimeInputCoordinator(final Context context) {
        mResources = context.getResources();
        mHandler = new Handler(android.os.Looper.getMainLooper());
        mInputManager = context.getSystemService(InputManager.class);
    }

    Snapshot subscribe(Listener listener) {
        Snapshot state = start();
        mListeners.add(listener);
        return state;
    }

    void unsubscribe(Listener listener) {
        if (mListeners.remove(listener) && mListeners.isEmpty()) stop();
    }

    private Snapshot start() {
        if (mStarted) return mSnapshot;
        if (mInputManager != null) {
            mInputManager.registerInputDeviceListener(this, mHandler);
        }
        mStarted = true;
        try {
            return mSnapshot = inspect();
        } catch (RuntimeException | Error failure) {
            try { stop(); }
            catch (RuntimeException | Error cleanup) { ResourceCleanup.combine(failure, cleanup); }
            throw failure;
        }
    }

    private void stop() {
        if (!mStarted) return;
        mStarted = false;
        mHandler.removeCallbacks(mRefresh);
        if (mInputManager != null) {
            mInputManager.unregisterInputDeviceListener(this);
        }
    }

    void scheduleRefresh() {
        if (!mStarted) return;
        mHandler.removeCallbacks(mRefresh);
        mHandler.postDelayed(mRefresh, CHANGE_DEBOUNCE_MILLIS);
    }

    @Override
    public void onInputDeviceAdded(final int deviceId) {
        scheduleRefresh();
    }

    @Override
    public void onInputDeviceRemoved(final int deviceId) {
        scheduleRefresh();
    }

    @Override
    public void onInputDeviceChanged(final int deviceId) {
        scheduleRefresh();
    }

    private void refresh() {
        if (!mStarted) return;
        final Snapshot current = inspect();
        final boolean keyboardChanged =
                current.hardwareKeyboard != mSnapshot.hardwareKeyboard;
        final boolean mouseChanged = current.externalMouse != mSnapshot.externalMouse;
        final boolean inventoryChanged =
                current.magicDeskMouse != mSnapshot.magicDeskMouse
                        || !current.deviceSignature.equals(
                                mSnapshot.deviceSignature);
        if (!keyboardChanged && !mouseChanged && !inventoryChanged) {
            return;
        }
        mSnapshot = current;
        for (Listener listener : List.copyOf(mListeners)) {
            if (mListeners.contains(listener)) {
                listener.onInputStateChanged(current, keyboardChanged, mouseChanged, inventoryChanged);
            }
        }
    }

    private Snapshot inspect() {
        boolean keyboard = hasConfiguredHardKeyboard();
        boolean mouse = false;
        boolean magicDeskMouse = false;
        final List<String> devices = new ArrayList<>();
        for (final int deviceId : InputDevice.getDeviceIds()) {
            final InputDevice device = InputDevice.getDevice(deviceId);
            if (device == null) {
                continue;
            }
            final boolean pointer = (device.getSources() & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE;
            if (pointer && DesktopMouseDevice.isMagicDesk(device.getVendorId(), device.getProductId())) {
                magicDeskMouse = true;
                continue;
            }
            if (device.isVirtual() || !device.isExternal()) {
                continue;
            }
            keyboard |= isExternalAlphabeticKeyboard(device);
            mouse |= pointer;
            devices.add(deviceId + ":" + device.getDescriptor()
                    + ":" + device.getVendorId()
                    + ":" + device.getProductId()
                    + ":" + device.getSources()
                    + ":" + device.getKeyboardType());
        }
        Collections.sort(devices);
        return new Snapshot(
                keyboard, mouse, magicDeskMouse, devices.toString());
    }

    private boolean hasConfiguredHardKeyboard() {
        final Configuration configuration = mResources.getConfiguration();
        return configuration.keyboard == Configuration.KEYBOARD_QWERTY
                && configuration.hardKeyboardHidden
                        == Configuration.HARDKEYBOARDHIDDEN_NO;
    }

    static boolean isExternalAlphabeticKeyboard(final InputDevice device) {
        return device != null && !device.isVirtual() && device.isExternal()
                && (device.getSources() & InputDevice.SOURCE_KEYBOARD)
                        == InputDevice.SOURCE_KEYBOARD
                && device.getKeyboardType()
                        == InputDevice.KEYBOARD_TYPE_ALPHABETIC;
    }

    static final class Snapshot {
        final boolean hardwareKeyboard;
        final boolean externalMouse;
        final boolean magicDeskMouse;
        final String deviceSignature;

        Snapshot(
                final boolean hardwareKeyboard,
                final boolean externalMouse,
                final boolean magicDeskMouse,
                final String deviceSignature) {
            this.hardwareKeyboard = hardwareKeyboard;
            this.externalMouse = externalMouse;
            this.magicDeskMouse = magicDeskMouse;
            this.deviceSignature = deviceSignature;
        }
    }
}
