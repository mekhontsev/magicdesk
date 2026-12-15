package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.widget.Toast;
import org.json.JSONObject;

/** Android owns the lifetime of pinned entries. No parallel registry or APK installation. */
public final class PinnedEntryActivity extends LauncherRequestActivity {
    private static final String ENTRY = "launcher.entry";
    private static final String ID = "launcher.id";

    static boolean supported(Context context) {
        try {
            var manager = context.getSystemService(ShortcutManager.class);
            return manager != null && manager.isRequestPinShortcutSupported();
        } catch (RuntimeException unavailable) { return false; }
    }

    static void pin(Activity activity, DesktopApplicationRepository.Entry entry, String termuxPackage) {
        try {
            var target = LauncherEntries.capture(activity, entry, termuxPackage);
            var shortcut = entry.shortcut;
            ApplicationIcons.get(activity).request(ApplicationIcons.key(shortcut, target.termuxPackage()), bitmap -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                try {
                    LauncherEntries.requireIdentity(activity, target);
                    String payload = target.json().toString();
                    String id = "entry-" + ApplicationRecipeKey.digest(payload);
                    var intent = new Intent(activity, PinnedEntryActivity.class).setAction(Intent.ACTION_VIEW)
                            .putExtra(ID, id).putExtra(ENTRY, payload);
                    var info = new ShortcutInfo.Builder(activity, id)
                            .setShortLabel(shortcut.name).setIntent(intent)
                            .setIcon(bitmap == null ? Icon.createWithResource(activity, R.mipmap.ic_launcher)
                                    : Icon.createWithBitmap(bitmap)).build();
                    if (!activity.getSystemService(ShortcutManager.class).requestPinShortcut(info, null))
                        Toast.makeText(activity, R.string.launcher_pin_unavailable, Toast.LENGTH_LONG).show();
                } catch (Exception error) { failed(activity, error); }
            });
        } catch (RuntimeException error) { failed(activity, error); }
    }

    private static void failed(Activity activity, Exception error) {
        Toast.makeText(activity, activity.getString(R.string.launcher_export_failed,
                ShellAccess.usefulMessage(error)), Toast.LENGTH_LONG).show();
    }

    @Override LauncherEntries.Lookup lookup() {
        String id = getIntent().getStringExtra(ID);
        return () -> {
            // Read the publisher's private copy. Never accept a command or file path from a caller.
            for (var pin : getSystemService(ShortcutManager.class).getPinnedShortcuts()) {
                if (!pin.isEnabled() || !pin.getId().equals(id)) continue;
                Intent stored = pin.getIntent();
                String payload = stored == null ? null : stored.getStringExtra(ENTRY);
                if (payload != null && id.equals("entry-" + ApplicationRecipeKey.digest(payload)))
                    return LauncherTarget.parse(new JSONObject(payload));
            }
            throw new IllegalStateException(getString(R.string.launcher_pin_unavailable));
        };
    }
}
