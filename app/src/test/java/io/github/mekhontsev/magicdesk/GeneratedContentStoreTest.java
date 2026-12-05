package io.github.mekhontsev.magicdesk;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;

import static org.junit.Assert.*;

public final class GeneratedContentStoreTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final long NOW = 1_700_000_000_000L;

    @Test public void exportedBytesRemainReadableUntilExpiry() throws Exception {
        File dir = temporary.newFolder();
        String id = GeneratedContentStore.CONTENT.publish(dir, out -> out.write(new byte[]{1, 2, 3}), NOW);
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(
                GeneratedContentStore.CONTENT.resolve(dir, id, NOW + 1).toPath()));
        assertThrows(FileNotFoundException.class, () -> GeneratedContentStore.CONTENT.resolve(
                dir, id, NOW + GeneratedContentStore.LIFETIME_MILLIS));
        GeneratedContentStore.CONTENT.publish(dir, out -> out.write(4), NOW + GeneratedContentStore.LIFETIME_MILLIS);
        assertFalse(new File(GeneratedContentStore.CONTENT.directory(dir), id).exists());
    }

    @Test public void failedWriterLeavesNoPartialExport() throws Exception {
        File dir = temporary.newFolder();
        assertThrows(IOException.class, () -> GeneratedContentStore.CONTENT.publish(dir, out -> {
            out.write(1); throw new IOException("failed");
        }, NOW));
        assertEquals(0, GeneratedContentStore.CONTENT.directory(dir).list().length);
    }

    @Test public void rejectsPathsAndMissingIds() throws Exception {
        File dir = temporary.newFolder();
        for (String id : new String[]{"../private", "/etc/passwd", "", "a/b",
                "00000000-0000-0000-0000-000000000000"}) {
            assertThrows(FileNotFoundException.class, () -> GeneratedContentStore.CONTENT.resolve(dir, id, NOW));
        }
    }

    @Test public void quotaRejectsExportWithoutEvictingFreshFiles() throws Exception {
        File dir = temporary.newFolder();
        String id = GeneratedContentStore.CONTENT.publish(dir, out -> out.write(1), NOW);
        File file = new File(GeneratedContentStore.CONTENT.directory(dir), id);
        try (RandomAccessFile sparse = new RandomAccessFile(file, "rw")) {
            sparse.setLength(GeneratedContentStore.MAX_BYTES - 1);
        }
        assertTrue(file.setLastModified(NOW));
        assertThrows(IOException.class, () -> GeneratedContentStore.CONTENT.publish(dir, out -> out.write(new byte[2]), NOW));
        assertEquals(1, GeneratedContentStore.CONTENT.directory(dir).list().length);
        assertEquals(file, GeneratedContentStore.CONTENT.resolve(dir, id, NOW));
    }

    @Test public void countLimitAndCancellationAreBounded() throws Exception {
        File dir = temporary.newFolder();
        try {
            Thread.currentThread().interrupt();
            assertThrows(IOException.class, () -> GeneratedContentStore.CONTENT.publish(dir, out -> out.write(1), NOW));
        } finally { Thread.interrupted(); }
        assertEquals(0, GeneratedContentStore.CONTENT.directory(dir).list().length);
        for (int i = 0; i < 128; i++) GeneratedContentStore.CONTENT.publish(dir, out -> out.write(1), NOW);
        assertThrows(IOException.class, () -> GeneratedContentStore.CONTENT.publish(dir, out -> out.write(1), NOW));
        assertEquals(128, GeneratedContentStore.CONTENT.directory(dir).list().length);
    }

    @Test public void archiveQuotaIsExplicitAndKeepsOrdinaryExportsIndependent() throws Exception {
        File archive = temporary.newFolder(), ordinary = temporary.newFolder();
        var limited = new GeneratedContentStore("archives", dir -> 10);
        String id = limited.publish(archive, out -> out.write(new byte[8]), NOW);
        assertThrows(IOException.class, () -> limited.publish(archive,
                out -> out.write(new byte[3]), NOW));
        assertEquals(1, limited.directory(archive).list().length);
        assertEquals(8, limited.resolve(archive, id, NOW).length());
        assertNotNull(GeneratedContentStore.CONTENT.publish(ordinary, out -> out.write(new byte[32]), NOW));
        var full = new GeneratedContentStore("full", dir -> 0);
        assertThrows(IOException.class, () -> full.publish(archive,
                out -> fail("Full storage must not call writer"), NOW));
    }

    @Test public void unfinishedExportHasNoResolvableId() throws Exception {
        File dir = temporary.newFolder();
        String id = GeneratedContentStore.CONTENT.publish(dir, out -> {
            out.write(42);
            for (String name : GeneratedContentStore.CONTENT.directory(dir).list())
                assertThrows(FileNotFoundException.class, () -> GeneratedContentStore.CONTENT.resolve(dir, name, NOW));
        }, NOW);
        assertEquals(1, GeneratedContentStore.CONTENT.resolve(dir, id, NOW).length());
    }

    @Test public void interruptedFinalWriteDoesNotPublishOrChargeQuota() throws Exception {
        File cache = temporary.newFolder();
        try {
            assertThrows(java.io.InterruptedIOException.class, () -> GeneratedContentStore.CONTENT.publish(cache, out -> {
                out.write(1);
                Thread.currentThread().interrupt();
            }, NOW));
        } finally { Thread.interrupted(); }
        assertEquals(0, GeneratedContentStore.CONTENT.directory(cache).list().length);
    }

    @Test public void abandonedStagingDoesNotConsumeQuotaOrOverwriteCurrentWriter() throws Exception {
        File cache = temporary.newFolder();
        var store = new GeneratedContentStore("test", dir -> 2);
        var directory = Files.createDirectory(store.directory(cache).toPath());
        Files.write(directory.resolve(".pending"), new byte[3]);
        String id = store.publish(cache, out -> {
            out.write(1);
            assertThrows(IOException.class, () -> store.publish(cache, inner -> inner.write(3), NOW));
            out.write(2);
        }, NOW);
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(store.resolve(cache, id, NOW).toPath()));
        assertEquals(1, store.directory(cache).list().length);
    }

    @Test public void stalledArchiveCannotBlockOrdinaryPublication() throws Exception {
        File cache = temporary.newFolder();
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var workers = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var slow = workers.submit(() -> GeneratedContentStore.ARCHIVES.publish(cache, out -> {
                entered.countDown();
                // EVENT_WAIT: the test releases this writer after the independent publish.
                try { release.await(); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt(); throw new IOException(e);
                }
                out.write(1);
            }, NOW));
            assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS));
            var quick = workers.submit(() -> GeneratedContentStore.CONTENT.publish(cache, out -> out.write(2), NOW));
            assertNotNull(quick.get(3, java.util.concurrent.TimeUnit.SECONDS));
            release.countDown();
            assertNotNull(slow.get(3, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS));
        }
    }
}
