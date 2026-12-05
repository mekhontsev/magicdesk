package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class FileManagerContractTest {
    @Test
    public void directoryReadsCaptureOptionsAndRejectStalePublication() throws IOException {
        final String source = fileManagerSource();
        final String load = source.substring(source.indexOf("private void loadDirectory("),
                source.indexOf("private void clearFileListing()"));
        assertTrue(load.contains("FileDirectoryReader.read("));
        assertFalse(load.contains("ShellAccess.listShellDirectory("));
        RuntimeSourceFixture.assertOrder(load, "stopSearchMode();", "new FileDirectoryReader.Request(", "mWorker.execute(");
        assertTrue(load.contains("path, mShowHidden, mSortMode, mSortAscending"));
        assertTrue(load.contains("request, () -> mDestroyed || generation != mLoadGeneration.get()"));
        final String delivery = load.substring(load.indexOf("runOnUiThread("));
        RuntimeSourceFixture.assertOrder(delivery, "generation != mLoadGeneration.get()", "mCurrentPath = canonicalPath");
        final String failed = load.substring(load.indexOf("catch (IOException | RuntimeException error)"));
        assertTrue(failed.contains("generation == mLoadGeneration.get()"));
        assertTrue(failed.contains("clearFileListing();"));
    }

    @Test
    public void unavailableShellInvalidatesReadsAndClearsSelectionWithListing() throws IOException {
        final String source = fileManagerSource();
        final String state = source.substring(source.indexOf("public void onShellStateChanged("),
                source.indexOf("public void onBack()"));
        assertTrue(state.contains("mLoadGeneration.incrementAndGet();"));
        assertTrue(state.contains("closeDirectoryObserver();"));
        assertTrue(state.contains("mSearch.cancel();"));
        assertTrue(state.contains("clearFileListing();"));
        final String load = source.substring(source.indexOf("private void loadDirectory("),
                source.indexOf("private void clearFileListing()"));
        RuntimeSourceFixture.assertOrder(load, "mLoadGeneration.incrementAndGet()", "if (!ShellAccess.isReady())");
        RuntimeSourceFixture.assertOrder(load, "closeDirectoryObserver()", "if (!ShellAccess.isReady())");
        final String clear = source.substring(source.indexOf("private void clearFileListing()"),
                source.indexOf("private void renderFiles()"));
        assertTrue(clear.contains("mFiles.clear();"));
        assertTrue(clear.contains("mDesktopEntries.clear();"));
        assertTrue(clear.contains("mSelected.clear();"));
        assertTrue(clear.contains("mSelectionAnchorPath = null;"));
        assertTrue(clear.contains("renderFiles();"));
    }

    @Test
    public void changesDuringAReadCoalesceAndOldObserverEventsNeverRefreshANewPath() throws Exception {
        final String load = RuntimeSourceFixture.methods("FileManagerActivity", "loadDirectory");
        RuntimeSourceFixture.assertOrder(load, "closeDirectoryObserver();", "mView.setLoading();",
                "observeDirectory(path);", "FileDirectoryReader.read(", "mCurrentPath = canonicalPath;",
                "if (mDirectoryRefreshScheduled) postObservedRefresh(");
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("FileManagerActivity",
                "scheduleObservedRefresh", "postObservedRefresh", "closeDirectoryObserver") + """
                boolean mDestroyed, mSearchMode, mDirectoryLoaded, mDirectoryRefreshScheduled;
                int mDirectoryObserverGeneration = 1, mHistoryIndex;
                String mCurrentPath = "/previous";
                Fixture mView = this, mDirectoryObserver;
                Fixture root() { return this; }
                void close() {}
                Queue<Runnable> posts = new ArrayDeque<>();
                List<String> reads = new ArrayList<>();
                void post(Runnable r) { posts.add(r); }
                void loadDirectory(String path, boolean addHistory, int index) { reads.add(path); }
                public static void verify() {
                    Fixture f = new Fixture();
                    f.scheduleObservedRefresh(1);
                    f.scheduleObservedRefresh(1);
                    check(f.posts.isEmpty() && f.mDirectoryRefreshScheduled, "early event lost or used old path");
                    f.mCurrentPath = "/committed";
                    f.mDirectoryLoaded = true;
                    f.postObservedRefresh(1);
                    f.scheduleObservedRefresh(1);
                    f.posts.remove().run();
                    check(f.reads.equals(List.of("/committed")) && f.posts.isEmpty(), "did not coalesce");
                    f.scheduleObservedRefresh(1);
                    f.closeDirectoryObserver();
                    f.scheduleObservedRefresh(2);
                    f.posts.remove().run();
                    check(f.mDirectoryRefreshScheduled && f.reads.size() == 1, "old post consumed new event");
                    f.posts.remove().run();
                    f.scheduleObservedRefresh(1);
                    check(f.reads.size() == 2 && f.posts.isEmpty(), "retired observer refreshed");
                }
                """);
    }

    @Test
    public void automaticRefreshAndSummaryUpdatesPreserveOperationMessages() throws IOException {
        final String source = fileManagerSource();
        final String refresh = source.substring(source.indexOf("public void onRefresh()"),
                source.indexOf("public void onNavigate("));
        assertTrue(refresh.substring(0, refresh.indexOf("private void refreshContents()"))
                .contains("mView.clearStatus();"));
        assertFalse(refresh.substring(refresh.indexOf("private void refreshContents()"))
                .contains("mView.clearStatus();"));
        final String summary = source.substring(source.indexOf("private void updateSelectionSummary("),
                source.indexOf("private void startSearch("));
        assertTrue(summary.contains("mView.setSummary("));
        assertFalse(summary.contains("mView.setStatus("));
        final String imported = RuntimeSourceFixture.methods("FileManagerActivity", "onImportFinished");
        assertTrue(imported.contains("mView.setStatus("));
        assertTrue(imported.contains("refreshContents();"));
        assertFalse(imported.contains("onRefresh();"));
    }

    @Test
    public void createDialogKeepsDestinationUntilWorkerRuns() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("FileManagerActivity",
                "onNewFile", "onNewFolder", "createEntry") + """
                String mCurrentPath;
                java.util.function.Consumer<String> submit;
                Runnable worker;
                static class R { static class string {
                    static int file_manager_new_file_title, file_manager_new_folder_title, file_manager_create_failed;
                } }
                static class ShellAccess {
                    static List<Object> created;
                    static void createShellEntry(String path, String name, boolean dir) { created = List.of(path, name, dir); }
                }
                void showNameDialog(int title, String initial, java.util.function.Consumer<String> action) { submit = action; }
                void runAsync(Runnable write, int error, Runnable done) { worker = write; }
                void refreshContents() {}
                public static void verify() {
                    Fixture f = new Fixture();
                    for (boolean dir : List.of(false, true)) {
                        f.mCurrentPath = "/original";
                        if (dir) f.onNewFolder(); else f.onNewFile();
                        f.mCurrentPath = "/before-submit";
                        f.submit.accept("entry");
                        f.mCurrentPath = "/before-worker";
                        f.worker.run();
                        check(ShellAccess.created.equals(List.of("/original", "entry", dir)),
                                "create changed destination: " + ShellAccess.created);
                    }
                }
                """);
    }

    @Test
    public void deleteConfirmsOnlyTheOriginalSelection() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("FileManagerActivity", "onDelete") + """
                Map<String, Object> mSelected = new LinkedHashMap<>();
                List<String> deleted;
                static class R { static class string { static int file_manager_delete_title, file_manager_delete_message, action_delete; } }
                static class android { static class R { static class string { static int cancel; } } }
                static class ShellFileSystem { static int OPERATION_DELETE; }
                interface Click { void accept(Object dialog, int which); }
                static class UiDialogs {
                    static Click confirm;
                    static UiDialogs builder(Fixture f) { return new UiDialogs(); }
                    UiDialogs setTitle(int id) { return this; }
                    UiDialogs setMessage(String text) { return this; }
                    UiDialogs setPositiveButton(int id, Click click) { confirm = click; return this; }
                    UiDialogs setNegativeButton(int id, Click click) { return this; }
                    void show() {}
                }
                String getString(int id, int count) { return Integer.toString(count); }
                void startOperation(int op, List<String> paths, String dest) { deleted = paths; }
                public static void verify() {
                    Fixture f = new Fixture();
                    f.mSelected.put("/first", true);
                    f.mSelected.put("/second", true);
                    f.onDelete();
                    f.mSelected.clear();
                    f.mSelected.put("/other", true);
                    UiDialogs.confirm.accept(null, 0);
                    check(f.deleted.equals(List.of("/first", "/second")), "delete changed selection: " + f.deleted);
                }
                """);
    }

    private static String fileManagerSource() throws IOException {
        return Files.readString(Path.of("src/main/java/io/github/mekhontsev/magicdesk/FileManagerActivity.java"));
    }

    @Test
    public void toolbarOffersOpenWithOnlyForOneNonDirectory() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("FileManagerView", "updateActions") + """
                static class ShellFileInfo {
                    final boolean directory;
                    ShellFileInfo(boolean dir) { directory = dir; }
                }
                static class Action { boolean enabled; void setEnabled(boolean enable) { enabled = enable; } }
                Action mCopy = new Action(), mCut = new Action(), mPaste = new Action(),
                        mRename = new Action(), mDelete = new Action(), mProperties = new Action(), mOpenWith = new Action();
                public static void verify() {
                    Fixture f = new Fixture();
                    ShellFileInfo file = new ShellFileInfo(false), dir = new ShellFileInfo(true);
                    f.updateActions(List.of(file), false);
                    check(f.mOpenWith.enabled && f.mRename.enabled, "file should support open with");
                    f.updateActions(List.of(dir), false);
                    check(!f.mOpenWith.enabled && f.mRename.enabled, "directory is not an open-with target");
                    f.updateActions(List.of(dir, file), false);
                    check(!f.mOpenWith.enabled && !f.mRename.enabled && f.mDelete.enabled, "multiple selection");
                    f.updateActions(List.of(), true);
                    check(!f.mOpenWith.enabled && !f.mDelete.enabled && f.mPaste.enabled, "empty selection");
                }
                """);
    }

    @Test
    public void importCompletionConsumesOnlyItsOwnPendingSave() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("FileManagerActivity", "onImportFinished") + """
                static class AndroidContentPayload {}
                static class ContentImportBatch { static class Result { int copied, total; boolean cancelled; } }
                static class ShellAccess { static String usefulMessage(Throwable t) { return t.toString(); } }
                static class R {
                    static class plurals { static int file_import_cancelled, file_manager_import_partial; }
                    static class string { static int file_manager_import_complete, file_manager_import_failed; }
                }
                boolean mDestroyed;
                AndroidContentPayload mPendingSave;
                Fixture mView = this;
                void setStatus(String status) {}
                String getString(int id, Object... args) { return ""; }
                Fixture getResources() { return this; }
                String getQuantityString(int id, int count, Object... args) { return ""; }
                void clearPendingSave() { mPendingSave = null; }
                void refreshContents() {}
                public static void verify() {
                    Fixture f = new Fixture();
                    AndroidContentPayload newer = new AndroidContentPayload();
                    f.mPendingSave = newer;
                    ContentImportBatch.Result done = new ContentImportBatch.Result();
                    done.copied = 1;
                    f.onImportFinished(new AndroidContentPayload(), done, null);
                    f.onImportFinished(null, done, null);
                    f.onImportFinished(newer, null, new IOException());
                    check(f.mPendingSave == newer, "replaced, unrelated or failed import consumed pending save");
                    f.onImportFinished(newer, done, null);
                    check(f.mPendingSave == null, "successful matching save not consumed");
                }
                """);
    }

    @Test
    public void fileMimeMetadataTravelsWithItsUriThroughDragAndClipboard() throws IOException {
        final Path sources = Path.of("src/main/java/io/github/mekhontsev/magicdesk");
        final String store = Files.readString(sources.resolve("ShellFileGrantStore.java"));
        assertTrue(store.contains("List<AndroidContentPayload.UriItem> createReadOnlySelection("));
        assertTrue(store.contains("prepared.add(new Entry(file, false)), file.mimeType"));
        for (final String name : new String[] {"FileClipboardInterop", "FileManagerActivity"}) {
            final String source = Files.readString(sources.resolve(name + ".java"));
            assertTrue(source.contains("List<AndroidContentPayload.UriItem> items"));
        }
        final String drag = Files.readString(sources.resolve("FileDragPayload.java"));
        assertTrue(drag.contains("List<AndroidContentPayload.UriItem> shareableItems"));
        final String desktop = Files.readString(sources.resolve("DesktopWorkspaceController.java"));
        assertTrue(desktop.contains("new AndroidContentPayload.UriItem(file.uri, file.mimeType)"));
        final String content = Files.readString(sources.resolve("AndroidContentPayload.java"));
        final String conversion = content.substring(content.indexOf("static AndroidContentPayload drag("),
                content.indexOf("static AndroidContentPayload create("));
        assertTrue(conversion.contains("List<UriItem> uriItems"));
        assertFalse(conversion.contains("\"*/*\""));
    }

    @Test
    public void fileDragAndClipboardShareThePublicationBoundary() throws IOException {
        final Path sources = Path.of("src/main/java/io/github/mekhontsev/magicdesk");
        final String files = Files.readString(sources.resolve("FileManagerActivity.java"));
        final String drag = files.substring(files.indexOf("public boolean onStartDrag("),
                files.indexOf("public boolean onDrop("));
        final String clipboard = Files.readString(sources.resolve("FileClipboardInterop.java"));
        for (final String producer : new String[] {drag, clipboard}) {
            assertTrue(producer.contains("ShellFileGrantStore.createReadOnlySelection("));
            assertTrue(producer.contains("finally {"));
            assertTrue(producer.contains("ShellFileGrantStore.discardUnpublished("));
            assertFalse(producer.contains("ShellFileGrantStore.create("));
        }
        final String view = Files.readString(sources.resolve("FileManagerView.java"));
        assertTrue(view.contains("boolean onStartDrag("));
        assertTrue(view.contains("listener::onStartDrag"));
        assertTrue(files.contains("return source.startDragAndDrop("));
    }

    @Test
    public void clipboardMetadataIsPreparedBeforePublishing() throws IOException {
        final String source = Files.readString(Path.of(
                "src/main/java/io/github/mekhontsev/magicdesk/AndroidClipboardGateway.java"));
        final String write = source.substring(source.indexOf("private OperationResult setPrimaryClip("),
                source.indexOf("private OperationResult writeContent("));
        final int metadata = write.indexOf("metadata(clip.getDescription(), clip.getItemCount())");
        assertTrue(metadata >= 0);
        assertTrue(metadata < write.indexOf("mClipboard.setPrimaryClip(clip)"));
    }

    @Test
    public void manifestProtectsExportedFileManagerAndProvider() throws Exception {
        assertProtectedActivity(".FileManagerActivity");
        var provider = TestManifest.component("provider", ".ShellFileProvider");
        TestManifest.assertAttribute(provider, "exported", "false");
        TestManifest.assertAttribute(provider, "grantUriPermissions", "true");
    }

    @Test
    public void fileServiceExposesTypedOperationsWithExplicitOwnership() throws IOException {
        final String aidl = Files.readString(
                Path.of("src/main/aidl/io/github/mekhontsev/magicdesk/"
                        + "IShellCommandService.aidl"),
                StandardCharsets.UTF_8);
        assertTrue(aidl.contains("listShellDirectory("));
        assertTrue(aidl.contains(") = 49;"));
        assertTrue(aidl.contains("cancelShellFileOperation(long operationId) = 55;"));
        assertTrue(aidl.contains("createAvailableShellEntry("));
        assertTrue(aidl.contains("boolean directory) = 57;"));
        assertTrue(aidl.contains("long inode,\n        boolean followLink) = 56;"));
        assertTrue(aidl.contains("deleteVerifiedShellFile(String absolutePath, long deviceId, long inode) = 117;"));
        assertTrue(aidl.contains("IShellDirectoryObserverCallback callback) = 66;"));
        assertTrue(aidl.contains("IShellDirectoryObserverCallback callback) = 67;"));
        assertTrue(aidl.contains("long startShellFileSearch("));
        assertTrue(aidl.contains("IBinder ownerToken) = 68;"));
        assertTrue(aidl.contains("oneway void cancelShellFileSearch(long searchId) = 69;"));
        assertFalse(aidl.substring(
                aidl.indexOf("long startShellFileOperation("),
                aidl.indexOf(") = 54;")).contains("boolean replace"));
    }

    @Test
    public void asynchronousActivityFailuresCheckTheWindowWhenDelivered() throws IOException {
        final String source = fileManagerSource();
        final String delivery = source.substring(source.indexOf("private void showAndroidErrorMessage("),
                source.indexOf("private boolean startFileDrag("));
        RuntimeSourceFixture.assertOrder(delivery, "runOnUiThread(", "if (!mDestroyed)");
        RuntimeSourceFixture.assertOrder(delivery, "if (!mDestroyed)", "mView.setStatus(");
    }

    @Test
    public void importCleanupIsVerifiedAndNotARecursiveOperation() throws IOException {
        final Path sources = Path.of("src/main/java/io/github/mekhontsev/magicdesk");
        final String transfer = Files.readString(sources.resolve("ContentUriTransfer.java"));
        final String importer = Files.readString(sources.resolve("FileManagerImportController.java"));
        assertFalse(transfer.contains("startShellFileOperation("));
        assertFalse(importer.contains("startShellFileOperation("));
        final String entries = Files.readString(sources.resolve("DesktopEntryFile.java"));
        assertTrue(entries.contains("ShellAccess.beginShellFileCreation("));
        assertFalse(entries.contains("ShellAccess.deleteDesktopEntry("));
        final String filesystem = Files.readString(sources.resolve("ShellFileSystem.java"));
        final String cleanup = filesystem.substring(filesystem.indexOf("void deleteVerifiedFile("),
                filesystem.indexOf("ShellFileInfo create("));
        assertTrue(cleanup.contains("Os.lstat("));
        assertTrue(cleanup.contains("OsConstants.S_ISREG(stat.st_mode)"));
        assertTrue(cleanup.contains("stat.st_dev != deviceId || stat.st_ino != inode"));
        assertFalse(cleanup.contains("FileTreeDeletion"));
    }

    @Test
    public void shellWorkspaceActivitiesRequireTaskPermission() throws Exception {
        assertProtectedActivity(".TaskManagerActivity");
        assertProtectedActivity(".AppLogViewerActivity");
    }

    @Test
    public void openWithKeepsBlockingDiscoveryOutsideTheUiController() throws IOException {
        final Path sources = Path.of("src/main/java/io/github/mekhontsev/magicdesk");
        final String controller = Files.readString(sources.resolve("FileOpenWithController.java"));
        assertFalse(controller.contains("queryIntentActivities("));
        assertFalse(controller.contains("resolveActivity("));
        assertFalse(controller.contains("DesktopApplicationRepository.queryHandlers("));
        assertFalse(controller.contains("ShellAccess.setPreferredFileHandler("));
        assertTrue(controller.contains("request.submit(cancelled -> FileHandlerRepository.load("));
        assertTrue(controller.contains("request.deliver("));
        assertTrue(controller.contains("!dialog.isShowing()"));
        assertFalse(controller.contains("Executors."));
        final String repository = Files.readString(sources.resolve("FileHandlerRepository.java"));
        assertTrue(repository.contains("ShellAccess.setPreferredFileHandler("));
        assertFalse(repository.contains("import android.app.Activity;"));
        assertFalse(repository.contains("import android.widget."));
    }

    @Test
    public void fileProvidersShareCancellationAndErrorSemantics() throws IOException {
        final Path sources = Path.of("src/main/java/io/github/mekhontsev/magicdesk");
        for (final String name : new String[] {"ShellFileProvider", "DesktopFileProvider"}) {
            final String provider = Files.readString(sources.resolve(name + ".java"));
            assertTrue(provider.contains("ContentProviderFileAccess.open(signal,"));
            assertFalse(provider.contains("new FileNotFoundException(\n"));
        }
        final String access = Files.readString(sources.resolve("ContentProviderFileAccess.java"));
        assertTrue(access.contains("signal.throwIfCanceled();"));
        RuntimeSourceFixture.assertOrder(access, "catch (OperationCanceledException cancelled)", "catch (IOException | RuntimeException error)");
        assertTrue(Files.readString(sources.resolve("ShellFileProvider.java"))
                .contains("Binder.restoreCallingIdentity(identity);"));
    }

    @Test
    public void importsLeaveNameReservationToTheFilesystem() throws IOException {
        final Path sources = Path.of("src/main/java/io/github/mekhontsev/magicdesk");
        final String desktop = Files.readString(sources.resolve("DesktopFolderController.java"));
        assertFalse(desktop.contains("listShellDirectory("));
        assertFalse(desktop.contains("uniqueImportName("));
        assertTrue(desktop.contains("ContentUriTransfer.prepareUris("));
        final String files = Files.readString(sources.resolve("FileManagerImportController.java"));
        assertTrue(files.contains("ContentUriTransfer.prepareUris("));
        assertFalse(files.contains("safeName("));
        final String transfer = Files.readString(sources.resolve("ContentUriTransfer.java"));
        assertTrue(transfer.contains("(uri, cancelled) -> importUri(resolver, uri, destination, cancelled)"));
        assertTrue(transfer.contains("safeFileName(displayName("));
        assertTrue(transfer.contains("ShellAccess.beginShellFileCreation("));
    }

    @Test
    public void contentImportSourcesAreCapturedBeforeQueueingOnEveryUi() throws IOException {
        final Path sources = Path.of("src/main/java/io/github/mekhontsev/magicdesk");
        for (final String name : new String[]{"FileManagerImportController", "DesktopFolderController",
                "DesktopContentReceiverActivity"}) {
            final String source = Files.readString(sources.resolve(name + ".java"));
            assertTrue(name, source.contains("ContentUriTransfer.prepareContent("));
            assertTrue(name, source.contains("request.run("));
            final int preparation = source.indexOf(name.equals("DesktopContentReceiverActivity")
                    ? "request = ContentUriTransfer.prepareContent(" : "request = prepare.get()");
            final int submit = source.indexOf("mImports.submit(", preparation);
            assertTrue(name, preparation >= 0 && submit > preparation);
            assertFalse(name, source.contains("ContentUriTransfer.importUri("));
        }
        final String repository = Files.readString(sources.resolve("DesktopFileRepository.java"));
        assertFalse(repository.contains("importContent("));
        assertFalse(repository.contains("importFiles("));
    }

    @Test
    public void cancelledImportsHaveAnExplicitUiResult() throws IOException {
        final Path sources = Path.of("src/main/java/io/github/mekhontsev/magicdesk");
        for (final String name : new String[]{"FileManagerActivity", "DesktopFolderController",
                "DesktopContentReceiverActivity"}) {
            final String source = Files.readString(sources.resolve(name + ".java"));
            assertTrue(name, source.contains("result.cancelled"));
            assertTrue(name, source.contains("R.plurals.file_import_cancelled"));
        }
        final String importer = Files.readString(sources.resolve("FileManagerImportController.java"));
        assertTrue(importer.contains("processed -> mOperations.updateImportProgress(processed, request.size())"));
    }

    @Test
    public void importsPreserveWorkResultsWhenFinalizingTheirScope() throws IOException {
        final Path sources = Path.of("src/main/java/io/github/mekhontsev/magicdesk");
        for (final String name : new String[]{"FileManagerImportController", "DesktopFolderController",
                "DesktopContentReceiverActivity"}) {
            final String source = Files.readString(sources.resolve(name + ".java"));
            assertTrue(name, source.contains("request.finish(completion.value, completion.failure)"));
        }
        final String dispatcher = Files.readString(sources.resolve("AndroidDesktopActionDispatcher.java"));
        assertTrue(dispatcher.contains("completion.value != null ? completion.value"));
        assertTrue(dispatcher.contains("CONTENT-GRANT-RELEASE-001"));
        assertTrue(dispatcher.contains("completion.value != null && completion.failure != null"));
    }

    @Test
    public void importedFileCommitsOnlyAfterTheProviderStreamHasClosed() throws IOException {
        final Path sources = Path.of("src/main/java/io/github/mekhontsev/magicdesk");
        final String transfer = Files.readString(sources.resolve("ContentUriTransfer.java"));
        final String copy = transfer.substring(transfer.indexOf("private static ShellFileInfo importUri("),
                transfer.indexOf("private static ShellFileInfo importTextToShellDirectory("));
        final int target = copy.indexOf("try (ShellFileCreation target =");
        final int input = copy.indexOf("try (InputStream input =");
        assertTrue(target >= 0 && input > target);
        assertTrue(copy.contains("            }\n            ContentStreamCopy.checkCancelled(cancelled);\n"
                + "            target.commit();"));
        assertFalse(copy.contains("input.close()"));
    }

    @Test
    public void wallpaperDescriptorIsOwnedBeforeMetadataPreparation() throws IOException {
        final Path sources = Path.of("src/main/java/io/github/mekhontsev/magicdesk");
        final String directory = Files.readString(sources.resolve("ShellDesktopDirectory.java"));
        final String write = directory.substring(directory.indexOf("void writeWallpaper("),
                directory.indexOf("boolean deleteWallpaper("));
        final int ownedInput = write.indexOf(
                "try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(source))");
        assertTrue(ownedInput >= 0);
        assertTrue(ownedInput < write.indexOf("ensureMetadataDirectory();"));
        assertTrue(write.contains("ContentStreamCopy.copy(input, output, null, MAX_WALLPAPER_BYTES)"));
        assertFalse(directory.contains("Files.readAllBytes(mState)"));
    }

    private static void assertProtectedActivity(String name) throws Exception {
        var activity = TestManifest.component("activity", name);
        TestManifest.assertAttribute(activity, "exported", "true");
        TestManifest.assertAttribute(activity, "permission", "android.permission.MANAGE_ACTIVITY_TASKS");
    }
}
