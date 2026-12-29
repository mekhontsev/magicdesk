package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import org.junit.Test;

public final class ComposedWorkspaceTest {
    @Test public void resizeAnchorsOppositeEdgesAndReservesTheWholeClientArea() {
        var g = new WorkspaceGeometry(1440, 840, 182, 128);
        var b = g.initial(0);
        int corner = WorkspaceGeometry.LEFT | WorkspaceGeometry.TOP;
        assertEquals(corner, WorkspaceGeometry.edges(-3, 10, 960, 630, 1, 8));
        assertEquals(0, WorkspaceGeometry.edges(958, 628, 960, 630, 1, 8));
        assertEquals(0, WorkspaceGeometry.edges(-9, 20, 960, 630, 1, 8));
        assertEquals(WorkspaceGeometry.RIGHT, WorkspaceGeometry.edges(962, 50, 960, 630, 0, 8));
        assertEquals(new WorkspaceGeometry.Box(0, 0, 1200, 735), g.resize(b, corner, -300, -110));
        assertEquals(new WorkspaceGeometry.Box(1018, 607, 182, 128), g.resize(b, corner, 1200, 800));
        assertEquals(new WorkspaceGeometry.Box(240, 20, 960, 715), g.resize(b, WorkspaceGeometry.TOP, 999, -85));
    }

    @Test public void maximizeAndSnapDoNotChangeTheSavedProportions() {
        var geometry = new WorkspaceGeometry(1440, 840, 182, 128);
        var original = geometry.initial(0);
        assertEquals(new WorkspaceGeometry.Box(240, 105, 960, 630), original);
        var corner = geometry.fit(original.move(3100, 1300));
        assertEquals(new WorkspaceGeometry.Box(480, 210, 960, 630), corner);
        assertEquals(corner, geometry.resize(corner, WorkspaceGeometry.RIGHT | WorkspaceGeometry.BOTTOM, 100, 100));
        assertEquals(new WorkspaceGeometry.Box(480, 210, 182, 128), geometry.resize(corner, WorkspaceGeometry.RIGHT | WorkspaceGeometry.BOTTOM, -2000, -2000));
        var stored = RelativeWindowBounds.from(480, 210, 1440, 840, 0, 0, 1440, 840);
        assertArrayEquals(new int[] {300, 360, 900, 1440}, stored.resolve(0, 0, 900, 1440));
        var tiny = new WorkspaceGeometry(150, 100, 182, 128);
        assertEquals(new WorkspaceGeometry.Box(0, 0, 150, 100), tiny.initial(36));
    }

    @Test public void showDesktopAndClosingWhileHiddenPreserveOnlyLiveTasks() throws Exception {
        RuntimeSourceFixture.verify("""
            static class View { static final int VISIBLE=0, INVISIBLE=4; }
            static class Projection {
                boolean shown = true;
                void order(int index) { check(index < 0, "surface above controls"); }
                void visible(boolean visible) { shown = visible; }
            }
            static class ComposedWindow {
                boolean minimized, active, released;
                Projection projection = new Projection();
                void setVisibility(int state) { check((state == View.VISIBLE) != minimized, "view state"); }
                void active(boolean value) { active = value; }
                void bringToFront() {}
                void release(Throwable failure) { check(!released, "double release"); released = true; }
            }
            List<ComposedWindow> stack = new ArrayList<>(), hidden = new ArrayList<>();
            ComposedWindow active;
            boolean closed;
            Fixture host = this, layer = this;
            void hideAllPanels() {}
            void removed(ComposedWindow w) {}
            void removeView(ComposedWindow w) {}
            void publish() {
                for (var w:stack) {
                    check(!w.released && w.active == (active==w), "stale focus");
                    check(w.minimized != w.projection.shown, "hidden projection");
                }
            }
            """ + RuntimeSourceFixture.methods("ComposedWorkspace", "activate", "deactivate", "visible",
                    "minimize", "activateNext", "showDesktop", "remove") + """
            public static void verify() {
                var f = new Fixture();
                var a = new ComposedWindow(); var b = new ComposedWindow(); var c = new ComposedWindow();
                f.stack.addAll(List.of(a,b,c));
                f.activate(a); f.activate(b); f.activate(c);
                f.minimize(c); check(f.active == b, "lost previous task");
                f.showDesktop(); check(f.active == null && f.hidden.size()==2, "wrong visible set");
                f.remove(b,null); check(!f.hidden.contains(b), "retained closed window");
                f.showDesktop(); check(f.active == a && c.minimized, "restored a previously minimized task");
                f.deactivate(); f.showDesktop(); f.activate(c);
                check(f.active == c && a.minimized && f.hidden.isEmpty(), "activation did not end show-desktop");
                f.remove(c,null); check(f.active == null, "implicitly restored minimized task");
                f.activate(c); check(f.active == null, "late callback resurrected closed window");
            }
            """);
    }
}
