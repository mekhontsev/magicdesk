package io.github.mekhontsev.magicdesk;

/**
 * Tells the recents self-test whether Android can exempt a task from recents trimming, which
 * the privileged service does for Desktop windows on the home display.
 */
public final class DesktopSelfTestRecentsCommand {
    static final String AVAILABLE = "recents-trim-exemption=available";
    static final String UNAVAILABLE = "recents-trim-exemption=unavailable";

    private DesktopSelfTestRecentsCommand() {}

    public static void main(final String[] args) {
        try {
            System.out.println(FrameworkRuntime.current().windowing().supportsRecentsTrimExemption()
                    ? AVAILABLE : UNAVAILABLE);
        } catch (RuntimeException error) {
            System.err.println("recents trim exemption probe failed: " + error);
            System.exit(1);
        }
    }
}
