package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class StartRowContextTest {
    @Test public void recyclingAnAndroidRowRetiresTheDesktopHitTarget() throws Exception {
        RuntimeSourceFixture.verify("""
                static class View {
                    Object hover;
                    void setText(String s){} void setSelected(boolean s){} void setContentDescription(String s){}
                    void setOnClickListener(java.util.function.Consumer<View> f){}
                    void setOnLongClickListener(Object f){} void setOnContextClickListener(Object f){}
                    void setOnHoverListener(Object listener){hover=listener;}
                }
                record EntryViews(View name, View detail, View icon){}
                static class App {String packageName="old";}
                static class Task {int taskId=1;}
                static class StartMenuEntry {
                    App app; Task task; String label="item", detail="details"; String stableKey(){return label;}
                }
                static class DesktopAutomationUiRegistry { static String identitySegment(String s){return s;} }
                final Map<View,StartMenuEntry> mTargets=new WeakHashMap<>();
                View mHoveredTargetView;
                final Host mHost=new Host();
                class Host {
                    Host automation(){return this;} void register(Object... fields){}
                    void clearAppContext(View v){unregisterTarget(v);}
                }
                void openSearchResult(StartMenuEntry entry){} void bindIcon(View v,StartMenuEntry e){}
                void bindContextMenu(View v,StartMenuEntry e){if(e.app!=null){mTargets.put(v,e);v.hover=this;}}
                public static void verify(){
                    var f=new Fixture(); var row=new View(); var other=new View();
                    var views=new EntryViews(new View(),new View(),new View());
                    var app=new StartMenuEntry(); app.app=new App();
                    var linux=new StartMenuEntry();
                    f.bindEntry(row,views,app,false); f.bindEntry(other,views,app,false);
                    f.mHoveredTargetView=row; f.bindEntry(row,views,linux,false);
                    check(!f.mTargets.containsKey(row) && row.hover==null && f.mHoveredTargetView==null,
                            "Linux row still resolved previous Android application");
                    check(f.mTargets.get(other)==app && other.hover!=null,"another row was revoked");
                    f.bindEntry(row,views,app,true); check(f.mTargets.get(row)==app,"row could not be reused");
                }
                """ + RuntimeSourceFixture.methods("StartMenuContent", "bindEntry")
                    + RuntimeSourceFixture.methods("DesktopContextMenuController", "unregisterTarget"));
    }
}
