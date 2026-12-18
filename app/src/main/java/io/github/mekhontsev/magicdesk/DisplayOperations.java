package io.github.mekhontsev.magicdesk;

import java.io.IOException;

/** Display resources can be prepared without starting any desktop runtime. */
final class DisplayOperations {
    private DisplayOperations() { }

    static void sendKeys(int displayId, int... keys) throws IOException {
        if (displayId < 0) throw new IOException("Missing target display");
        final var output = DisplayPresentations.forOutput(displayId);
        if (output != null && output.fullscreen && output.visible)
            throw new IOException("Display " + displayId
                    + " is a Viewer output; address keyboard input to source display " + output.source.id);
        ShellAccess.sendDisplayKeys(displayId, keys);
    }

    interface DisplayCallback {
        void onComplete(DesktopDisplayInfo display, String error);
    }

    interface DisplayCatalogCallback {
        void onComplete(DesktopDisplayInfo[] displays, String error);
    }

    static void readDisplays(final DisplayCatalogCallback callback) {
        TaskCommandQueue.execute(() -> {
            final DesktopDisplayInfo[] displays;
            try {
                displays = DesktopDisplayCatalog.read();
            } catch (IOException | RuntimeException error) {
                callback.onComplete(new DesktopDisplayInfo[0], ShellAccess.usefulMessage(error));
                return;
            }
            callback.onComplete(displays, null);
        });
    }

    /** A window's private source is never a user-created display profile. */
    static ApplicationDisplay openWindow(VirtualDisplaySpec spec, AndroidWindowTarget grant,
            Runnable disconnected) throws IOException {
        return ShellAccess.openWindowDisplay(spec, grant, disconnected);
    }

    static void createDisplay(final VirtualDisplaySpec spec, final boolean preview,
            final DisplayCallback callback) {
        TaskCommandQueue.execute(() -> {
            DesktopDisplayInfo display = null;
            String failure = null;
            try {
                if (preview) spec.requireOverlayCompatible();
                display = preview
                        ? DesktopDisplayCatalog.require(SimulatedDesktopDisplayController.create(spec), null)
                        : ShellAccess.createVirtualDisplay(spec);
                if (!DisplayProfileStore.save(DisplayProfiles.createdProfile(display, spec))) {
                    throw new IOException("Display created, but its profile could not be saved; display retained: "
                            + display.id + " [" + display.uniqueId + "]");
                }
                VirtualDisplayPreferences.save(MagicDeskApplication.applicationContext(), spec);
            } catch (IOException | RuntimeException error) {
                CompatibilityDiagnostics.record("DISPLAY-VIRTUAL-001",
                        "Could not create virtual display", error.getMessage(), error);
                failure = ShellAccess.usefulMessage(error);
            }
            callback.onComplete(display, failure);
        });
    }

}
