package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopLayoutPublicationTest {
    @Test public void viewportAndAppearanceDeliverEachLayoutExactlyOnce() throws Exception {
        RuntimeSourceFixture.verify("""
                record DesktopViewport(int id) {}
                static class ShellLayout { record Snapshot(Integer output, Integer panelArea, Integer workArea) {} }
                static class Layout {
                    ShellLayout.Snapshot next; ShellLayout.Snapshot snapshot(){return next;}
                }
                static class Runtime {
                    int views,work; void onViewportChanged(){views++;} void onWorkAreaChanged(){work++;}
                }
                final Runtime mRuntimeState=new Runtime();
                final Layout mShellLayout=new Layout();
                DesktopViewport mViewport=new DesktopViewport(1);
                ShellLayout.Snapshot mAppliedLayout; int padding, panels, bars;
                void applyViewportPadding(){padding++;} void updatePanelBounds(){panels++;}
                void updateSystemBarBackdrops(){bars++;}
                void updateShellLayout(){if(mShellLayout.next!=mAppliedLayout)applyShellGeometry();}
                public static void verify(){
                    var f=new Fixture();
                    f.mAppliedLayout = new ShellLayout.Snapshot(1,1,1);
                    f.mShellLayout.next = new ShellLayout.Snapshot(2,1,1);
                    f.applyViewport(new DesktopViewport(2));
                    check(f.padding==1 && f.panels==1 && f.bars==1 && f.mRuntimeState.views==1,
                            "viewport projection was duplicated or lost changed output padding");
                    f.mShellLayout.next=new ShellLayout.Snapshot(2,2,2);
                    f.refreshShellLayout();
                    check(f.padding==2 && f.panels==2 && f.mRuntimeState.work==1,
                            "layout notification and appearance refresh performed duplicate work");
                    f.refreshShellLayout();
                    check(f.panels==3 && f.padding==2, "style-only projection lost or padding recomputed");
                }
                """ + RuntimeSourceFixture.methods("DesktopLayoutController",
                        "refreshShellLayout", "applyViewport", "applyShellGeometry"));
    }
}
