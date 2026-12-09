package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;

/** SystemUI grants foreground launch to this Activity; the Linux session's window receives focus. */
public final class LinuxNotificationActivity extends Activity {
    @Override protected void onCreate(final Bundle state) {
        super.onCreate(state);
        if (!LinuxNotifications.open(this, getIntent(), this::finish)) {
            Toast.makeText(this, R.string.linux_notification_expired, Toast.LENGTH_SHORT).show();
            finish();
        }
    }
}
