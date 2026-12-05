package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

/** User-initiated, non-result navigation to an optional external application or Settings page. */
final class ExternalActivityNavigation {
    private ExternalActivityNavigation() {}

    static boolean open(Context context, Intent intent) {
        return open(context, intent, R.string.file_manager_no_handler);
    }

    static boolean open(Context context, Intent intent, int unavailable) {
        try {
            if (!(context instanceof Activity) && (intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) == 0)
                intent = new Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException error) {
            Toast.makeText(context, unavailable, Toast.LENGTH_LONG).show();
        } catch (SecurityException error) {
            String reason = error.getLocalizedMessage();
            Toast.makeText(context, reason == null || reason.isBlank() ? context.getString(unavailable) : reason,
                    Toast.LENGTH_LONG).show();
        }
        return false;
    }
}
