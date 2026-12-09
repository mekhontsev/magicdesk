package io.github.mekhontsev.magicdesk;

import android.accessibilityservice.AccessibilityService;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.io.IOException;

/** Key-only pre-policy filtering; never requests window content or accessibility events. */
public final class DesktopShortcutService extends AccessibilityService
        implements InputManager.InputDeviceListener {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile DesktopShortcutService sInstance;
    private record Target(int display, boolean desktop) {}
    private record Route(Target target, Set<Integer> keyboards) {}
    private static volatile Target sTarget = new Target(Display.INVALID_DISPLAY, false);
    private final Map<Integer, KeyboardShortcutStateMachine> mKeyboards = new HashMap<>();
    private final Map<Integer, HostedKeyboardShortcuts> mHostedKeyboards = new HashMap<>();
    private volatile long mShortcutCount;
    private volatile long mHostedKeyCount;
    private volatile Route mRoute = new Route(sTarget, Set.of());
    private int mDeviceGeneration;

    static void setTargetDisplay(final int displayId) {
        setTargetDisplay(displayId, false);
    }

    static void setTargetDisplay(final int displayId, final boolean desktop) {
        final Target target;
        synchronized (DesktopShortcutService.class) {
            if (sTarget.display != displayId || sTarget.desktop != desktop)
                sTarget = new Target(displayId, desktop);
            target = sTarget;
        }
        final Runnable update = () -> {
            final DesktopShortcutService service = sInstance;
            if (service != null && sTarget == target) service.refreshRouting();
        };
        if (Looper.myLooper() == MAIN.getLooper()) update.run();
        else MAIN.post(update);
    }

    private static final Set<Runnable> AVAILABILITY_LISTENERS =
            new java.util.concurrent.CopyOnWriteArraySet<>();

    /** Notified on the main thread when the overlay owner connects or goes away. */
    static void addAvailabilityListener(final Runnable listener) {
        if (listener != null) AVAILABILITY_LISTENERS.add(listener);
    }

    static void removeAvailabilityListener(final Runnable listener) {
        AVAILABILITY_LISTENERS.remove(listener);
    }

    static boolean isOverlayAvailable() {
        return sInstance != null;
    }

    /** Opens Android's power dialog through the accessibility global action. */
    static void showPowerDialog() {
        MAIN.post(() -> {
            final DesktopShortcutService service = sInstance;
            if (service != null) service.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
        });
    }

    private static void notifyAvailability() {
        for (final Runnable listener : AVAILABILITY_LISTENERS) MAIN.post(listener);
    }

    static boolean isReady() {
        final Target target = sTarget;
        return sInstance != null && target.display >= 0 && target.desktop;
    }

    static android.content.Context switcherContext(int displayId) {
        final DesktopShortcutService service = sInstance;
        if (service == null) return null;
        final Display display = service.getSystemService(android.hardware.display.DisplayManager.class).getDisplay(displayId);
        return display == null ? null : service.createDisplayContext(display)
                .createWindowContext(android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null);
    }

    static DesktopInputDiagnostics.BridgeSnapshot captureDiagnostics() {
        final DesktopShortcutService service = sInstance;
        final Target target = sTarget;
        return new DesktopInputDiagnostics.BridgeSnapshot(
                service != null, service != null && target.display >= 0, 0,
                "mechanism=accessibility-key-filter, devices="
                        + (service == null ? Set.of() : service.confirmed(target))
                        + ", mode=" + (target.desktop ? "desktop" : "display-control") + ", shortcuts="
                        + (service == null ? 0 : service.mShortcutCount)
                        + ", hostedConsumedKeys=" + (service == null ? 0 : service.mHostedKeyCount),
                service == null ? "service not connected" : "");
    }

    @Override
    protected void onServiceConnected() {
        getSystemService(InputManager.class).registerInputDeviceListener(this, MAIN);
        sInstance = this;
        refreshRouting();
        notifyAvailability();
    }

    @Override
    protected boolean onKeyEvent(final KeyEvent event) {
        if (event == null
                || (event.getAction() != KeyEvent.ACTION_DOWN
                        && event.getAction() != KeyEvent.ACTION_UP)) return false;
        final InputDevice device = event.getDevice();
        final Target target = sTarget;
        if (sInstance != this || device == null || device.isVirtual() || !device.isExternal()
                || !confirmed(target).contains(event.getDeviceId())) {
            KeyboardShortcutStateMachine keyboard = mKeyboards.get(event.getDeviceId());
            boolean consumed = keyboard != null && keyboard.drain(event.getKeyCode(),
                    event.getAction() == KeyEvent.ACTION_DOWN);
            HostedKeyboardShortcuts previous = mHostedKeyboards.get(event.getDeviceId());
            return (previous != null && previous.unrouted(event)) || consumed;
        }
        final KeyboardShortcutStateMachine keyboard = mKeyboards.computeIfAbsent(
                event.getDeviceId(), id -> new KeyboardShortcutStateMachine());
        final KeyboardShortcutStateMachine.Result result = keyboard.accept(
                event.getKeyCode(), event.getAction() == KeyEvent.ACTION_DOWN,
                event.getRepeatCount(), event.isCtrlPressed(), event.isAltPressed(),
                event.isShiftPressed(), event.isMetaPressed(), target.desktop);
        final HostedKeyboardShortcuts hosted = mHostedKeyboards.computeIfAbsent(
                event.getDeviceId(), id -> new HostedKeyboardShortcuts());
        final boolean reserved = target.desktop || result.consumed
                || result.action != KeyboardShortcutStateMachine.Action.NONE;
        final boolean delivered = hosted.accept(event, reserved,
                () -> BuiltInWindowRegistry.hostedKeyboardShortcuts(target.display));
        if (delivered) mHostedKeyCount++;
        if (result.action != KeyboardShortcutStateMachine.Action.NONE) {
            mShortcutCount++;
            DesktopShortcutActions.dispatch(result.action);
        }
        return result.consumed || delivered;
    }

    @Override public void onAccessibilityEvent(final AccessibilityEvent event) {}
    @Override public void onInterrupt() { clearKeys(); }
    @Override public void onInputDeviceAdded(final int id) { refreshRouting(); }
    @Override public void onInputDeviceChanged(final int id) {
        try { revokeDevice(id); }
        finally { refreshRouting(); }
    }

    private void revokeDevice(int id) {
        if (!mRoute.keyboards.contains(id)) return;
        Set<Integer> remaining = new HashSet<>(mRoute.keyboards);
        remaining.remove(id);
        publish(new Route(mRoute.target, Set.copyOf(remaining)));
    }

    @Override
    public void onInputDeviceRemoved(final int id) {
        try {
            revokeDevice(id);
        } finally {
            mKeyboards.remove(id);
            mHostedKeyboards.remove(id);
            refreshRouting();
        }
    }

    @Override
    public void onDestroy() {
        if (sInstance == this) sInstance = null;
        ResourceCleanup.run(() -> getSystemService(InputManager.class).unregisterInputDeviceListener(this),
                this::clearKeys, DesktopShortcutService::notifyAvailability, super::onDestroy);
    }

    private void clearKeys() {
        boolean cancel = false;
        for (final KeyboardShortcutStateMachine keyboard : mKeyboards.values()) {
            cancel |= keyboard.cancelSelection();
        }
        final boolean selection = cancel;
        ResourceCleanup.run(() -> { if (selection) cancelSelections(); },
                () -> ResourceCleanup.all(mHostedKeyboards.values(), HostedKeyboardShortcuts::cancel, null));
    }

    private static void cancelSelections() {
        ResourceCleanup.run(DesktopOperations::cancelAltTab, DisplaySwitchController::cancel);
    }

    private Set<Integer> confirmed(Target target) {
        Route route = mRoute;
        return route.target == target ? route.keyboards : Set.of();
    }

    private void publish(Route next) {
        Route previous = mRoute;
        mRoute = next;
        ResourceCleanup.all(previous.keyboards, id -> {
            if (previous.target == next.target && next.keyboards.contains(id)) return;
            var keyboard = mKeyboards.get(id);
            var hosted = mHostedKeyboards.get(id);
            ResourceCleanup.run(() -> { if (keyboard != null && keyboard.cancelSelection()) cancelSelections(); },
                    () -> { if (hosted != null) hosted.cancel(); });
        }, null);
    }

    private void refreshRouting() {
        if (sInstance != this) return;
        final Target target = sTarget;
        final int generation = ++mDeviceGeneration;
        try {
            if (mRoute.target != target) publish(new Route(target, Set.of()));
        } finally {
            if (target.display >= 0 && sTarget == target && mDeviceGeneration == generation && sInstance == this)
                observeRoute(target, generation);
        }
    }

    private void observeRoute(Target target, int generation) {
        // InputManagerGlobal publishes generation changes only for materialized
        // devices. Re-read after each callback so later route commits notify us.
        try {
            for (final int id : InputDevice.getDeviceIds()) InputDevice.getDevice(id);
        } catch (RuntimeException error) {
            CompatibilityDiagnostics.record("INPUT-SHORTCUTS-001",
                    "Could not observe shortcut keyboard inventory", error.getMessage(), error);
            publish(new Route(target, Set.of()));
            return;
        }
        // Device-generation callbacks also arrive after InputReader commits an
        // association. An unconfirmed device remains Android's, not our shortcut source.
        DesktopOperations.executeSerialized(() -> {
            final Set<Integer> ids = new HashSet<>();
            try {
                for (final int id : ShellAccess.routedKeyboardDeviceIds(target.display)) ids.add(id);
            } catch (IOException | RuntimeException error) {
                CompatibilityDiagnostics.record("INPUT-SHORTCUTS-001",
                        "Could not observe shortcut keyboard routing", error.getMessage(), error);
            }
            MAIN.post(() -> {
                if (sInstance == this && sTarget == target
                        && mDeviceGeneration == generation) {
                    publish(new Route(target, Set.copyOf(ids)));
                }
            });
        });
    }
}
