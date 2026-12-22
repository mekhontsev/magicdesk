package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.*;
import java.util.Base64;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import io.github.mekhontsev.magicdesk.AutomationFileTransfers.FileIdentity;

public final class AutomationFileTransfersTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();
    @Rule public final TestFileSystem files = new TestFileSystem();
    private static final String ID = "transfer_1234567890";
    private final byte[] bytes = "resumable binary \u0000 content".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    private AutomationFileTransfers transfers() {
        return new AutomationFileTransfers(temporary.getRoot().toPath().resolve("journal"), new Storage());
    }
    private String target() { return files.root().resolve("file.bin").toString(); }
    private JSONObject id() throws Exception { return new JSONObject().put("transferId", ID); }
    private JSONObject begin() throws Exception {
        return id().put("path", target()).put("size", bytes.length)
                .put("sha256", AutomationFileTransfers.digest(new ByteArrayInputStream(bytes)));
    }
    private JSONObject chunk() throws Exception {
        return id().put("offset", 0).put("data", Base64.getEncoder().encodeToString(bytes));
    }

    @Test public void resumeBindsEveryStepToTheSameExecutorIncludingApkConsumption() throws Exception {
        var app = new Storage("app:123");
        var other = new Storage("app:124");
        var shell = new Storage("shell:2000");
        transfers().execute("files.upload_begin", begin(), app);
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.upload_begin", begin(), shell));
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.upload_chunk", chunk(), other));
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.upload_status", id()));
        transfers().execute("files.upload_chunk", chunk(), new Storage("app:123"));
        assertThrows(IllegalArgumentException.class, () -> transfers().takeUpload(ID, begin().getString("sha256"),
                file -> { throw new AssertionError("foreign upload must not reach the opener"); }));
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.upload_abort", id(), other));
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.upload_commit", id()));
        transfers().execute("files.upload_commit", id(), app);
        var download = id().put("transferId", "download_1234567890").put("path", target());
        transfers().execute("files.download_begin", download, app);
        download.put("offset", 0);
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.download_chunk", download));
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.download_finish", download, other));
        assertArrayEquals(bytes, Base64.getDecoder().decode(
                transfers().execute("files.download_chunk", download, app).getString("data")));
        transfers().execute("files.download_finish", download, app);
    }

    @Test public void uploadResumesAfterProcessRestartAndCommitRetryDoesNotRewrite() throws Exception {
        transfers().execute("files.upload_begin", begin());
        assertFalse(Files.exists(files.path(target())));
        assertEquals(bytes.length, transfers().execute("files.upload_chunk", chunk()).getLong("offset"));
        assertEquals(bytes.length, transfers().execute("files.upload_begin", begin()).getLong("offset"));
        transfers().execute("files.upload_chunk", chunk());
        transfers().execute("files.upload_commit", id());
        assertArrayEquals(bytes, Files.readAllBytes(files.path(target())));
        Files.writeString(files.path(target()), "user changed after commit");
        transfers().execute("files.upload_commit", id());
        transfers().execute("files.upload_abort", id());
        assertEquals("user changed after commit", Files.readString(files.path(target())));
    }

    @Test public void abandonedActiveTransfersAreReclaimedButRecentOnesAreKept() throws Exception {
        final java.nio.file.Path journal = temporary.getRoot().toPath().resolve("journal");
        for (int i = 0; i < AutomationFileTransfers.MAX_TRANSFERS; i++) {
            transfers().execute("files.upload_begin", begin().put("transferId", "abandoned_" + i + "_1234567890")
                    .put("path", files.root().resolve("upload-" + i).toString()));
        }
        // Recent active transfers are protected: the limit still applies.
        org.junit.Assert.assertThrows(java.io.IOException.class, () -> transfers().execute("files.upload_begin", begin()));
        final long old = System.currentTimeMillis() - AutomationFileTransfers.ABANDONED_AFTER_MILLIS - 60_000;
        try (var records = Files.list(journal)) {
            for (Path record : records.toList()) Files.setLastModifiedTime(record,
                    java.nio.file.attribute.FileTime.fromMillis(old));
        }
        String resumed = "abandoned_0_1234567890";
        transfers().execute("files.upload_status", new JSONObject().put("transferId", resumed));
        assertEquals("active", transfers().execute("files.upload_begin", begin()).getString("state"));
        assertTrue(Files.exists(files.root().resolve(".part-" + resumed)));
        assertEquals("active", transfers().execute("files.upload_status",
                new JSONObject().put("transferId", resumed)).getString("state"));
        try (var parts = Files.list(files.root())) {
            assertEquals(AutomationFileTransfers.MAX_TRANSFERS, parts.filter(
                    path -> path.getFileName().toString().startsWith(".part-")).count());
        }
    }

    @Test public void wrongRetryOffsetDigestAndIdReuseAreRejected() throws Exception {
        transfers().execute("files.upload_begin", begin());
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.upload_chunk", chunk().put("offset", 1)));
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.upload_begin", begin().put("size", 99)));
        transfers().execute("files.upload_chunk", chunk());
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.upload_chunk",
                chunk().put("data", Base64.getEncoder().encodeToString(new byte[bytes.length]))));
        final Path part = files.root().resolve(".part-" + ID);
        Files.write(part, new byte[bytes.length]);
        assertThrows(IOException.class, () -> transfers().execute("files.upload_commit", id()));
        assertFalse(Files.exists(files.path(target())));
    }

    @Test public void numericArgumentsCannotWrapToAValidSizeOrOffset() throws Exception {
        var overflow = java.math.BigInteger.ONE.shiftLeft(64);
        assertThrows(IllegalArgumentException.class, () ->
                transfers().execute("files.upload_begin", begin().put("size", overflow)));
        transfers().execute("files.upload_begin", begin());
        assertThrows(IllegalArgumentException.class, () ->
                transfers().execute("files.upload_chunk", chunk().put("offset", overflow)));
        assertEquals(0L, transfers().execute("files.upload_status", id()).getLong("offset"));
        Files.write(files.path(target()), bytes);
        var download = id().put("transferId", "download_1234567890");
        transfers().execute("files.download_begin", download.put("path", target()));
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.download_chunk",
                download.put("offset", overflow)));
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.download_chunk",
                download.put("offset", 0).put("length", (1L << 32) + 1)));
    }

    @Test public void committedMoveCanBeRecoveredBeforeJournalCommit() throws Exception {
        transfers().execute("files.upload_begin", begin());
        transfers().execute("files.upload_chunk", chunk());
        Files.move(files.root().resolve(".part-" + ID), files.path(target()));
        assertEquals("completed", transfers().execute("files.upload_commit", id()).getString("state"));
    }

    @Test public void downloadRejectsChangedSourceAndChecksDirection() throws Exception {
        Files.write(files.path(target()), bytes);
        transfers().execute("files.download_begin", id().put("path", target()));
        final JSONObject chunk = transfers().execute("files.download_chunk", id().put("offset", 0));
        assertArrayEquals(bytes, Base64.getDecoder().decode(chunk.getString("data")));
        assertTrue(chunk.getBoolean("eof"));
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.upload_abort", id()));
        Files.writeString(files.path(target()), "changed");
        assertThrows(IOException.class, () -> transfers().execute("files.download_chunk", id().put("offset", 0)));
        transfers().execute("files.download_finish", id());
        assertTrue(Files.exists(files.path(target())));
    }

    @Test public void existingDestinationNeedsExplicitOverwrite() throws Exception {
        Files.writeString(files.path(target()), "original");
        transfers().execute("files.upload_begin", begin());
        transfers().execute("files.upload_chunk", chunk());
        assertThrows(IOException.class, () -> transfers().execute("files.upload_commit", id()));
        assertEquals("original", Files.readString(files.path(target())));
        transfers().execute("files.upload_abort", id());
    }

    @Test public void abortRecoversIfFileWasDeletedBeforeJournalCommit() throws Exception {
        transfers().execute("files.upload_begin", begin());
        Files.delete(files.root().resolve(".part-" + ID));
        assertEquals("aborted", transfers().execute("files.upload_abort", id()).getString("state"));
        assertEquals("aborted", transfers().execute("files.upload_abort", id()).getString("state"));
        assertFalse(Files.exists(files.path(target())));
    }

    @Test public void consumeKeepsOnlyTheVerifiedOpenFileAndNeverTouchesTheDestination() throws Exception {
        var transfer = transfers();
        var store = new Storage();
        String sha = begin().getString("sha256");
        Files.writeString(files.path(target()), "existing");
        transfer.execute("files.upload_begin", begin());
        assertThrows(IllegalArgumentException.class, () -> transfer.takeUpload(ID, sha, f -> store.read(f, 0)));
        transfer.execute("files.upload_chunk", chunk());
        assertThrows(IllegalArgumentException.class, () -> transfer.takeUpload(ID, "0".repeat(64), f -> store.read(f, 0)));
        try (var fd = transfers().takeUpload(ID, sha, f -> store.read(f, 0))) {
            assertFalse(Files.exists(files.root().resolve(".part-" + ID)));
            transfers().execute("files.upload_abort", id());
            assertArrayEquals(bytes, fd.readAllBytes());
        }
        assertEquals("consumed", transfers().execute("files.upload_status", id()).getString("state"));
        assertThrows(IllegalArgumentException.class, () -> transfer.execute("files.upload_commit", id()));
        assertThrows(IllegalArgumentException.class, () -> transfer.takeUpload(ID, sha, f -> store.read(f, 0)));
        assertEquals("existing", Files.readString(files.path(target())));
    }

    @Test public void consumedUploadNeverFollowsACommittedOrReplacedPath() throws Exception {
        var transfer = transfers(); var store = new Storage();
        String sha = begin().getString("sha256");
        transfer.execute("files.upload_begin", begin());
        transfer.execute("files.upload_chunk", chunk());
        var part = files.root().resolve(".part-" + ID);
        var saved = part.resolveSibling("saved");
        Files.move(part, saved);
        Files.writeString(part, "replacement");
        assertThrows(IOException.class, () -> transfer.takeUpload(ID, sha, f -> store.read(f, 0)));
        assertEquals("replacement", Files.readString(part));
        Files.move(saved, part, StandardCopyOption.REPLACE_EXISTING);
        transfer.execute("files.upload_commit", id());
        assertThrows(IllegalArgumentException.class, () -> transfer.takeUpload(ID, sha, f -> store.read(f, 0)));
        assertArrayEquals(bytes, Files.readAllBytes(files.path(target())));
    }

    @Test public void abortNeverDeletesReplacementFile() throws Exception {
        transfers().execute("files.upload_begin", begin());
        final Path part = files.root().resolve(".part-" + ID);
        Files.move(part, part.resolveSibling("original.bin"));
        Files.writeString(part, "replacement");
        assertThrows(IOException.class, () -> transfers().execute("files.upload_abort", id()));
        assertEquals("replacement", Files.readString(part));
    }

    @Test public void rejectsTraversalAndUnboundedMetadata() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> transfers().execute("files.upload_begin", begin().put("transferId", "../invalid")));
        for (int i = 0; i < AutomationFileTransfers.MAX_TRANSFERS; i++) {
            transfers().execute("files.upload_begin", begin().put("transferId", "transfer_1234567890_" + i));
        }
        assertThrows(IOException.class, () -> transfers().execute("files.upload_begin", begin()));
    }

    @Test public void oversizedJournalRejectsBeginAndCleansTheStagedUpload() throws Exception {
        String path = files.root().resolve("x".repeat(16384)).toString();
        assertThrows(IOException.class, () -> transfers().execute("files.upload_begin", begin().put("path", path)));
        assertFalse(Files.exists(files.root().resolve(".part-" + ID)));
        assertEquals("active", transfers().execute("files.upload_begin", begin()).getString("state"));
    }

    private final class Storage implements AutomationFileTransfers.Storage {
        private final String scope;
        Storage() { this("shell"); }
        Storage(String scope) { this.scope = scope; }
        @Override public String scope() { return scope; }
        @Override public FileIdentity stat(String path) throws IOException {
            final var attrs = Files.readAttributes(files.path(path), java.nio.file.attribute.BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            return new FileIdentity(path, 0, attrs.fileKey().hashCode(), attrs.size(), attrs.lastModifiedTime().toMillis());
        }
        @Override public FileIdentity create(String target, String id) throws IOException {
            return stat(Files.createFile(files.path(target).resolveSibling(".part-" + id)).toString());
        }
        private void verify(FileIdentity file) throws IOException {
            if (!file.sameFile(stat(file.path()))) throw new IOException("identity changed");
        }
        @Override public InputStream read(FileIdentity file, long offset) throws IOException {
            verify(file);
            final var channel = java.nio.channels.FileChannel.open(files.path(file.path()));
            channel.position(offset);
            return java.nio.channels.Channels.newInputStream(channel);
        }
        @Override public void write(FileIdentity file, long offset, byte[] data) throws IOException {
            verify(file);
            try (var channel = java.nio.channels.FileChannel.open(
                    files.path(file.path()), StandardOpenOption.WRITE)) {
                channel.position(offset);
                final var buffer = java.nio.ByteBuffer.wrap(data);
                while (buffer.hasRemaining()) channel.write(buffer);
            }
        }
        @Override public FileIdentity publish(FileIdentity file, String target, boolean overwrite) throws IOException {
            verify(file);
            if (overwrite) Files.move(files.path(file.path()), files.path(target), StandardCopyOption.REPLACE_EXISTING);
            else Files.move(files.path(file.path()), files.path(target));
            return stat(target);
        }
        @Override public void delete(FileIdentity file) throws IOException {
            try {
                verify(file);
                Files.delete(files.path(file.path()));
            } catch (NoSuchFileException absent) {
                // Same retry contract as ShellFileSystem's identity-verified cleanup.
            }
        }
    }
}
