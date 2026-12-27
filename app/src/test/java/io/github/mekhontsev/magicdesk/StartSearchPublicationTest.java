package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class StartSearchPublicationTest {
    @Test public void refreshReadsEntriesOnlyForActualQueriesAndRendersOnce() throws Exception {
        RuntimeSourceFixture.verify("""
                static class StartMenuEntry {}
                enum StartEntrySource { ALL, TERMUX;
                    record Listing(StartEntrySource source, List<StartMenuEntry> entries) {
                        boolean global() { return source == ALL; }
                    }
                }
                enum StartMenuScope { DESKTOP, APPLICATIONS }
                enum RecentLaunchScope { DESKTOP }
                record Controls(RecentLaunchScope recentScope) {}
                static class ShellAccess { static boolean isReady(){return true;} }
                static class Handler {
                    void removeCallbacks(Runnable r){}
                    void postDelayed(Runnable r,long delay){}
                }
                interface Search { void cancel(); }
                interface Listener { void onResultsChanged(); }
                int reads, renders, collected, settingsReads;
                boolean mReleased, mPrepared=true; int mMode; String mSearchQuery="";
                Controls mLaunchControls=new Controls(RecentLaunchScope.DESKTOP);
                List<StartMenuEntry> entries(int mode,boolean search){reads++;return List.of(new StartMenuEntry());}
                void renderBody(){renders++;}
                final SearchOwner mSearchController = new SearchOwner();
                class SearchOwner {
                    final List<StartMenuEntry> mFileResults=new ArrayList<>(),mLocalResults=new ArrayList<>();
                    final Set<String> mDesktopApplicationPaths=new HashSet<>();
                    boolean mClosed; String mQuery;
                    final Handler mHandler=new Handler(); final Runnable mStartFileSearch=()->{};
                    final Search mFileSearch=null;
                    final long FILE_SEARCH_DEBOUNCE_MILLIS=180;
                    final StartMenuScope mScope=StartMenuScope.APPLICATIONS;
                    final Listener mListener=()->{if(!mSearchQuery.trim().isEmpty()) renderBody();};
                    StartEntrySource mSource=StartEntrySource.ALL, selected=mSource;
                    final java.util.function.Supplier<StartEntrySource.Listing> mEntries=()->
                            new StartEntrySource.Listing(selected, entries(mMode,true));
                    void collectEntries(List<StartMenuEntry> entries){collected+=entries.size();}
                    void collectSettings(){settingsReads++;} void collectActions(){} void sortLocalResults(){}
                """ + RuntimeSourceFixture.methods("StartSearchController","update","normalize") + "}\n"
                + RuntimeSourceFixture.methods("StartMenuContent","recentChanged") + """
                public static void verify(){
                    var f=new Fixture(); f.mSearchQuery=" ";
                    f.recentChanged(RecentLaunchScope.DESKTOP);
                    check(f.reads==0 && f.settingsReads==0 && f.renders==1,"empty query rebuilt catalog");
                    f.mSearchQuery="browser"; f.recentChanged(RecentLaunchScope.DESKTOP);
                    check(f.reads==1 && f.settingsReads==1 && f.collected==1 && f.renders==2,"query not read/rendered exactly once");
                    f.mSearchController.selected=StartEntrySource.TERMUX;
                    f.mSearchController.update(f.mSearchQuery);
                    check(f.collected==2 && f.settingsReads==1 && f.mSearchController.mSource==StartEntrySource.TERMUX,
                            "scoped query leaked global settings or lost the selected source");
                }
                """);
    }
}
