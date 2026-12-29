package io.github.mekhontsev.magicdesk;

final class DesktopShortcutActions {
    private DesktopShortcutActions() {}

    static DesktopWindowAction windowAction(KeyboardShortcutStateMachine.Action action) {
        return switch (action) {
            case CLOSE -> DesktopWindowAction.CLOSE;
            case FULLSCREEN -> DesktopWindowAction.FULLSCREEN;
            case RESTORE -> DesktopWindowAction.RESTORE;
            case SNAP_LEFT -> DesktopWindowAction.SNAP_LEFT;
            case SNAP_RIGHT -> DesktopWindowAction.SNAP_RIGHT;
            case SNAP_TOP_LEFT -> DesktopWindowAction.SNAP_TOP_LEFT;
            case SNAP_TOP_RIGHT -> DesktopWindowAction.SNAP_TOP_RIGHT;
            case SNAP_BOTTOM_LEFT -> DesktopWindowAction.SNAP_BOTTOM_LEFT;
            case SNAP_BOTTOM_RIGHT -> DesktopWindowAction.SNAP_BOTTOM_RIGHT;
            default -> null;
        };
    }

    static void dispatch(
            final KeyboardShortcutStateMachine.Action action) {
        var window = windowAction(action);
        if (window != null) {
            DesktopOperations.manageActiveWindow(window);
            return;
        }
        switch (action) {
            case ALT_TAB_FORWARD:
                DesktopOperations.advanceAltTab(false);
                break;
            case ALT_TAB_REVERSE:
                DesktopOperations.advanceAltTab(true);
                break;
            case ALT_TAB_COMMIT:
                DesktopOperations.finishAltTab();
                break;
            case TOGGLE_LAYOUT:
                DesktopOperations.toggleHardwareKeyboardLayout();
                break;
            case DISMISS:
                MagicDeskRuntime.dismissTransientActivity();
                break;
            case BACK:
                DesktopOperations.sendSystemBack();
                break;
            case LOCK:
                DesktopOperations.lockDevice();
                break;
            case NOTIFICATIONS:
                DesktopOperations.toggleNotificationCenter();
                break;
            case SYSTEM:
                DesktopOperations.toggleSystemPanel();
                break;
            case SETTINGS:
                DesktopOperations.openSettings();
                break;
            case SHOW_DESKTOP:
                DesktopOperations.toggleDesktopWorkspace();
                break;
            case DISPLAY_FORWARD:
            case DISPLAY_REVERSE:
                DisplaySwitchController.advanceForInput(action == KeyboardShortcutStateMachine.Action.DISPLAY_REVERSE);
                break;
            case DISPLAY_COMMIT:
                DisplaySwitchController.commit();
                break;
            case DISPLAY_CANCEL:
                DisplaySwitchController.cancel();
                break;
            case SCREENSHOT:
                DesktopOperations.captureScreenshot(MagicDeskRuntime.inputDisplayId());
                break;
            case SCREEN_RECORDING:
                DisplayRecordingController.get().toggle(MagicDeskRuntime.inputDisplayId());
                break;
            case SHORTCUT_HELP:
                DesktopOperations.showShortcutHelp();
                break;
            case NONE:
            default:
                break;
        }
    }

}
