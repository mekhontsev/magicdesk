package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;

import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Exposes primary and secondary HOME surfaces only for their session. */
final class DesktopHomeSurfaceRouter {
    enum Surface {
        SYSTEM,
        LAUNCHER,
        DESKTOP
    }

    /** Component admission is session-wide; each HOME surface follows local residency. */
    static final class Selection {
        private final Set<Integer> workspaces;
        final Surface primary;
        final boolean secondaryHome;

        private Selection(final Set<Integer> displays) {
            workspaces = Collections.unmodifiableSet(displays);
            primary = surfaceOn(0);
            secondaryHome = !displays.isEmpty();
        }

        Surface surfaceOn(final int displayId) {
            if (displayId < 0) {
                throw new IllegalArgumentException("HOME display is required");
            }
            if (workspaces.contains(displayId)) {
                return Surface.DESKTOP;
            }
            return !workspaces.isEmpty() ? Surface.LAUNCHER : Surface.SYSTEM;
        }
    }

    private DesktopHomeSurfaceRouter() {
    }

    static void configureDelegateWindow(android.view.Window window) {
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        final android.view.WindowManager.LayoutParams attributes = window.getAttributes();
        attributes.alpha = 0f;
        window.setAttributes(attributes);
    }

    static boolean acceptsHomeIntent(final int displayId, final boolean secondaryHome) {
        // SECONDARY_HOME is never a request to replace the primary display's foreground app.
        return displayId >= 0 && (!secondaryHome || displayId != android.view.Display.DEFAULT_DISPLAY);
    }

    static Selection forWorkspaces(final Iterable<DesktopDisplayTarget> targets) {
        final Set<Integer> displays = new HashSet<>();
        for (final DesktopDisplayTarget target : targets) {
            if (target == null || !displays.add(target.workspaceDisplayId)) {
                throw new IllegalArgumentException("distinct HOME workspaces are required");
            }
        }
        return new Selection(displays);
    }

    static void select(final Selection selection) throws IOException {
        if (selection == null) {
            throw new IllegalArgumentException("HOME surface is required");
        }
        apply(selection.primary != Surface.SYSTEM, selection.secondaryHome);
    }

    static void disableHomeSurfaces() throws IOException {
        apply(false, false);
    }

    private static int state(boolean enabled) {
        return enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
    }

    private static void apply(boolean phone, boolean secondary) throws IOException {
        final Context context = MagicDeskApplication.applicationContext();
        // Keep HOME identities stable throughout the lease. Replacing the
        // primary component invalidates Android's preferred Activity while
        // its package can still hold ROLE_HOME, exposing a launcher chooser.
        try {
            HomeComponents.set(context.getPackageManager(), new ComponentName(context, PhoneHomeActivity.class), state(phone),
                    new ComponentName(context, DesktopActivity.class), state(secondary));
        } catch (RuntimeException error) {
            throw new IOException(
                    "could not select HOME surfaces", error);
        }
    }
}
