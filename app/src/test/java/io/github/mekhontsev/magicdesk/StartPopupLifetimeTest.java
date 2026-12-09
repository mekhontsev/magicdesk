package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class StartPopupLifetimeTest {
    @Test public void acceptedKeyboardPopupSelectsSearchBeforeItsWindowGainsFocus() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Rect{}
                static class Panel{boolean hasWindowFocus(){return false;}}
                static class Content{
                    int requests; void prepare(boolean keyboard){} void pause(){} void focusSearch(){requests++;}
                }
                static class R{static class string{static int status_desktop_panel_unavailable;}}
                static class ShellComposition{enum Kind{START}}
                static class DesktopPanelWindowController{
                    boolean accepted=true;
                    void hide(Panel p){}
                    Object besideComponent(Object k,int w,int h,boolean e,int m,int o){return this;}
                    boolean show(Panel p,Object placement,boolean keyboard,String title){return accepted;}
                }
                class Activity{
                    DesktopPanelWindowController panels(){return panels;}
                    Rect getDesktopPanelAreaBounds(){return new Rect();} boolean isCompactDesktopPreview(){return false;}
                    String getString(int id){return "";} void setErrorStatus(String id,String detail){}
                }
                static class Ui{int desktopDp(int a,int b,boolean compact){return a;}}
                long mFocusRequest; final Panel mPanel=new Panel(); final Content mContent=new Content();
                final Ui mUi=new Ui(); final Activity mActivity=new Activity();
                final DesktopPanelWindowController panels=new DesktopPanelWindowController();
                int getWidth(Rect r){return 1;} int getHeight(Rect r){return 1;}
                public static void verify(){
                    var f=new Fixture(); f.setVisible(true,false);
                    check(f.mContent.requests==0,"pointer-only popup took focus");
                    f.setVisible(true); check(f.mContent.requests==1,"accepted popup lost its keyboard target");
                    f.panels.accepted=false; f.setVisible(true); f.setVisible(false);
                    check(f.mContent.requests==1,"hidden or refused popup took focus");
                }
                """ + RuntimeSourceFixture.methods("StartMenuController", "setVisible"));
    }

    @Test public void everyStartDismissalRetiresContentButUnrelatedPanelsDoNot() throws Exception {
        RuntimeSourceFixture.verify("""
                static class View { }
                static class Start {
                    final View view = new View(); int retired;
                    boolean ownsPanel(View p){return p==view;}
                    void onHidden(){retired++;}
                }
                Start mStartMenuController = new Start();
                Start mTaskOverviewController = new Start();
                int resets;
                void resetAltTabState(){resets++;}
                boolean mTaskbarStartHold;
                void updateTaskbarVisibilityHold(){}
                public static void verify(){
                    var f = new Fixture(); var start = f.mStartMenuController;
                    f.onPanelVisibilityChanged(start.view,true);
                    f.onPanelVisibilityChanged(f.mTaskOverviewController.view,true);
                    f.onPanelVisibilityChanged(new View(),false);
                    check(f.mTaskbarStartHold && start.retired==0 && f.resets==0,"foreign panel retired a selection");
                    f.onPanelVisibilityChanged(f.mTaskOverviewController.view,false);
                    check(f.resets==1 && start.retired==0,"switcher dismissal did not retire only Alt+Tab");
                    f.onPanelVisibilityChanged(start.view,false);
                    check(!f.mTaskbarStartHold && start.retired==1 && f.resets==1,"Start dismissal changed Alt+Tab");
                }
                """ + RuntimeSourceFixture.methods("DesktopShellActivity", "onPanelVisibilityChanged"));
    }

    @Test public void deferredTabPromotionBelongsToOneOpeningAndCurrentSection() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Panel {
                    ArrayDeque<Runnable> pending = new ArrayDeque<>();
                    boolean post(Runnable r){return pending.add(r);}
                    void drain(){while(!pending.isEmpty())pending.remove().run();}
                }
                static class Content {
                    boolean utility; int pauses, clears;
                    boolean isUtilityVisible(){return utility;}
                    void pause(){pauses++;}
                    void clearSearch(){clears++;}
                }
                final Panel mPanel=new Panel(); final Content mContent=new Content();
                long mFocusRequest; boolean shown=true; int promotions;
                boolean requested(){return shown;}
                void setVisible(boolean visible,boolean focusable){promotions++;}
                public static void verify(){
                    var f = new Fixture(); f.requestSearchFocus();
                    check(f.promotions==0,"tab reentered the window manager during click dispatch");
                    f.onHidden(); f.mPanel.drain();
                    check(f.promotions==0 && f.mContent.pauses==1,"old request promoted a reopened popup");
                    check(f.mContent.clears==1,"a dismissal kept the search");
                    f.requestSearchFocus(); f.mContent.utility=true; f.mPanel.drain();
                    check(f.promotions==0,"utility tab gained search focus");
                    f.mContent.utility=false; f.requestSearchFocus(); f.requestSearchFocus(); f.mPanel.drain();
                    check(f.promotions==1,"latest valid request was not promoted exactly once");
                }
                """ + RuntimeSourceFixture.methods("StartMenuController", "requestSearchFocus", "onHidden")
                    .replace("@Override", ""));
    }
}
