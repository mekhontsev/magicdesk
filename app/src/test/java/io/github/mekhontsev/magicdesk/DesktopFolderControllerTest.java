package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class DesktopFolderControllerTest {
    @Test public void directoryPublicationUsesPriorPlacementsAndRetainsFilesOnFailure() throws Exception {
        RuntimeSourceFixture.verify("""
                static final String TAG="folder";
                record DesktopFile(String name) {}
                record GlobalDesktopPlacement(int position) {}
                static class DesktopLayoutStore {
                    static Map<String,GlobalDesktopPlacement> state=new HashMap<>();
                    static Map<String,GlobalDesktopPlacement> snapshot(){return new HashMap<>(state);}
                }
                static class Log {static void w(String t,String m,Throwable e){}}
                static class R { static class string {static int status_desktop_folder_failed=1;} }
                static class ShellAccess {static String usefulMessage(Throwable t){return t.getMessage();}}
                record ProfileSharedStorage(String desktop) {
                    static ProfileSharedStorage app(){return new ProfileSharedStorage("/desktop");}
                }
                class Activity {
                    boolean isActivityUnavailable(){return false;}
                    void runOnUiThread(Runnable work){ui.add(work);}
                    String getString(int id,String text){return text;}
                    void setErrorStatus(String code,String m,String path,Throwable e){errors++;}
                }
                class Repository {
                    boolean fail;
                    List<DesktopFile> load(int limit)throws IOException{
                        DesktopLayoutStore.state.put("new",new GlobalDesktopPlacement(2));
                        if(fail)throw new IOException("unavailable");
                        return List.of(new DesktopFile("visible"));
                    }
                }
                boolean mReleased,mLoaded; int mLoadGeneration,mThumbnailLimit,errors;
                ArrayDeque<Runnable> ui=new ArrayDeque<>(), workers=new ArrayDeque<>();
                java.util.concurrent.Executor mExecutor=workers::add;
                Activity mActivity=new Activity(); Repository mFilesRepository=new Repository();
                List<List<DesktopFile>> published=new ArrayList<>();
                List<Map<String,GlobalDesktopPlacement>> observed=new ArrayList<>();
                interface Listener {void onFilesChanged(List<DesktopFile> files,Map<String,GlobalDesktopPlacement> before);}
                Listener mListener=(files,before)->{published.add(files);observed.add(before);};
                void ensureObserver(){}
                public static void verify(){
                    var f=new Fixture();
                    f.refresh(true,7);f.workers.remove().run();f.ui.remove().run();
                    check(f.observed.equals(List.of(Map.of())) && f.published.equals(List.of(List.of(new DesktopFile("visible")))),
                            "listing can prune edits made during IO");
                    f.mFilesRepository.fail=true;
                    f.refresh(true,7);f.workers.remove().run();f.ui.remove().run();
                    check(f.errors==1 && !f.mLoaded && f.published.size()==1,"failure published an empty desktop");
                    f.refresh(false,7);f.workers.remove().run();
                    f.mFilesRepository.fail=false;f.refresh(true,7);f.workers.remove().run();
                    f.ui.remove().run();f.ui.remove().run();
                    check(f.errors==1 && f.published.size()==2 && f.mLoaded,"stale failure replaced later success");
                }
                """ + RuntimeSourceFixture.methods("DesktopFolderController", "refresh", "postFailure"));
    }

    @Test
    public void eachWorkspaceUpdatesOnlyTheSurfacesItHasNotRendered() throws Exception {
        RuntimeSourceFixture.verify("""
                static class DesktopStateStore { record Publication(long external,long pins,long placements){} }
                static class MagicDeskRuntime { static void refreshSettings(){} }
                static class Wallpaper {int updates; void reloadExternal(){updates++;}}
                static class Profiles {void reloadStoredProfile(){}}
                long mExternalStateRevision, mRenderedPinRevision, mRenderedPlacementRevision;
                List<AppItem> mApps=List.of(), mLastApps=mApps;
                static class AppItem {}
                final Fixture mTaskbarController=this, mDesktopWorkspaceController=this;
                final Wallpaper mDesktopWallpaperController=new Wallpaper();
                final Profiles mDisplayProfiles=new Profiles();
                DesktopStateStore.Publication publication;
                int pins, placements, full;
                void renderPins(List<AppItem> apps){pins++;mRenderedPinRevision=publication.pins();}
                void render(List<AppItem> apps){placements++;mRenderedPlacementRevision=publication.placements();}
                void refreshSettings(){} void updateDesktopControls(){}
                void renderApps(){full++;renderPins(mApps);render(mApps);}
                public static void verify() {
                    Fixture a=new Fixture(), b=new Fixture();
                    var local=new DesktopStateStore.Publication(0,1,1);
                    a.publication=b.publication=local;
                    a.renderPins(a.mApps);
                    for(Fixture f:List.of(a,b)){
                        f.onDesktopMetadataChanged(local,false); f.onDesktopMetadataChanged(local,false);
                        check(f.full==0 && f.pins==1 && f.placements==1,"missed or repeated local redraw");
                    }
                    var external=new DesktopStateStore.Publication(1,1,1);
                    for(Fixture f:List.of(a,b)){
                        f.publication=external;
                        f.onDesktopMetadataChanged(external,false);f.onDesktopMetadataChanged(external,false);
                        check(f.full==1 && f.pins==2 && f.placements==2,"external update not per workspace");
                        f.onDesktopMetadataChanged(null,true);
                        check(f.mDesktopWallpaperController.updates==1 && f.full==1,"wallpaper-only event");
                    }
                }
                """ + RuntimeSourceFixture.methods("DesktopShellActivity", "onDesktopMetadataChanged")
                + RuntimeSourceFixture.methods("TaskbarController", "refreshPublishedPins")
                + RuntimeSourceFixture.methods("DesktopWorkspaceController", "refreshPublishedPlacements"));
    }

    @Test
    public void eachBinderCallbackCapturesItsRegistrationGeneration() throws IOException {
        final String source = source();
        assertFalse(source.contains("mObserverCallback"));
        assertTrue(source.contains("observerCallback(generation),"));
        final String callback = between(source,
                "private IDesktopFolderObserverCallback observerCallback(",
                "private boolean isCurrentObserver(");
        assertTrue(callback.contains("mHandler.post(() ->"));
        assertTrue(callback.contains("if (!isCurrentObserver(generation))"));
        RuntimeSourceFixture.assertOrder(callback, "if (!isCurrentObserver(generation))", "scheduleMetadataRefresh(relativePath)");
        assertTrue(source.contains(
                "return !mReleased && mStarted && generation == mObserverGeneration;"));
    }

    @Test
    public void metadataWorkAndDeliveryRejectAStoppedOrReplacedObserver() throws IOException {
        final String metadata = between(source(),
                "private final Runnable mObservedMetadataRefresh",
                "private IDesktopFolderObserverCallback observerCallback(");
        final int worker = metadata.indexOf("mExecutor.execute(() ->");
        assertTrue(worker >= 0);
        final String completion = metadata.substring(worker);
        assertTrue(completion.contains("if (!isCurrentObserver(generation))"));
        RuntimeSourceFixture.assertOrder(completion, "if (!isCurrentObserver(generation))", "DesktopStateStore.reload()");
        assertTrue(completion.contains("if (isCurrentObserver(generation))"));
    }

    @Test
    public void stopInvalidatesCallbacksAndDiscardsDebouncedMetadata() throws IOException {
        final String source = source();
        final String stop = between(source, "void stop()", "void release()");
        assertTrue(stop.contains("mStarted = false;"));
        assertTrue(stop.contains("mLoadGeneration++;"));
        assertTrue(stop.contains("mLoaded = false;"));
        assertTrue(stop.contains("mHandler.removeCallbacks(mObservedRefresh);"));
        assertTrue(stop.contains("mHandler.removeCallbacks(mObservedMetadataRefresh);"));
        assertTrue(stop.contains("mObservedStateChanged = false;"));
        assertTrue(stop.contains("mObservedWallpaperChanged = false;"));
        assertTrue(between(source, "private void closeObserver()", "private void postFailure(")
                .contains("mObserverGeneration++;"));
        assertTrue(source.contains("private volatile int mObserverGeneration;"));
        assertTrue(source.contains("private volatile boolean mStarted;"));
    }

    @Test
    public void desktopTransfersReuseTheSharedProgressAndRemoteLifecycleOwner()
            throws IOException {
        final String source = source();
        assertFalse(source.contains("IFileOperationCallback"));
        assertFalse(source.contains("mFileOperationOwner"));
        assertFalse(source.contains("ShellAccess.startShellFileOperation("));
        assertFalse(source.contains("FileClipboardInterop.completeMove("));
        assertTrue(source.contains("new FileManagerOperationController(mActivity, this::onTransferCompleted)"));
        assertTrue(source.contains("operations().startRemote("));
        assertTrue(source.contains("paths, destination, copy ? -1L : clipboardGeneration"));
    }

    @Test public void failedProgressDialogStillClosesFolderObserverImportsAndWorker() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                boolean mStarted=true,mLoaded=true,mObservedStateChanged=true,mObservedWallpaperChanged=true,mReleased;
                int mLoadGeneration;
                Object mObservedRefresh,mObservedMetadataRefresh;
                List<String> events=new ArrayList<>();
                class FileManagerOperationController { void close(){events.add("progress");throw new IllegalStateException("dialog");} }
                FileManagerOperationController mOperations=new FileManagerOperationController();
                void closeObserver(){events.add("observer");}
                class Handler{void removeCallbacks(Object r){} void removeCallbacksAndMessages(Object r){events.add("handler");}}
                Handler mHandler=new Handler();
                class Imports{void close(){events.add("imports");}}
                Imports mImports=new Imports();
                class Worker{void shutdownNow(){events.add("worker");}}
                Worker mExecutor=new Worker();
                public static void verify(){
                    var f=new Fixture();
                    try{f.release();throw new AssertionError("lost dialog failure");}
                    catch(IllegalStateException expected){check("dialog".equals(expected.getMessage()),"wrong failure");}
                    check(f.events.equals(List.of("progress","observer","handler","imports","worker")),"stranded owners: "+f.events);
                    check(f.mOperations==null && !f.mStarted && f.mReleased && f.mLoadGeneration==1,"old folder still active");
                }
                """+RuntimeSourceFixture.topLevelMethods("DesktopFolderController","stop","release"),"ResourceCleanup");
    }

    @Test public void openingUnavailableFolderShortcutDoesNotLaunchFiles() throws Exception {
        RuntimeSourceFixture.verify("""
                record DesktopFolderShortcut(boolean available,String targetPath){}
                static class FileManagerActivity {static String createIntent(Fixture activity,String path){return path;}}
                static class BuiltInDesktopAppCatalog {static int filesTarget(){return 10;}}
                static class R {static class string {static int desktop_shortcut_unavailable=1,file_manager_title=2;}}
                final Fixture mActivity=this;
                List<String> events=new ArrayList<>();
                void setFailureStatus(int res){events.add("unavailable");}
                void openBuiltInWindow(String intent,int target,int title,String detail){events.add(intent);}
                public static void verify(){
                    var f=new Fixture();
                    f.openFolderShortcut(new DesktopFolderShortcut(false,"/missing"));
                    f.openFolderShortcut(new DesktopFolderShortcut(true,"/live"));
                    check(f.events.equals(List.of("unavailable","/live")),"unavailable folder launched Files: "+f.events);
                }
                """+RuntimeSourceFixture.topLevelMethods("DesktopWorkspaceController","openFolderShortcut"));
    }

    private static String source() throws IOException {
        return Files.readString(Path.of(
                "src/main/java/io/github/mekhontsev/magicdesk/DesktopFolderController.java"));
    }

    private static String between(final String source, final String start, final String end) {
        final int first = source.indexOf(start);
        final int last = source.indexOf(end, first + start.length());
        assertTrue("method boundaries exist", first >= 0 && last > first);
        return source.substring(first, last);
    }
}
