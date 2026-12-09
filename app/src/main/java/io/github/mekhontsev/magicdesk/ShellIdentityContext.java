package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.pm.PackageManager;

/**
 * Creates framework clients whose declared package and op package match the shell UID, so
 * that package-ownership and attribution checks accept calls from the privileged service.
 */
final class ShellIdentityContext {
    private static Context sContext;

    private ShellIdentityContext() {
    }

    static synchronized Context create(final Context context)
            throws PackageManager.NameNotFoundException {
        if (context == null) {
            throw new IllegalStateException("shell service context is unavailable");
        }
        if (sContext == null) {
            try {
                sContext = FrameworkPrivilegedProcessApi.shellApplicationContext(context);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("cannot create the shell application context: " + error, error);
            }
        }
        return sContext;
    }
}
