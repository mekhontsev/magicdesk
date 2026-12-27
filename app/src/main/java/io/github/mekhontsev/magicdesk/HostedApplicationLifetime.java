package io.github.mekhontsev.magicdesk;

/**
 * Main-thread launch, window and tray observations; window destruction is not process
 * completion. Tray icons keep an application without windows present, as one that runs in
 * the tray does on Linux desktops.
 */
final class HostedApplicationLifetime {
    // A manager owns its server independently of the optional initial command.
    // A launched X11 desktop uses the root output and may never map a client window.
    enum Owner { MANAGER, CLIENT, ROOT_DESKTOP }

    private final Owner owner;
    private boolean hadWindows, windowsPresent, hadIcons, iconsPresent;
    private int additionalClients;
    private String launchResult;

    HostedApplicationLifetime(Owner owner) { this.owner = owner; }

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

    // The last window can disappear before its command returns a result.
    // Only automatic shutdown waits for that delivery, never an explicit Stop.
    Runnable retainClient(java.util.concurrent.Executor main, Runnable close) {
        if (owner == Owner.MANAGER) return null;
        additionalClients++;
        return () -> main.execute(() -> {
            additionalClients--;
            if (shouldClose()) close.run();
        });
    }

    boolean shouldClose() {
        return owner != Owner.MANAGER && launchFinished() && additionalClients == 0 && !windowsPresent && !iconsPresent
                && (owner == Owner.ROOT_DESKTOP || hadWindows || hadIcons);
    }
}
