package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class StartMenuAnchorTest {
    @Test public void reorderingKeepsTopVisibleWithoutLosingAScrolledRow() throws Exception {
        RuntimeSourceFixture.verify("""
                record StartMenuEntry(String stableKey) {}
                record GridView(int first, boolean scrolled) {
                    int getFirstVisiblePosition() { return first; }
                    int getChildCount() { return 1; }
                    boolean canScrollVertically(int direction) { return direction < 0 && scrolled; }
                }
                public static void verify() {
                    var entries = List.of(new StartMenuEntry("a"), new StartMenuEntry("b"));
                    check(scrolledEntryKey(new GridView(0, false), entries) == null,
                            "previous first entry would hide the new pin");
                    check("a".equals(scrolledEntryKey(new GridView(0, true), entries)), "partial first row");
                    check("b".equals(scrolledEntryKey(new GridView(1, true), entries)), "scrolled past first");
                    check(scrolledEntryKey(new GridView(2, true), entries) == null, "stale row");
                }
                """ + RuntimeSourceFixture.methods("StartMenuContent", "scrolledEntryKey"));
    }

    @Test public void restorationWaitsForMeasuredColumnsAndDiscardsReplacedViews() throws Exception {
        RuntimeSourceFixture.verify("""
                static class View {
                    interface OnLayoutChangeListener {
                        void onLayoutChange(View v,int l,int t,int r,int b,int ol,int ot,int or,int ob);
                    }
                }
                static class GridView extends View {
                    OnLayoutChangeListener listener;
                    boolean measured;
                    int position=-1, offset, restores, scrolls, count=100;
                    boolean touch;
                    int getCount() { return count; }
                    boolean isInTouchMode() { return touch; }
                    void smoothScrollToPositionFromTop(int p,int o,int d) { check(measured && d==0,"scroll before measurement"); position=p;offset=o;scrolls++; }
                    void addOnLayoutChangeListener(OnLayoutChangeListener value) { listener=value; }
                    void removeOnLayoutChangeListener(OnLayoutChangeListener value) { check(listener==value,"wrong listener"); listener=null; }
                    void setSelectionFromTop(int p,int o) { check(measured,"selection before column measurement"); position=p;offset=o;restores++; }
                    void layout() { measured=true; if(listener!=null) listener.onLayoutChange(this,0,0,100,100,0,0,0,0); }
                }
                GridView mEntriesView;
                boolean mReleased;
                public static void verify() {
                    var host=new Fixture(); var grid=new GridView(); host.mEntriesView=grid;
                    host.restoreEntryAnchor(grid,19,-12);
                    check(grid.restores==0,"restored before layout"); grid.layout(); grid.layout();
                    check(grid.restores==1 && grid.position==19 && grid.offset==-12,"anchor lost or repeated");
                    var detached=new GridView(); host.mEntriesView=detached;
                    host.restoreEntryAnchor(detached,7,0); host.mEntriesView=new GridView(); detached.layout();
                    check(detached.restores==0 && detached.listener==null,"stale layout changed selection");
                    var released=host.mEntriesView; host.restoreEntryAnchor(released,1,0); host.mReleased=true; released.layout();
                    check(released.restores==0 && released.listener==null,"released host changed selection");
                    host.mReleased=false;
                    // Touch mode keeps no selected item: restore the scroll position without selecting.
                    var touched=new GridView(); touched.touch=true; host.mEntriesView=touched;
                    host.restoreEntryAnchor(touched,5,-3); touched.layout();
                    check(touched.restores==0 && touched.scrolls==1 && touched.position==5 && touched.offset==-3,"touch-mode anchor");
                    // An anchor beyond the refreshed adapter is discarded instead of selecting a missing item.
                    var shrunk=new GridView(); shrunk.count=4; host.mEntriesView=shrunk;
                    host.restoreEntryAnchor(shrunk,4,0); shrunk.layout();
                    check(shrunk.restores==0 && shrunk.scrolls==0,"stale position restored");
                }
                """ + RuntimeSourceFixture.methods("StartMenuContent", "restoreEntryAnchor"));
    }
}
