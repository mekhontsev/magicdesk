package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.app.StatusBarManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.TileService;
import android.util.Log;
import android.view.Display;

import java.util.List;
import java.util.function.IntConsumer;

/**
 * One-tap switching between Android and the phone Desktop from outside Desktop's chrome.
 *
 * <p>The launcher shortcut and the Quick Settings tile enter through
 * {@link PhoneDesktopEntryActivity}. The tile, the Desktop host and Control Center return
 * through Close to the restored HOME: applications keep running and the next phone Desktop
 * restores their windows. Desktops on other displays keep their own controls.
 */
final class PhoneDesktopMode {
    static final String SHORTCUT_ID = "phone_desktop";
    private static final String TAG = "MagicDeskPhoneDesktop";
    private static final int ENTER_REQUEST = 1;
    private static final int RETURN_REQUEST = 2;

    private PhoneDesktopMode() {
    }

    /** Managed Desktop exists on this Android release. */
    static boolean available() {
        return RuntimeCapabilities.allowsDesktop(Build.VERSION.SDK_INT);
    }

    /** Whether the phone runs Desktop, including one that is still starting. */
    static boolean active() {
        return DesktopRuntimeBridge.isLocalDesktopActiveOrStarting();
    }

    /** The phone workspace's live binding, or the target a phone host closes without one. */
    static DesktopDisplayTarget target() {
        final DesktopDisplayTarget live = DesktopRuntimeBridge.getDesktopTarget(Display.DEFAULT_DISPLAY);
        return live != null ? live : DesktopDisplayTarget.phone();
    }

    static Intent enterIntent(final Context context) {
        return new Intent(context, PhoneDesktopEntryActivity.class)
                .setAction(PhoneDesktopEntryActivity.ACTION_ENTER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /**
     * The tile's click. SystemUI launches it, which collapses the shade and asks for the
     * unlock first. Returning goes to the running phone host, so no other task appears on
     * the Desktop that is closing.
     */
    static PendingIntent tileClick(final Context context) {
        final boolean active = active();
        final Intent intent = active
                ? DesktopShellActivity.createReturnToAndroidIntent(context, target())
                : enterIntent(context);
        // A display-0 launch reuses the phone host's task rather than another display's.
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
        return PendingIntent.getActivity(context, active ? RETURN_REQUEST : ENTER_REQUEST, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT, options.toBundle());
    }

    static ShortcutInfo shortcut(final Context context) {
        return new ShortcutInfo.Builder(context, SHORTCUT_ID)
                .setShortLabel(context.getString(R.string.phone_desktop_short_label))
                .setLongLabel(context.getString(R.string.phone_desktop_shortcut_long_label))
                .setIcon(Icon.createWithResource(context, R.drawable.ic_shortcut_phone_desktop))
                .setIntent(enterIntent(context))
                .build();
    }

    /**
     * Lists the entry in the launcher's menu for the MagicDesk icon, or removes it where
     * Desktop is unavailable. Callers are in front, so the publication is not rate limited.
     */
    static void publishShortcut(final Context context) {
        final ShortcutManager shortcuts = context.getSystemService(ShortcutManager.class);
        if (shortcuts == null) return;
        try {
            if (available()) {
                shortcuts.setDynamicShortcuts(List.of(shortcut(context)));
            } else {
                shortcuts.removeDynamicShortcuts(List.of(SHORTCUT_ID));
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "could not publish the Desktop shortcut", error);
        }
    }

    /** Asks the default launcher to place the entry on its home screen; false when it cannot. */
    static boolean requestPinnedShortcut(final Context context) {
        final ShortcutManager shortcuts = context.getSystemService(ShortcutManager.class);
        if (shortcuts == null || !available() || !shortcuts.isRequestPinShortcutSupported()) return false;
        try {
            return shortcuts.requestPinShortcut(shortcut(context), null);
        } catch (RuntimeException error) {
            Log.w(TAG, "could not request the Desktop shortcut", error);
            return false;
        }
    }

    /** Asks SystemUI to add the tile; the result is a {@link StatusBarManager} request code. */
    static void requestTile(final Activity activity, final IntConsumer result) {
        final StatusBarManager statusBar = activity.getSystemService(StatusBarManager.class);
        if (statusBar == null || !available()) {
            result.accept(StatusBarManager.TILE_ADD_REQUEST_ERROR_NO_STATUS_BAR_SERVICE);
            return;
        }
        statusBar.requestAddTileService(new ComponentName(activity, PhoneDesktopTileService.class),
                activity.getString(R.string.phone_desktop_label),
                Icon.createWithResource(activity, R.drawable.ic_display),
                activity.getMainExecutor(), result::accept);
    }

    /** SystemUI rebinds the active tile only on request; each start and close asks it to. */
    static void refreshTile(final Context context) {
        try {
            TileService.requestListeningState(context,
                    new ComponentName(context, PhoneDesktopTileService.class));
        } catch (RuntimeException error) {
            Log.w(TAG, "could not refresh the Desktop tile", error);
        }
    }
}
