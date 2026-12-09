package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopUiRetirementTest {
    @Test public void workspaceLosesItsGridBeforeRetiringIndependentOwners() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                Object mGrid=new Object();
                List<String> events=new ArrayList<>();
                final IllegalStateException failure=new IllegalStateException("open dialog");
                class Owner{
                    String name; Owner(String n){name=n;}
                    void close(){check(mGrid==null,"grid remained published");events.add(name);if(this==mOpenWith)throw failure;}
                    void shutdownNow(){close();} void release(){close();}
                }
                Owner mContentRequests=new Owner("requests"),mOpenWith=new Owner("dialog"),mContentWorker=new Owner("worker"),
                      mFolder=new Owner("folder"),mWidgets=new Owner("widgets");
                public static void verify(){var f=new Fixture();
                    try{f.release();throw new AssertionError("release failure hidden");}
                    catch(IllegalStateException e){check(e==f.failure,"wrong failure");}
                    check(f.events.equals(List.of("requests","dialog","worker","folder","widgets")),"leaked children: "+f.events);
                }
                """+RuntimeSourceFixture.topLevelMethods("DesktopWorkspaceController","release"),"ResourceCleanup");
    }

    @Test public void explicitCloseAndActivityDestructionRetireEachOwnerOnceDespiteFailure() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class Owner {
                    int releases, unlistens;
                    Runnable hook = () -> {};
                    Owner catalog = this;
                    void release(){ releases++; hook.run(); }
                    void stop(){release();} void close(){release();}
                    Owner shellScope(){return this;}
                    void unlisten(Runnable listener){unlistens++;}
                }
                static class GraphicalShells {
                    static int releases;
                    static void releaseHost(Fixture f){releases++; if(releases==1)f.releaseDesktopUiWindows();}
                }
                Owner mShellTasks=new Owner(), mDesktopPanelWindowController=new Owner(), mTaskbarRevealController=new Owner(),
                    mShellPresentation=new Owner(), mHomeSurfaceHost=new Owner(), mDesktopLayout=new Owner(),
                    mTaskbarHost=new Owner(), mDesktopWallpaperController=new Owner(), mTaskbarController=new Owner(),
                    mTitleBand=new Owner();
                Runnable mShellObservation=()->{};
                boolean mDesktopUiWindowsReleased, mDesktopHostReady=true;
                public static void verify(){
                    var f=new Fixture(); var early=f.mShellTasks; var late=f.mDesktopWallpaperController;
                    var panels=f.mDesktopPanelWindowController; var presentation=f.mShellPresentation;
                    var titleBand=f.mTitleBand;
                    var failure=new IllegalStateException("one release failed");
                    early.hook=()->{throw failure;};
                    try {f.releaseDesktopUiWindows();throw new AssertionError("error hidden");}
                    catch(IllegalStateException e){check(e==failure,"wrong failure");}
                    check(early.releases==1 && late.releases==1 && f.mTaskbarController.releases==1
                            && titleBand.releases==1 && f.mTitleBand==null,
                            "one exception stranded sibling windows");
                    check(GraphicalShells.releases==1 && !f.mDesktopHostReady, "revoked host was still live");
                    check(early.unlistens==1 && presentation.unlistens==1 && panels.unlistens==1,
                            "shell observation was not removed from all its owners");
                    f.releaseDesktopUiWindows();
                    check(f.mDesktopLayout.releases==1 && f.mTaskbarController.releases==1
                            && GraphicalShells.releases==1 && f.mDesktopWallpaperController==null,
                            "Activity teardown repeated release or retained a producer");
                }
                """ + RuntimeSourceFixture.methods("DesktopShellActivity", "releaseDesktopUiWindows"), "ResourceCleanup");
    }
}
