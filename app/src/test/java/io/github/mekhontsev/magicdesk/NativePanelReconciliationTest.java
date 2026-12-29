package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class NativePanelReconciliationTest {
    @Test public void obsoletePanelsAreRevokedBeforeEitherReleaseCanCallBack() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class DesktopTaskbarHost { record Panel(String id, Object view) {} }
                class NativePanel {
                    DesktopTaskbarHost.Panel definition; int releases; Runnable releaseHook = () -> {};
                    NativePanel(DesktopTaskbarHost.Panel p) { definition = p; }
                    void release() { releases++; releaseHook.run(); }
                }
                final Map<String, NativePanel> mPanels = new LinkedHashMap<>();
                long mPanelGeneration;
                public static void verify() {
                    Fixture f = new Fixture();
                    var old = new DesktopTaskbarHost.Panel("dock", new Object());
                    var gone = new DesktopTaskbarHost.Panel("gone", new Object());
                    var keep = new DesktopTaskbarHost.Panel("keep", new Object());
                    f.attachPanels(List.of(old,gone,keep));
                    var dock = f.mPanels.get("dock"); var removed = f.mPanels.get("gone");
                    var kept = f.mPanels.get("keep");
                    var failure = new IllegalStateException("detach failed");
                    boolean[] obsoleteVisible = {false};
                    removed.releaseHook = () -> {
                        obsoleteVisible[0] = f.mPanels.containsValue(removed) || f.mPanels.containsValue(dock);
                        throw failure;
                    };
                    var next = List.of(keep, new DesktopTaskbarHost.Panel("dock", new Object()));
                    try { f.attachPanels(next); throw new AssertionError("failure lost"); }
                    catch (IllegalStateException e) { check(e == failure, "wrong failure"); }
                    check(!obsoleteVisible[0], "obsolete panels remained addressable during release");
                    check(removed.releases == 1 && dock.releases == 1, "one failed removal stranded its sibling");
                    f.attachPanels(next);
                    check(f.mPanels.size() == 2 && f.mPanels.get("dock").definition == next.get(1)
                        && f.mPanels.get("keep") == kept && kept.releases == 0
                        && dock.releases == 1 && removed.releases == 1, "retry replaced or released the wrong view");
                    var newer = new DesktopTaskbarHost.Panel("dock", new Object());
                    f.mPanels.get("dock").releaseHook = () -> f.attachPanels(List.of(newer));
                    f.attachPanels(List.of(new DesktopTaskbarHost.Panel("dock", new Object())));
                    check(f.mPanels.size()==1 && f.mPanels.get("dock").definition==newer,
                            "obsolete reconciliation overwrote the layout chosen during detach");
                }
                """ + RuntimeSourceFixture.methods("DesktopChromePanels", "attachPanels"), "ResourceCleanup");
    }

    @Test public void nativeInputRegionAcknowledgesOnlyAcceptedPublication() throws Exception {
        RuntimeSourceFixture.verify("""
                static class android { static class os { static class Build { static class VERSION { static final int SDK_INT=36; }}}}
                static class Region {
                    int right; void set(int l,int t,int r,int b){right=r;} void set(Region r){right=r.right;}
                    @Override public boolean equals(Object other){return other instanceof Region r && right==r.right;}
                }
                final Region inputRegion = new Region(), panelInput = new Region(), lastInputRegion = new Region();
                boolean inputRegionApplied, mEdgeHidden = true, reject=true; int calls;
                Fixture dock = this;
                void input(Region region) {} int getWidth(){return 3;} int getHeight(){return 4;}
                Fixture getRootSurfaceControl(){return this;}
                void setTouchableRegion(Region region){calls++; if(reject)throw new IllegalStateException();}
                public static void verify(){
                    var f=new Fixture();
                    try { f.updateInputRegion(); throw new AssertionError("ignored refusal"); }
                    catch(IllegalStateException expected){}
                    f.reject=false; f.updateInputRegion(); f.updateInputRegion();
                    check(f.calls==2 && f.inputRegionApplied, "failed publication was cached or success repeated");
                }
                """ + RuntimeSourceFixture.methods("DesktopChromePanels", "updateInputRegion"));
    }

    @Test public void unchangedDesiredLayoutRetriesOnlyUnacknowledgedWork() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", "static "
                + RuntimeSourceFixture.nestedClass("DesktopTaskbarHost","DesktopTaskbarHost") + """
                static class View {}
                static class Display { static final int INVALID_DISPLAY = -1; }
                static class MotionEvent {}
                static class ShellPanel { enum Edge { TOP } }
                record ShellBounds(int left,int top,int right,int bottom) {}
                static class PanelGeometry {
                    static ShellBounds expanded(ShellBounds paint, ShellBounds output, int overflow) { return paint; }
                }
                static class Rect {
                    int left,top,right,bottom;
                    Rect() {} Rect(int l,int t,int r,int b) {} Rect(Rect r) {}
                    boolean isEmpty() { return false; } boolean contains(Rect r) { return true; }
                }
                static class DesktopChromePanels {
                    int attached, drawn, detached; boolean rejectLayout, rejectDraw;
                    void attachPanels(List<DesktopTaskbarHost.Panel> panels) {
                        attached++; if(rejectLayout) throw new IllegalStateException("layout");
                    }
                    void setPresentation(boolean show, boolean hide,int height,String pointer) {
                        drawn++; if(rejectDraw) throw new IllegalStateException("present");
                    }
                    void retireChromeHost() {} void detachPanels() { detached++; } boolean containsInput(float x,float y) { return false; }
                }
                public static void verify() {
                    var a = new DesktopChromePanels(); DesktopTaskbarHost.registerActivity(1,a);
                    var bounds = new int[1]; var h = new DesktopTaskbarHost(1, ignored -> bounds[0]++);
                    var r = new Rect(); var p = new DesktopTaskbarHost.Panel("a",new View(),ShellPanel.Edge.TOP,r,r,r,0);
                    h.attachPanels(List.of(p)); int before = bounds[0];
                    var panel = new DesktopChromePanels();
                    var local = new DesktopTaskbarHost(1, null);
                    local.bindLocal(panel);
                    local.attachPanels(List.of(p));
                    local.setPresented(false);
                    local.release();
                    check(panel.attached==1 && panel.drawn==2 && panel.detached==1, "local lifecycle lost");
                    check(a.attached==1 && a.drawn==1 && a.detached==0, "local workspace claimed managed chrome");
                    a.rejectLayout = true;
                    try { h.updatePanels(List.of()); throw new AssertionError("ignored layout failure"); }
                    catch (IllegalStateException expected) {}
                    check(bounds[0]==before, "refused layout advertised new interaction bounds");
                    a.rejectLayout = false;
                    h.updatePanels(List.of());
                    check(a.attached==3 && bounds[0]==before+1, "same layout suppressed its retry or duplicated bounds");
                    a.rejectDraw = true;
                    try { h.setReveal(true,3,"a"); throw new AssertionError("ignored presentation failure"); }
                    catch (IllegalStateException expected) {}
                    a.rejectDraw = false; int beforeDraw=a.drawn;
                    h.setReveal(true,3,"a"); h.setReveal(true,3,"a"); h.updatePanels(List.of());
                    check(a.drawn==beforeDraw+1 && a.attached==3, "draw retry lost or resubmitted healthy layout");
                }
                """, "ResourceCleanup");
    }
}
