package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Intent;

/** Apps is an ordinary screen of the control panel; it never acquires HOME. */
public final class StartActivity extends FullscreenStartActivity {
    @Override FullscreenStartController.HostMode hostMode() { return FullscreenStartController.HostMode.APPS; }

    static void open(Activity activity) {
        activity.startActivity(new Intent(activity, StartActivity.class));
    }

    static void open(Activity activity, DesktopDisplayInfo display) {
        activity.startActivity(new Intent(activity, StartActivity.class)
                .putExtra("start.display_id", display.id)
                .putExtra("start.display_unique_id", display.uniqueId)
                .putExtra("start.display_name", display.name));
    }

}
