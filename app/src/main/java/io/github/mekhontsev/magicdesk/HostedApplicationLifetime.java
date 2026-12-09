package io.github.mekhontsev.magicdesk;

/**
 * Main-thread launch, window and tray observations; window destruction is not process
 * completion. Tray icons keep an application without windows present, as one that runs in
 * the tray does on Linux desktops.
 */
final class HostedApplicationLifetime {
    private boolean hadWindows, windowsPresent, launchFinished, hadIcons, iconsPresent;

    void windows(boolean present, boolean mapped) {
        windowsPresent = present;
        hadWindows |= mapped;
    }

    void icons(boolean present) {
        iconsPresent = present;
        hadIcons |= present;
    }

    void completeLaunch() { launchFinished = true; }
    boolean hadWindows() { return hadWindows; }
    boolean launchFinished() { return launchFinished; }
    boolean quiescent() { return (hadWindows || hadIcons) && !windowsPresent && !iconsPresent && launchFinished; }
}
