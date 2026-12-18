package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import java.io.IOException;

/** Resolve only a public handler of the approved installation, never a guest-selected component. */
record AndroidWindowDelivery(AndroidWindowTarget grant, AndroidContentPayload payload, Intent intent) {
    static AndroidWindowDelivery prepare(AndroidWindowTarget grant, AndroidContentPayload payload) {
        Intent intent = resolve(grant, payload);
        return intent == null ? null : new AndroidWindowDelivery(grant, payload, intent);
    }

    String preview() {
        return payload.hasUris() ? String.join("\n", payload.uris().stream()
                .map(android.net.Uri::getLastPathSegment).toList()) : payload.plainText();
    }

    private static Intent resolve(AndroidWindowTarget grant, AndroidContentPayload payload) {
        var candidate = explicit(grant, AndroidContentIntentAdapter.deliver(payload));
        if (candidate == null && payload.uriItems.size() == 1)
            candidate = explicit(grant, AndroidContentIntentAdapter.share(payload));
        return candidate;
    }

    private static Intent explicit(AndroidWindowTarget grant, Intent candidate) {
        if (candidate == null) return null;
        var context = grant.context();
        var pm = context.getPackageManager();
        String name = grant.app().packageName;
        var match = pm.resolveActivity(candidate.setPackage(name), PackageManager.MATCH_DEFAULT_ONLY);
        var info = match == null ? null : match.activityInfo;
        if (info == null || !name.equals(info.packageName) || info.applicationInfo.uid != grant.installation().uid())
            return null;
        var check = AndroidActivityAuthorization.inspect(pm, info, context.getPackageName());
        if (!check.allowed() || check.requiresAppIdentity()) return null;
        return candidate.setComponent(new ComponentName(name, info.name));
    }

    void deliver(ApplicationDisplay display, int taskId) throws Exception {
        var context = grant.context();
        String name = grant.app().packageName;
        if (context.getPackageManager().getPackageInfo(name, 0).lastUpdateTime != grant.installation().updated())
            throw new IOException("Application changed");
        // The private display owner starts the Activity. Lend it only the
        // new exports; Android attaches the recipient's read grant to the Activity.
        int read = Intent.FLAG_GRANT_READ_URI_PERMISSION;
        try {
            for (var uri : payload.uris()) context.grantUriPermission("com.android.shell", uri, read);
            display.deliver(taskId, intent);
        } finally {
            for (var uri : payload.uris()) context.revokeUriPermission("com.android.shell", uri, read);
        }
    }
}
