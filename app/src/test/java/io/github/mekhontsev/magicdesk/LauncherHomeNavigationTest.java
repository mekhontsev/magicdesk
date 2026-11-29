package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class LauncherHomeNavigationTest {
    @Test public void onlyFreshSelectedHomeCanStartDesktopOnItsOwnDisplay() throws Exception {
        RuntimeSourceFixture.verify("""
                record Intent(boolean restore) { boolean getBooleanExtra(String key, boolean fallback) { return restore; } }
                record Display(int getDisplayId) {}
                static class Build { static class VERSION { static final int SDK_INT = 36; } }
                static class DesktopHomeRoleLease { static final String EXTRA_PRESENT_ONLY = "restore"; }
                static class RuntimeCapabilities { static boolean allowsDesktop(int sdk) { return allowed; } }
                static class RoleManager { static final String ROLE_HOME = "home"; boolean isRoleHeld(String role) { return selected; } }
                static class ShellAccess { static boolean isReady() { return ready; } }
                static class DesktopOperations {
                    static boolean isSessionTransitionInProgress() { return busy; }
                    static void startLocalDesktop(int id) { starts.add(id); }
                }
                static class DesktopSetupStatus {
                    enum State { CHECKING, READY, SETUP_REQUIRED }
                    record Snapshot(State state) {}
                    static State state = State.READY;
                    static Runnable observer;
                    static Snapshot current() { return new Snapshot(state); }
                    static void addListener(Runnable r) { observer = r; r.run(); }
                    static void removeListener(Runnable r) { check(observer == r, "wrong listener"); observer = null; }
                }
                static boolean selected = true, allowed = true, ready = true, preferred, resident, busy;
                static int display = 8;
                static java.util.List<Integer> starts = new java.util.ArrayList<>();
                static class Home {
                    int mPendingDisplay = -1;
                    final Runnable mSetupChanged = this::startWhenReady;
                    boolean prefersDesktop(Home h) {return preferred;}
                    RoleManager getSystemService(Class<RoleManager> ignored) { return new RoleManager(); }
                    boolean presentLocalWorkspace() {return resident;}
                    Display getDisplay() {return new Display(display);}
                    boolean isFinishing() {return false;}
                    boolean isDestroyed() {return false;}
                """ + RuntimeSourceFixture.methods("LauncherHomeActivity", "navigateHome", "startWhenReady", "cancelPendingStart") + """
                }
                public static void verify() {
                    Home home = new Home();
                    Intent press = new Intent(false);
                    home.navigateHome(press, true); // Start menu is the default.
                    preferred = true;
                    home.navigateHome(press, false); // Activity recreation.
                    home.navigateHome(new Intent(true), true); // Return after closing Desktop.
                    selected = false; home.navigateHome(press, true); selected = true;
                    allowed = false; home.navigateHome(press, true); allowed = true;
                    busy = true; home.navigateHome(press, true); busy = false;
                    ready = false; home.navigateHome(press, true); ready = true;
                    resident = true; check(home.navigateHome(press, true), "resident must win"); resident = false;
                    check(starts.isEmpty(), "unexpected start");
                    DesktopSetupStatus.state = DesktopSetupStatus.State.CHECKING;
                    home.navigateHome(press, true);
                    Runnable late = DesktopSetupStatus.observer;
                    home.cancelPendingStart(); // User left Home.
                    DesktopSetupStatus.state = DesktopSetupStatus.State.READY;
                    late.run();
                    check(starts.isEmpty(), "late setup stole foreground");
                    DesktopSetupStatus.state = DesktopSetupStatus.State.CHECKING;
                    home.navigateHome(press, true);
                    DesktopSetupStatus.state = DesktopSetupStatus.State.READY;
                    display = 11; DesktopSetupStatus.observer.run();
                    check(starts.isEmpty(), "started Desktop on another display");
                    home.navigateHome(press, true);
                    check(starts.equals(java.util.List.of(11)) && DesktopSetupStatus.observer == null, "exact start");
                }
                """);
    }

    @Test public void homeCanOnlyPresentAResidentOnItsOwnDisplay() throws Exception {
        RuntimeSourceFixture.verify("""
                record Display(int getDisplayId) {}
                static Display display;
                static Display getDisplay() { return display; }
                record DesktopSessionSnapshot(boolean hasHost, int target, int policy) {}
                static class DesktopRuntimeBridge {
                    static DesktopSessionSnapshot getSessionSnapshot(int id) {
                        return new DesktopSessionSnapshot(id == 7, id, 11);
                    }
                }
                static class DesktopSessionController {
                    static int presentations;
                    static boolean presentExistingSession(int target, int policy, Object callback) {
                        check(target == 7 && policy == 11, "wrong workspace");
                        presentations++;
                        return true;
                    }
                }
                static class Home {
                """ + RuntimeSourceFixture.methods("LauncherHomeActivity", "presentLocalWorkspace") + """
                }
                public static void verify() {
                    for (int id : new int[]{0, 3, 7, 0}) {
                        display = new Display(id);
                        check(new Home().presentLocalWorkspace() == (id == 7), "Home disposition");
                    }
                    check(DesktopSessionController.presentations == 1, "Home created or raised another workspace");
                }
                """);
    }
}
