package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class LauncherHomeNavigationTest {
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
