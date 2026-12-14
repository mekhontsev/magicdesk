package io.github.mekhontsev.magicdesk;

/**
 * Main-thread launch, window and tray observations; window destruction is not process
 * completion. Tray icons keep an application without windows present, as one that runs in
 * the tray does on Linux desktops.
 */
final class HostedApplicationLifetime {
    private boolean hadWindows, windowsPresent, hadIcons, iconsPresent;
    private String launchResult;

    void windows(boolean present, boolean primaryMapped) {
        windowsPresent = present;
        hadWindows |= primaryMapped;
    }

    void icons(boolean present) {
        iconsPresent = present;
        hadIcons |= present;
    }

    // A successful launcher may exit before its child maps. Only a failed launch
    // ends the window wait. Later commands must never overwrite that result.
    void completeLaunch(String error) { launchResult = error; }
    String windowWaitFailure() {
        return launchResult == null || hadWindows || iconsPresent ? "" : launchResult;
    }
    boolean hasIcons() { return iconsPresent; }
    boolean hadWindows() { return hadWindows; }
    boolean launchFinished() { return launchResult != null; }
    boolean quiescent() { return (hadWindows || hadIcons) && !windowsPresent && !iconsPresent && launchFinished(); }
}
