package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class StartSearchPublicationTest {
    @Test public void refreshReadsEntriesOnlyForActualQueriesAndRendersOnce() throws Exception {
        RuntimeSourceFixture.verify("""
                static class StartMenuEntry {}
                enum StartMenuScope { DESKTOP, APPLICATIONS }
                enum RecentLaunchScope { DESKTOP }
                record Controls(RecentLaunchScope recentScope) {}
                static class ShellAccess { static boolean isReady(){return true;} }
                static class Handler {
                    void removeCallbacks(Runnable r){}
                    void postDelayed(Runnable r,long delay){}
                }
                interface Search { void cancel(); }
                static class RecentApplicationStore { record Entry() {} }
                static class RecentApplications {
                    static List<RecentApplicationStore.Entry> entries(RecentLaunchScope scope) { return List.of(); }
                }
                static class StartSearchRanking {
                    record Result(StartMenuEntry entry) {}
                    static final Comparator<Result> ORDER = (a, b) -> 0;
                    final String query;
                    StartSearchRanking(String query, List<RecentApplicationStore.Entry> recents) {
                        this.query = query.trim();
                    }
                    String query() { return query; }
                }
                interface Listener { void onResultsChanged(); }
                int reads, renders, collected;
                boolean mReleased, mPrepared=true; int mMode; String mSearchQuery="";
                Controls mLaunchControls=new Controls(RecentLaunchScope.DESKTOP);
                List<StartMenuEntry> entries(int mode,boolean search){reads++;return List.of(new StartMenuEntry());}
                void renderBody(){renders++;}
                final SearchOwner mSearchController = new SearchOwner();
                class SearchOwner {
                    final List<StartMenuEntry> mFileResults=new ArrayList<>(),mLocalResults=new ArrayList<>();
                    final Set<String> mDesktopApplicationPaths=new HashSet<>();
                    boolean mClosed; String mQuery; StartSearchRanking mRanking;
                    final Handler mHandler=new Handler(); final Runnable mStartFileSearch=()->{};
                    final Search mFileSearch=null;
                    final long FILE_SEARCH_DEBOUNCE_MILLIS=180;
                    final StartMenuScope mScope=StartMenuScope.APPLICATIONS;
                    final Listener mListener=()->{if(!mSearchQuery.trim().isEmpty()) renderBody();};
                    final java.util.function.Supplier<List<StartMenuEntry>> mEntries=()->entries(mMode,true);
                    void collectEntries(List<StartMenuEntry> entries, List<StartSearchRanking.Result> candidates){
                        collected+=entries.size();
                        for (var entry : entries) candidates.add(new StartSearchRanking.Result(entry));
                    }
                    void collectSettings(List<StartSearchRanking.Result> candidates){}
                    void collectActions(List<StartSearchRanking.Result> candidates){}
                """ + RuntimeSourceFixture.methods("StartSearchController","update") + "}\n"
                + RuntimeSourceFixture.methods("StartMenuContent","recentChanged","updateSearch") + """
                public static void verify(){
                    var f=new Fixture(); f.mSearchQuery=" ";
                    f.recentChanged(RecentLaunchScope.DESKTOP);
                    check(f.reads==0 && f.renders==1,"empty query rebuilt catalog");
                    f.mSearchQuery="browser"; f.recentChanged(RecentLaunchScope.DESKTOP);
                    check(f.reads==1 && f.collected==1 && f.renders==2,"query not read/rendered exactly once");
                }
                """);
    }
}
