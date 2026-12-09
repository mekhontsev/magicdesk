package io.github.mekhontsev.magicdesk;

import android.util.Log;

import java.io.IOException;

public final class DesktopOperations {
    private static final String TAG = "MagicDeskDesktopOps";
    private static final String DEVICE_LOCK_COMMAND =
            "io.github.mekhontsev.magicdesk.DeviceLockCommand";
    private static final SerializedDesktopOperationQueue OPERATIONS =
            new SerializedDesktopOperationQueue();
    private static final PlatformDriver PLATFORM = PlatformDrivers.current();
    private static final PlatformProjectionDriver PROJECTION =
            PLATFORM.projection();
    private static final PlatformPhoneUiDriver PHONE_UI = PLATFORM.phoneUi();
    private static final DesktopSessionTransitionCoordinator TRANSITIONS =
            new DesktopSessionTransitionCoordinator(
                    OPERATIONS,
                    PLATFORM.features(),
                    PROJECTION,
                    PHONE_UI);

    private DesktopOperations() {
    }

    interface ResultCallback {
        void onComplete(boolean success);
    }


    static void removeVirtualDisplay(final int id, final String uniqueId,
            final ResultCallback callback) {
        TRANSITIONS.removeVirtualDisplay(id, uniqueId, callback::onComplete);
    }

    static boolean showDesktop(final DesktopDisplayInfo display) {
        return showDesktop(display, null);
    }

    static boolean startLocalDesktop(int displayId) {
        return TRANSITIONS.showDesktopOnDisplay(displayId, null, null);
    }

    static boolean showDesktop(final DesktopDisplayInfo display, final TaskRepository.ActionCallback callback) {
        if (display != null && DesktopSessionController.showExistingSession(display.target(), callback)) {
            return true;
        }
        return TRANSITIONS.showDesktop(display, callback);
    }

    static boolean showMagicDesk() {
        return TRANSITIONS.showPreferredDesktop();
    }

    static boolean showWiredDesktop() {
        return TRANSITIONS.showWiredDesktop();
    }

    static boolean showWiredDesktop(final DesktopSessionPolicy policy) {
        return TRANSITIONS.showWiredDesktop(policy);
    }

    static boolean showSimulatedDesktop() { return TRANSITIONS.showSimulatedDesktop(); }

    static boolean showDesktop(final DesktopDisplayTarget target) {
        return TRANSITIONS.showDesktop(target);
    }

    static boolean showDesktop(
            final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy) {
        return TRANSITIONS.showDesktop(target, policy);
    }

    static boolean showDesktop(final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy, final TaskRepository.ActionCallback callback) {
        return TRANSITIONS.showDesktop(target, policy, callback);
    }

    static boolean presentDesktopWorkspace(
            final DesktopDisplayTarget target,
            final ResultCallback callback) {
        final TaskRepository.ActionCallback actionCallback = result -> {
            if (callback != null) {
                callback.onComplete(result != null && result.success);
            }
        };
        return DesktopSessionController.showExistingSession(
                target, actionCallback);
    }

    static void recoverDesktopSession(
            final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy,
            final ResultCallback callback) {
        OPERATIONS.execute(() -> {
            boolean success = false;
            try {
                final DesktopHomeRoleLease.State lease =
                        DesktopHomeRoleLease.snapshot();
                if (lease != null
                        && lease.phase == DesktopHomeRoleLease.Phase.ACTIVE
                        && lease.matches(target)) {
                    success = DesktopSessionController.show(
                            target, policy).ready;
                }
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, "Desktop session recovery failed", error);
                CompatibilityDiagnostics.record(
                        "DESKTOP-HOME-006",
                        "Could not recover the desktop Home session",
                        "display=" + (target == null ? -1 : target.workspaceDisplayId)
                                + " error=" + error.getMessage(),
                        error);
            }
            if (callback != null) {
                callback.onComplete(success);
            }
        });
    }

    static void closeDesktop(
            final DesktopDisplayTarget target,
            final DesktopCloseMode mode,
            final ResultCallback callback) {
        TRANSITIONS.closeDesktop(
                target,
                mode,
                callback == null ? null : callback::onComplete);
    }

    static boolean isSessionTransitionInProgress() {
        return TRANSITIONS.isSessionTransitionInProgress();
    }

    static void toggleDesktopWorkspace() {
        if (!MagicDeskRuntime.toggleDesktopWorkspace(MagicDeskRuntime.inputDisplayId())) {
            showMagicDesk();
        }
    }


    static void openTouchpad() {
        PhoneTouchpadController.open();
    }

    static boolean isTouchpadVisible() {
        return PhoneTouchpadController.isVisible();
    }

    static void restoreTouchpadIfMissing(int displayId) {
        PhoneTouchpadController.restoreIfMissing(displayId);
    }

    static void restorePhoneAfterExternalDesktop() {
        TRANSITIONS.restorePhoneAfterExternalDesktop();
    }

    static void updateProjectionState() {
        TRANSITIONS.updateProjectionState();
    }

    static void advanceAltTab(final boolean reverse) {
        if (!MagicDeskRuntime.advanceAltTab(MagicDeskRuntime.inputDisplayId(), reverse)) {
            Log.w(TAG, "MagicDesk desktop is unavailable for Alt+Tab");
        }
    }

    static void finishAltTab() {
        if (!MagicDeskRuntime.finishAltTab(MagicDeskRuntime.inputDisplayId())) {
            Log.w(TAG, "MagicDesk desktop is unavailable for Alt+Tab completion");
        }
    }

    static void cancelAltTab() {
        MagicDeskRuntime.cancelAltTab(MagicDeskRuntime.inputDisplayId());
    }

    static void sendSystemBack() {
        if (!MagicDeskRuntime.sendSystemBack()) {
            Log.w(TAG, "system Back shortcut unavailable");
        }
    }

    /**
     * Ends the Desktop through its production close path, then restarts or powers off the
     * device through the privileged service. A close that fails leaves its ownership records to
     * startup recovery, as after a power loss.
     */
    static void powerOff(final DesktopDisplayTarget target, final boolean restart) {
        if (!ShellAccess.isReady()) {
            Log.w(TAG, "device power control unavailable; shell=" + ShellAccess.statusLabel());
            return;
        }
        final Runnable power = () -> OPERATIONS.execute(() -> {
            // Android's svc command returns only when the request fails.
            final String output = runShellCommand(
                    "/system/bin/svc power " + (restart ? "reboot" : "shutdown")).trim();
            Log.w(TAG, "device power request returned output=" + output.replace('\n', ' '));
        });
        if (target == null) power.run();
        else closeDesktop(target, DesktopCloseMode.EXIT, success -> power.run());
    }

    static void lockDevice() {
        if (!ShellAccess.isReady()) {
            Log.w(TAG, "device lock unavailable; shell="
                    + ShellAccess.statusLabel());
            return;
        }
        OPERATIONS.execute(new Runnable() {
            @Override
            public void run() {
                final String output = runShellCommand(
                        AppProcessCommand.run(
                                DEVICE_LOCK_COMMAND)).trim();
                if (!output.contains("device-locked")) {
                    Log.w(TAG, "device lock shortcut failed output="
                            + output.replace('\n', ' '));
                }
            }
        });
    }

    static void manageActiveWindow(final DesktopWindowAction shortcut) {
        if (!MagicDeskRuntime.handleActiveTaskShortcut(shortcut)) {
            Log.w(TAG, "window shortcut unavailable action=" + shortcut.diagnosticId());
        }
    }

    static void showShortcutHelp() {
        if (!MagicDeskRuntime.toggleShortcutHelp(MagicDeskRuntime.inputDisplayId())) {
            Log.w(TAG, "MagicDesk desktop is unavailable for shortcut help");
        }
    }

    static void toggleStartMenu() {
        if (!MagicDeskRuntime.toggleStart(MagicDeskRuntime.inputDisplayId())) {
            Log.w(TAG, "MagicDesk desktop is unavailable for Start");
        }
    }

    static void toggleNotificationCenter() {
        if (!MagicDeskRuntime.toggleNotificationCenter(MagicDeskRuntime.inputDisplayId())) {
            Log.w(TAG, "MagicDesk desktop is unavailable for notifications");
        }
    }

    static void toggleSystemPanel() {
        if (!MagicDeskRuntime.toggleSystemPanel(MagicDeskRuntime.inputDisplayId())) {
            Log.w(TAG, "MagicDesk desktop is unavailable for system controls");
        }
    }

    static void openSettings() {
        if (!MagicDeskRuntime.openSettings(MagicDeskRuntime.inputDisplayId())) {
            Log.w(TAG, "MagicDesk desktop is unavailable for settings");
        }
    }

    static void captureScreenshot(final int displayId) {
        if (!ShellAccess.isReady()) {
            Log.w(TAG, "screenshot unavailable; shell="
                    + ShellAccess.statusLabel());
            CaptureDiagnostics.recordScreenshot(
                    false,
                    "Privileged service unavailable: " + ShellAccess.statusLabel());
            return;
        }
        OPERATIONS.execute(new Runnable() {
            @Override
            public void run() {
                captureScreenshotInternal(displayId);
            }
        });
    }

    static void toggleHardwareKeyboardLayout() {
        HardwareKeyboardLayoutController.toggle();
    }

    static void refreshHardwareKeyboardLayout() {
        HardwareKeyboardLayoutController.refresh();
    }

    public static void executeSerialized(final Runnable action) {
        OPERATIONS.execute(action);
    }

    private static void captureScreenshotInternal(final int displayId) {
        final String detail = "desktopDisplay=" + displayId;
        try {
            final var source = DesktopCaptureTarget.sourceForWorkspace(displayId);
            final var client = MagicDeskApplication.applicationContext();
            final var capture = new CaptureService(client);
            DesktopCaptureFile.saveScreenshot(client.getContentResolver(),
                    output -> capture.writeDisplayPng(source.logicalDisplayId, output));
            CaptureDiagnostics.recordScreenshot(true, detail);
        } catch (IOException | RuntimeException error) {
            Log.w(TAG, "screenshot failed: " + detail, error);
            final String failure = detail + ", error=" + error.getMessage();
            CaptureDiagnostics.recordScreenshot(false, failure);
            CompatibilityDiagnostics.record("SCREENSHOT-001", "Could not capture the desktop display",
                    failure, error);
        }
    }

    static String runShellCommand(final String command) {
        if (!ShellAccess.isReady()) {
            return "";
        }
        try {
            return ShellAccess.run(command);
        } catch (IOException error) {
            Log.w(TAG, "Desktop command failed: " + command, error);
            return "";
        }
    }
}
