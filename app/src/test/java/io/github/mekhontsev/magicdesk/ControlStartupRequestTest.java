package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ControlStartupRequestTest {
    @Test public void panelStatusTracksLiveWorkspacesWithoutReopeningTheActivity() throws Exception {
        RuntimeSourceFixture.verify("""
                static class R { static class string {
                    static int access_restart_required=1, status_phone_screen_off=2,
                            control_status_desktop_active=3, control_status_ready=4;
                } }
                static class DesktopEngine { static boolean active; static boolean hasAny() { return active; } }
                static class RuntimeLimits { static boolean restartRequired(Object a) { return false; } }
                static class PhoneDisplayGuard { static boolean off; static boolean isScreenOff() { return off; } }
                String getString(int resource) { return Integer.toString(resource); }
                String mStatus;
                void refresh() {}
                public static void verify() {
                    Fixture f = new Fixture();
                    check(f.panelStatus().equals("4"), "empty panel not ready");
                    DesktopEngine.active = true;
                    check(f.panelStatus().equals("3"), "background launch missed");
                    f.mStatus = "closing";
                    check(f.panelStatus().equals("closing"), "lost operation status");
                    PhoneDisplayGuard.off = true;
                    check(f.panelStatus().equals("2"), "screen-off state hidden by operation status");
                    PhoneDisplayGuard.off = false;
                    f.resetSessionStatus();
                    check(f.panelStatus().equals("3"), "close hid another live workspace");
                    DesktopEngine.active = false;
                    check(f.panelStatus().equals("4"), "last close left a stale active status");
                }
                """ + RuntimeSourceFixture.methods("ControlActivity", "panelStatus", "resetSessionStatus"));
    }

    @Test public void failedPrerequisiteCheckOffersAnExplicitChoiceBeforeSetup() throws Exception {
        RuntimeSourceFixture.verify("""
                boolean mStartupAuditRunning = true, unavailable;
                Runnable mStartupRequest = () -> { throw new AssertionError("launch ran"); };
                final Profile mSessionProfile = new Profile();
                int redirects;
                Runnable setup;
                void showDesktopOptions(Runnable action) { setup = action; }
                boolean isActivityUnavailable() { return unavailable; }
                void startActivity(Intent intent) {
                    check(intent.profile == mSessionProfile, "selected startup profile lost");
                    redirects++;
                }
                static class Intent { Profile profile; }
                static class Profile {
                    void writeToIntent(Intent intent) { intent.profile = this; }
                }
                static class DeviceSetupActivity {
                    static Intent createLaunchIntent(Object context) { return new Intent(); }
                }
                public static void verify() {
                    Fixture f = new Fixture();
                    f.offerDesktopOptionsAfterFailedAudit();
                    check(!f.mStartupAuditRunning && f.mStartupRequest == null,
                            "failed startup retained its pending request");
                    check(f.redirects == 0 && f.setup != null, "failed System launch forced setup or hid alternatives");
                    f.setup.run();
                    check(f.redirects == 1, "setup was not shown");
                    f.setup = null;
                    f.unavailable = true;
                    f.offerDesktopOptionsAfterFailedAudit();
                    check(f.redirects == 1 && f.setup == null, "destroyed Activity opened setup");
                }
                """ + RuntimeSourceFixture.methods("ControlActivity", "offerDesktopOptionsAfterFailedAudit"));
    }

    @Test public void authorizationContinuesExactRequestOnlyOnce() throws Exception {
        RuntimeSourceFixture.verify("""
                boolean mStartupPrepared;
                Runnable mStartupRequest;
                boolean unavailable;
                boolean isActivityUnavailable() { return unavailable; }
                static class DeviceSetupManager {
                    static int authorized;
                    static void authorizeRuntime(Object context) { authorized++; }
                }
                public static void verify() {
                    Fixture f = new Fixture();
                    int[] launches = {0};
                    f.mStartupRequest = () -> launches[0]++;
                    f.finishStartup();
                    check(launches[0] == 0, "request ran before successful audit");
                    f.mStartupPrepared = true;
                    f.finishStartup();
                    f.finishStartup();
                    check(launches[0] == 1 && DeviceSetupManager.authorized == 1,
                            "authorization lost or repeated the selected launch mode");
                    check(f.mStartupRequest == null, "completed request retained its Activity");
                    f.mStartupPrepared = true;
                    f.unavailable = true;
                    f.mStartupRequest = () -> launches[0]++;
                    f.finishStartup();
                    check(launches[0] == 1, "destroyed panel launched a workspace");
                }
                """ + RuntimeSourceFixture.methods("ControlActivity", "finishStartup"));
    }
}
