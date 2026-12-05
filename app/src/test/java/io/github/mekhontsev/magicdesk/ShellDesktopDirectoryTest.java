package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

public final class ShellDesktopDirectoryTest {
    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void fileWatchesBelongOnlyToAcceptedCurrentSubscriptions() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static final String METADATA_DIRECTORY=".magicdesk", STATE_RELATIVE_PATH=".magicdesk/desktop.json",
                        WALLPAPER_RELATIVE_PATH=".magicdesk/wallpaper";
                static final int OBSERVED_EVENTS=15;
                static class Log { static void w(String tag,String message,Throwable error) {} }
                static class RemoteException extends Exception { }
                interface IDesktopFolderObserverCallback { void onDesktopFolderChanged(String path) throws RemoteException; }
                static abstract class FileObserver {
                    static final int CREATE=1, DELETE=2, MOVED_FROM=4, MOVED_TO=8, ATTRIB=16;
                    static int active; static boolean rejectMetadata;
                    final File file; boolean started;
                    FileObserver(File file, int events) { this.file=file; }
                    void startWatching() {
                        if (rejectMetadata && file.getName().equals(METADATA_DIRECTORY)) throw new IllegalStateException("metadata");
                        started=true; active++;
                    }
                    void stopWatching() { if (started) { started=false; active--; } }
                    abstract void onEvent(int event,String path);
                }
                static class Callbacks {
                    IDesktopFolderObserverCallback client, snapshot; boolean reject;
                    boolean register(IDesktopFolderObserverCallback c) { if(reject) return false; client=c; return true; }
                    void unregister(IDesktopFolderObserverCallback c) { if(client==c) client=null; }
                    void kill() { client=null; reject=true; }
                    int getRegisteredCallbackCount() { return client==null?0:1; }
                    int beginBroadcast() { snapshot=client; return getRegisteredCallbackCount(); }
                    IDesktopFolderObserverCallback getBroadcastItem(int index) { return snapshot; }
                    void finishBroadcast() { snapshot=null; }
                }
                final Object mLock=new Object(); final Callbacks mCallbacks=new Callbacks();
                final Path mRoot=Path.of(java.net.URI.create("TEST_ROOT")),mMetadata=mRoot.resolve(METADATA_DIRECTORY);
                FileObserver mRootObserver,mMetadataObserver;
                public static void verify() throws Exception {
                    var f=new Fixture(); var delivered=new ArrayList<String>();
                    IDesktopFolderObserverCallback c=p->{ check(!Thread.holdsLock(f.mLock),"client called under watch lock"); delivered.add(p); };
                    f.mCallbacks.reject=true;
                    try { f.startObserver(c); throw new AssertionError("declined registration opened file watches"); }
                    catch(IllegalStateException expected) { }
                    check(FileObserver.active==0 && f.mCallbacks.client==null,"dead owner leaked a watch");
                    Files.createDirectory(f.mMetadata);
                    f.mCallbacks.reject=false; FileObserver.rejectMetadata=true;
                    try { f.startObserver(c); throw new AssertionError("metadata start failure ignored"); }
                    catch(IllegalStateException expected) { }
                    check(FileObserver.active==0 && f.mCallbacks.client==null,"partial admission leaked a watch or callback");
                    FileObserver.rejectMetadata=false; f.startObserver(c);
                    var root=f.mRootObserver; var meta=f.mMetadataObserver;
                    f.stopObserver(c); f.startObserver(c);
                    var current=f.mMetadataObserver;
                    root.onEvent(FileObserver.CREATE,METADATA_DIRECTORY); meta.onEvent(FileObserver.CREATE,"desktop.json");
                    check(current==f.mMetadataObserver && delivered.isEmpty(),"old watches contaminated replacement subscription");
                    f.mRootObserver.onEvent(FileObserver.CREATE,"note"); current.onEvent(FileObserver.CREATE,"desktop.json");
                    check(delivered.equals(List.of("note",STATE_RELATIVE_PATH)),"live changes lost");
                    Files.delete(f.mMetadata);
                    f.mRootObserver.onEvent(FileObserver.DELETE,METADATA_DIRECTORY);
                    check(Files.notExists(f.mMetadata),"watch recreated removed metadata");
                    check(f.mMetadataObserver==null,"retired metadata still watched");
                    delivered.clear();
                    Files.createFile(f.mMetadata);
                    f.mRootObserver.onEvent(FileObserver.CREATE,METADATA_DIRECTORY);
                    check(delivered.equals(List.of(METADATA_DIRECTORY)) && f.mMetadataObserver==null,
                            "unusable replacement prevented root invalidation");
                    Files.delete(f.mMetadata); Files.createDirectory(f.mMetadata);
                    FileObserver.rejectMetadata=true;
                    f.mRootObserver.onEvent(FileObserver.MOVED_TO,METADATA_DIRECTORY);
                    check(f.mMetadataObserver==null && FileObserver.active==1,"failed rearm retained watch");
                    FileObserver.rejectMetadata=false;
                    f.mRootObserver.onEvent(FileObserver.ATTRIB,METADATA_DIRECTORY);
                    current.onEvent(FileObserver.CREATE,"desktop.json");
                    f.mMetadataObserver.onEvent(FileObserver.CREATE,"wallpaper");
                    check(delivered.equals(List.of(METADATA_DIRECTORY,METADATA_DIRECTORY,METADATA_DIRECTORY,WALLPAPER_RELATIVE_PATH)),
                            "stale or missing event across metadata replacement");
                    f.close(); check(FileObserver.active==0,"final watch retained");
                }
                """.replace("TEST_ROOT", temporary.newFolder().toURI().toASCIIString())
                + RuntimeSourceFixture.topLevelMethods("ShellDesktopDirectory", "ensureDirectory",
                "failure", "startObserver", "stopObserver",
                "stopObserverLocked", "restartMetadataObserverLocked", "notifyChanged", "isPublishedMetadataPath", "close"),
                "ResourceCleanup");
    }

    @Test
    public void metadataObservationIgnoresStagingButKeepsPublicationAndDirectoryInvalidation() {
        for (final String path : new String[] {
                ".magicdesk", ".magicdesk/desktop.json", ".magicdesk/wallpaper"}) {
            assertTrue(ShellDesktopDirectory.isPublishedMetadataPath(path));
        }
        for (final String path : new String[] {
                null, "", ".magicdesk/desktop.json.pending", ".magicdesk/wallpaper.42.pending",
                ".magicdesk/desktop.json.42.pending", ".magicdesk/other", "wallpaper"}) {
            assertFalse(ShellDesktopDirectory.isPublishedMetadataPath(path));
        }
    }

    @Test
    public void stateLimitIsEnforcedWhileReadingNotFromReportedLength() throws IOException {
        final int limit = 2 * 1024 * 1024;
        final InputStream input = new ByteArrayInputStream(new byte[limit + 1]) {
            @Override
            public int available() {
                return 0;
            }
        };
        assertThrows(IOException.class, () -> ShellDesktopDirectory.readState(input));
        assertEquals(limit, ShellDesktopDirectory.readState(
                new ByteArrayInputStream(new byte[limit])).length);
    }

    @Test
    public void stateReaderPreservesUtf8AndDoesNotCloseBorrowedStream() throws IOException {
        final String state = "{\"name\":\"\u0414\u043e\u043c\"}";
        final InputStream input = new ByteArrayInputStream(bytes(state)) {
            @Override
            public void close() {
                throw new AssertionError("stream belongs to caller");
            }
        };
        assertArrayEquals(bytes(state), ShellDesktopDirectory.readState(input));
    }

    @Test
    public void overlappingWritesPublishOnlyTheirOwnCompleteContent() throws IOException {
        final Path directory = temporary.newFolder().toPath();
        final Path target = Files.writeString(directory.resolve("desktop.json"), "original");

        ShellDesktopDirectory.writeAtomically(target, outer -> {
            outer.write(bytes("outer-"));
            assertEquals("original", Files.readString(target));
            // Interleave writers deterministically without a scheduler or timing assumptions.
            ShellDesktopDirectory.writeAtomically(target, inner -> inner.write(bytes("inner")));
            assertEquals("inner", Files.readString(target));
            outer.write(bytes("complete"));
        });

        assertEquals("outer-complete", Files.readString(target));
        assertEquals(List.of(target), children(directory));
    }

    @Test
    public void failedOverlappingWriteDoesNotRemoveAnotherWritersStagingFile() throws IOException {
        final Path directory = temporary.newFolder().toPath();
        final Path target = Files.writeString(directory.resolve("desktop.json"), "original");
        final IOException failure = new IOException("source failed");

        ShellDesktopDirectory.writeAtomically(target, outer -> {
            outer.write(bytes("complete"));
            final var error = assertThrows(IllegalStateException.class,
                    () -> ShellDesktopDirectory.writeAtomically(target, inner -> {
                        inner.write(bytes("partial"));
                        throw failure;
                    }));
            assertSame(failure, error.getCause());
            assertEquals("original", Files.readString(target));
        });

        assertEquals("complete", Files.readString(target));
        assertEquals(List.of(target), children(directory));
    }

    @Test
    public void uncheckedWriterFailureCleansStagingAndPreservesDestination() throws IOException {
        final Path directory = temporary.newFolder().toPath();
        final Path target = Files.writeString(directory.resolve("wallpaper"), "original");
        final IllegalArgumentException failure = new IllegalArgumentException("invalid source");

        final var error = assertThrows(IllegalArgumentException.class,
                () -> ShellDesktopDirectory.writeAtomically(target, output -> {
                    output.write(bytes("partial"));
                    throw failure;
                }));

        assertSame(failure, error);
        assertEquals("original", Files.readString(target));
        assertEquals(List.of(target), children(directory));
    }

    @Test
    public void failedPublicationCleansStagingWithoutDeletingDestination() throws IOException {
        final Path directory = temporary.newFolder().toPath();
        final Path target = Files.createDirectory(directory.resolve("wallpaper"));
        final Path existing = Files.writeString(target.resolve("keep"), "original");

        assertThrows(IllegalStateException.class,
                () -> ShellDesktopDirectory.writeAtomically(target, output -> output.write(bytes("new"))));

        assertEquals("original", Files.readString(existing));
        assertEquals(List.of(target), children(directory));
    }

    @Test
    public void writeDoesNotTakeOverAnExistingPendingFile() throws IOException {
        final Path directory = temporary.newFolder().toPath();
        final Path target = directory.resolve("desktop.json");
        final Path other = Files.writeString(directory.resolve("desktop.json.pending"), "not ours");

        ShellDesktopDirectory.writeAtomically(target, output -> output.write(bytes("new")));

        assertEquals("not ours", Files.readString(other));
        assertEquals("new", Files.readString(target));
        assertEquals(2, children(directory).size());
    }

    @Test public void onlyVanishedEntriesAreSkippedWhenPublishingDirectoryEvidence() throws IOException {
        Path root = temporary.newFolder().toPath();
        Path file = Files.writeString(root.resolve("note"), "ok");
        Path metadata = Files.createDirectory(root.resolve(ShellDesktopDirectory.METADATA_DIRECTORY));
        Path link = Files.createSymbolicLink(root.resolve("link"), file);
        var listing = ShellDesktopDirectory.readEntries(root, List.of(metadata, link, file, root.resolve("vanished")));
        assertEquals(1, listing.length);
        assertEquals("note", listing[0].relativePath);
        assertEquals(0, ShellDesktopDirectory.readEntries(root, List.of()).length);
        assertThrows(IOException.class, () -> ShellDesktopDirectory.readEntries(root, List.of(file, file.resolve("unreadable"))));
    }

    @Test public void onlyMissingMetadataMeansNoSavedValue() throws IOException {
        Path root = temporary.newFolder().toPath();
        Path file = Files.writeString(root.resolve("state"), "ok");
        Path missing = root.resolve("absent");
        assertTrue(ShellDesktopDirectory.hasMetadataFile(file, 2));
        assertFalse(ShellDesktopDirectory.hasMetadataFile(missing, 2));
        for (Path invalid : List.of(root, file.resolve("state"),
                Files.createSymbolicLink(root.resolve("dangling"), missing))) {
            assertThrows(IOException.class, () -> ShellDesktopDirectory.hasMetadataFile(invalid, 2));
        }
        assertThrows(IOException.class, () -> ShellDesktopDirectory.hasMetadataFile(file, 1));
    }

    @Test public void readingOrRemovingAbsentMetadataDoesNotCreateDirectories() throws IOException {
        Path root = temporary.newFolder().toPath().resolve("Desktop");
        var directory = new ShellDesktopDirectory(root);
        for (int i = 0; i < 2; i++) {
            assertEquals(null, directory.readState());
            assertEquals(null, directory.openWallpaper());
            assertFalse(directory.deleteWallpaper());
            if (i == 0) {
                assertTrue(Files.notExists(root));
                Files.createDirectory(root);
            }
        }
        assertTrue(Files.notExists(root.resolve(ShellDesktopDirectory.METADATA_DIRECTORY)));
        directory.writeState(bytes("state"));
        assertArrayEquals(bytes("state"), directory.readState());
    }

    @Test public void invalidMetadataParentsAreNotAbsence() throws IOException {
        Path parent = temporary.newFolder().toPath(), root = Files.createDirectory(parent.resolve("Desktop"));
        Path metadata = root.resolve(ShellDesktopDirectory.METADATA_DIRECTORY);
        var directory = new ShellDesktopDirectory(root);
        Files.createSymbolicLink(metadata, parent);
        assertThrows(IllegalStateException.class, directory::readState);
        assertThrows(IllegalStateException.class, directory::openWallpaper);
        assertThrows(IllegalStateException.class, directory::deleteWallpaper);
        Files.delete(metadata);
        Files.delete(root);
        Files.createSymbolicLink(root, parent);
        assertThrows(IllegalStateException.class, directory::readState);
    }

    private static byte[] bytes(final String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static List<Path> children(final Path directory) throws IOException {
        try (var paths = Files.list(directory)) {
            return paths.collect(Collectors.toList());
        }
    }
}
