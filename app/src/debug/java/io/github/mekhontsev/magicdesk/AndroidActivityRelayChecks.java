package io.github.mekhontsev.magicdesk;

import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;

/** Exercises one-shot result relays using the framework's actual chooser and URI grants. */
final class AndroidActivityRelayChecks {
    private AndroidActivityRelayChecks() { }

    static void verify() {
        int taskFlags = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_MULTIPLE_TASK;
        Uri uri = Uri.parse("content://fixture/document");
        Intent original = new Intent(Intent.ACTION_VIEW, uri)
                .addFlags(taskFlags | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        original.setClipData(ClipData.newRawUri("document", uri));
        for (boolean chooser : new boolean[]{false, true}) {
            String id = AndroidActivityRelayStore.put(original, chooser, "Select app");
            try {
                var request = AndroidActivityRelayStore.claim(id).request;
                Intent launch = request.launchIntent();
                Intent target = chooser ? launch.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class) : launch;
                require(target != null && (target.getFlags() & taskFlags) == 0 && (launch.getFlags() & taskFlags) == 0,
                        "Activity result relay retained a task-creation flag (chooser=" + chooser + ")");
                require((target.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
                        && (launch.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
                        && uri.equals(target.getData()) && (original.getFlags() & taskFlags) == taskFlags,
                        "Result relay lost its grant, data, or changed the caller's intent");
                require(AndroidActivityRelayStore.claim(id).alreadyClaimed, "Relay request reused");
            } finally {
                AndroidActivityRelayStore.discard(id);
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
