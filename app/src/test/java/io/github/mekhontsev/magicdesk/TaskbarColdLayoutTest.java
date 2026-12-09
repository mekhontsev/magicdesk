package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class TaskbarColdLayoutTest {
    @Test public void layoutCanMeasureThePanelBeforeItsViewsExist() throws Exception {
        RuntimeSourceFixture.verify("""
                enum Kind { QUICK_CONTROLS, PHONE_SCREEN, TASKS, START, SPACER, CLOCK, BATTERY, NOTIFICATIONS }
                static class ShellComposition {
                    enum Clock { TIME, DATE }
                    enum Battery { ICON, BOTH, PERCENT }
                    record Component(Kind type, int widthDp) {
                        String label() { return ""; }
                        Clock clock() { return Clock.TIME; }
                        Battery battery() { return Battery.ICON; }
                    }
                }
                record ShellPanel(boolean vertical, List<ShellComposition.Component> components) {
                    ShellPanel edge() { return this; }
                }
                static class Metrics {
                    int itemExtent(){return 48;} float contentScale(){return 1;}
                    int scaled(int v){return v;}
                }
                static class ImageButton {}
                static class Activity { boolean isCompactDesktopPreview(){return false;} }
                static class Tray {
                    boolean hidden(Kind kind){return kind==Kind.BATTERY;}
                    int buttonCount(){return 3;}
                }
                final Map<Kind,Object> mComponents = new HashMap<>();
                final Map<Kind,Integer> mNaturalWidths = new HashMap<>();
                final Activity mActivity = new Activity();
                boolean mCreated, mPhoneActionVisible; int mItemCount; Tray mTray;
                boolean themeShows(ShellComposition.Component item){return true;}
                int dp(int n){return n;} int panelPadding(ShellPanel p){return 0;}
                Metrics metrics(ShellPanel p){return new Metrics();}
                public static void verify(){
                    var f = new Fixture();
                    var panel = new ShellPanel(false,List.of(new ShellComposition.Component(Kind.BATTERY,32),
                            new ShellComposition.Component(Kind.QUICK_CONTROLS,0)));
                    check(f.contentLength(panel,true)==80,"cold layout must not require attached views");
                    f.mTray=new Tray(); f.mCreated=true;
                    check(f.contentLength(panel,false)==144,"live layout must account for overflow and tray icons");
                }
                """ + RuntimeSourceFixture.methods("TaskbarController", "contentLength", "componentVisible",
                        "componentLength", "trayButtonExtent"));
    }
}
