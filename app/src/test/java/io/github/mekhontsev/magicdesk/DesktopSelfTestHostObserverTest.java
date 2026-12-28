package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopSelfTestHostObserverTest {
    @Test public void onlyTheSelectedDesktopHostProvidesEvidence() throws Exception {
        RuntimeSourceFixture.verify("static " + RuntimeSourceFixture.nestedClass(
                "DesktopSelfTestHostObserver", "DesktopSelfTestHostObserver") + """
                static class SystemClock { static long uptimeMillis() { return 10; } }
                static class DesktopSelfTestRunState { static void stage(long id, String label) {} }
                static class DesktopSelfTestTaskStackGuard { static void stage(String label) {} }
                static class ViewTreeObserver {
                    interface OnPreDrawListener { boolean onPreDraw(); }
                    List<OnPreDrawListener> listeners = new ArrayList<>();
                    boolean isAlive() { return true; }
                    void addOnPreDrawListener(OnPreDrawListener l) { listeners.add(l); }
                    void removeOnPreDrawListener(OnPreDrawListener l) { listeners.remove(l); }
                    void draw() { for (var l : List.copyOf(listeners)) l.onPreDraw(); }
                }
                static class View {
                    final ViewTreeObserver observer = new ViewTreeObserver();
                    ViewTreeObserver getViewTreeObserver() { return observer; }
                    View getDecorView() { return this; }
                }
                static class DesktopShellActivity {
                    final View decor = new View();
                    int display; boolean multiWindow;
                    DesktopShellActivity(int display) { this.display = display; }
                    int getCurrentDisplayId() { return display; }
                    int getTaskId() { return 42; }
                    boolean isInMultiWindowMode() { return multiWindow; }
                    boolean isDesktopHostReady() { return true; }
                    boolean isTaskbarPolicyVisible() { return true; }
                    View getWindow() { return decor; }
                    void draw() { decor.observer.draw(); }
                }
                public static void verify() {
                    var home = new DesktopShellActivity(0);
                    home.multiWindow = true;
                    DesktopSelfTestHostObserver.begin(1);
                    DesktopSelfTestHostObserver.expectWorkspace(7);
                    var delegate = new DesktopShellActivity(7);
                    DesktopSelfTestHostObserver.hostCreated(home);
                    DesktopSelfTestHostObserver.modeChanged(delegate);
                    DesktopSelfTestHostObserver.modeChanged(home);
                    home.draw(); delegate.draw();
                    check(!DesktopSelfTestHostObserver.finish().hostSeen,
                            "unrelated HOME supplied the sole host frame");

                    var desktop = new DesktopShellActivity(7);
                    var replacement = new DesktopShellActivity(7);
                    DesktopSelfTestHostObserver.begin(2);
                    DesktopSelfTestHostObserver.expectWorkspace(7);
                    DesktopSelfTestHostObserver.hostCreated(desktop);
                    desktop.draw();
                    DesktopSelfTestHostObserver.noteAltTabPanelShown(home, 11);
                    DesktopSelfTestHostObserver.noteAltTabSelectionChanged(delegate, 33);
                    DesktopSelfTestHostObserver.noteTaskbarVisibilityChanged(delegate, false);
                    check(DesktopSelfTestHostObserver.altTabPanelGeneration() == 0
                            && DesktopSelfTestHostObserver.altTabSelectionGeneration() == 0
                            && DesktopSelfTestHostObserver.taskbarHiddenGeneration() == 0,
                            "foreign input counted");
                    DesktopSelfTestHostObserver.noteAltTabPanelShown(desktop, 17);
                    DesktopSelfTestHostObserver.noteTaskbarVisibilityChanged(desktop, false);
                    check(DesktopSelfTestHostObserver.altTabSelectedTaskId() == 17
                            && DesktopSelfTestHostObserver.altTabSelectionGeneration() == 1
                            && DesktopSelfTestHostObserver.taskbarHiddenGeneration() == 1,
                            "missing local evidence");
                    DesktopSelfTestHostObserver.modeChanged(desktop);
                    desktop.multiWindow = true;
                    DesktopSelfTestHostObserver.hostCreated(replacement);
                    desktop.draw(); replacement.draw();
                    DesktopSelfTestHostObserver.modeChanged(replacement);
                    replacement.display = 0;
                    replacement.draw();
                    var observed = DesktopSelfTestHostObserver.finish();
                    check(observed.hostSeen && observed.recreated && observed.moved
                            && !observed.renderedFreeform, observed.detail);

                    replacement.display = 7;
                    DesktopSelfTestHostObserver.begin(3);
                    DesktopSelfTestHostObserver.expectWorkspace(7);
                    DesktopSelfTestHostObserver.hostCreated(replacement);
                    DesktopSelfTestHostObserver.begin(4);
                    DesktopSelfTestHostObserver.expectWorkspace(7);
                    DesktopSelfTestHostObserver.hostCreated(replacement);
                    replacement.multiWindow = true;
                    replacement.draw();
                    observed = DesktopSelfTestHostObserver.finish();
                    check(observed.hostSeen && observed.renderedFreeform && !observed.recreated
                            && !observed.moved, observed.detail);
                }
                """);
    }
}
