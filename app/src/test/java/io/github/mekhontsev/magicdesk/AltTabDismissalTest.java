package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class AltTabDismissalTest {
    @Test public void hidingTheSwitcherByAnyPathEndsTheSelection() throws Exception {
        RuntimeSourceFixture.verify("""
                static class View {}
                static class Owner {
                    final View panel = new View(); int hidden;
                    boolean ownsPanel(View value) { return value == panel; }
                    void onHidden() { hidden++; }
                }
                static Owner mTaskOverviewController = new Owner();
                static Owner mStartMenuController = new Owner();
                static int resets;
                static boolean mTaskbarStartHold;
                static void resetAltTabState() { resets++; }
                static void updateTaskbarVisibilityHold() { }
                """ + RuntimeSourceFixture.methods("DesktopShellActivity", "onPanelVisibilityChanged")
                        .replace("private void", "static void") + """
                public static void verify() {
                    onPanelVisibilityChanged(mTaskOverviewController.panel, true);
                    check(resets == 0, "showing the switcher reset the selection");
                    onPanelVisibilityChanged(mTaskOverviewController.panel, false);
                    check(resets == 1, "outside dismissal kept a hidden Alt+Tab selection");
                    check(mStartMenuController.hidden == 0, "hiding the switcher ended the Start search");
                    onPanelVisibilityChanged(mStartMenuController.panel, true);
                    check(mStartMenuController.hidden == 0, "showing Start ended its search");
                    onPanelVisibilityChanged(mStartMenuController.panel, false);
                    check(resets == 1, "another panel reset Alt+Tab");
                    check(mStartMenuController.hidden == 1, "dismissing Start kept its search");
                }
                """);
    }
}
