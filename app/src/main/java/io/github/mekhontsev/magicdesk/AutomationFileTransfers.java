package io.github.mekhontsev.magicdesk;

import org.json.JSONObject;
import org.json.JSONException;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Resumable, bounded transfers. The journal owns identities, never a long-lived descriptor. */
final class AutomationFileTransfers {
    static final int CHUNK_BYTES = 128 * 1024;
    static final int MAX_TRANSFERS = 16;
    private static final int MAX_JOURNAL_BYTES = 16 * 1024;
    /** An active transfer with no request for this long is abandoned and may be reclaimed. */
    static final long ABANDONED_AFTER_MILLIS = 24L * 60 * 60 * 1000;

    record FileIdentity(String path, long device, long inode, long size, long modified) {
        JSONObject json() throws JSONException {
            return new JSONObject().put("path", path).put("device", device).put("inode", inode)
                    .put("size", size).put("modified", modified);
        }
        static FileIdentity parse(JSONObject json) throws JSONException {
            return new FileIdentity(json.getString("path"), json.getLong("device"),
                    json.getLong("inode"), json.getLong("size"), json.getLong("modified"));
        }
        boolean sameFile(FileIdentity other) { return device == other.device && inode == other.inode; }
    }

    interface Storage {
        default String scope() { return "shell"; }
        FileIdentity stat(String path) throws IOException;
        FileIdentity create(String target, String id) throws IOException;
        InputStream read(FileIdentity file, long offset) throws IOException;
        void write(FileIdentity file, long offset, byte[] data) throws IOException;
        FileIdentity publish(FileIdentity file, String target, boolean overwrite) throws IOException;
        /** Delete only this identity; an already absent file is a successful retry. */
        void delete(FileIdentity file) throws IOException;
    }

    interface VerifiedOpener<T extends Closeable> {
        T open(FileIdentity file) throws IOException;
    }

    /** Hand an unpublished upload to a digest-checking consumer; no pathname outlives the handoff. */
    synchronized <T extends Closeable> T takeUpload(String id, String sha, VerifiedOpener<T> opener)
            throws IOException, JSONException {
        final JSONObject transfer = load(identifier(id), mStorage);
        requireActive(transfer);
        if (!transfer.getBoolean("upload") || !sha.equals(transfer.getString("sha256"))
                || transfer.getLong("offset") != transfer.getLong("size")) {
            throw new IllegalArgumentException("complete unpublished upload with matching SHA-256 required");
        }
        final FileIdentity file = FileIdentity.parse(transfer.getJSONObject("file"));
        final T descriptor = opener.open(file);
        try {
            mStorage.delete(file);
            save(transfer.put("state", "consumed"));
            return descriptor;
        } catch (IOException | JSONException | RuntimeException failure) {
            try (descriptor) { throw failure; }
        }
    }

    private final Path mDirectory;
    private final Storage mStorage;
    private final Map<String, Long> leaseWrites = new HashMap<>();

    AutomationFileTransfers(Path directory, Storage storage) {
        mDirectory = directory;
        mStorage = storage;
    }

    JSONObject execute(String name, JSONObject args) throws IOException, JSONException {
        return execute(name, args, mStorage);
    }

    synchronized JSONObject execute(String name, JSONObject args, Storage storage) throws IOException, JSONException {
        final String id = identifier(args.getString("transferId"));
        if (name.equals("files.upload_begin")) return begin(id, args, true, storage);
        if (name.equals("files.download_begin")) return begin(id, args, false, storage);
        final JSONObject transfer = load(id, storage);
        final boolean upload = transfer.getBoolean("upload");
        if (name.startsWith("files.upload_") != upload) throw new IllegalArgumentException("wrong transfer direction");
        switch (name) {
            case "files.upload_status": return status(transfer);
            case "files.upload_chunk": return upload(transfer, args, storage);
            case "files.upload_commit": return commit(transfer, storage);
            case "files.upload_abort":
                if (transfer.getString("state").equals("active")) {
                    storage.delete(FileIdentity.parse(transfer.getJSONObject("file")));
                    transfer.put("state", "aborted");
                    save(transfer);
                }
                return status(transfer);
            case "files.download_chunk": return download(transfer, args, storage);
            case "files.download_finish":
                transfer.put("state", "completed");
                save(transfer);
                return status(transfer);
            default: throw new IllegalArgumentException("unknown transfer command");
        }
    }

    private JSONObject begin(String id, JSONObject args, boolean upload, Storage storage) throws IOException, JSONException {
        final String path = args.getString("path");
        final Path target = Path.of(path);
        if (target.getParent() == null || !target.isAbsolute() || !target.normalize().toString().equals(path)) {
            throw new IllegalArgumentException("path must be absolute and normalized");
        }
        final long size = upload ? AutomationJsonArguments.requiredLong(args, "size") : 0;
        final String sha = upload ? digestArgument(args.getString("sha256")) : "";
        if (size < 0) throw new IllegalArgumentException("size must be nonnegative");
        final boolean overwrite = upload && args.optBoolean("overwrite", false);
        if (Files.exists(journal(id))) {
            final JSONObject old = load(id, storage);
            if (!path.equals(old.getString("path")) || upload != old.getBoolean("upload")
                    || (upload && (size != old.getLong("size") || !sha.equals(old.getString("sha256"))
                    || overwrite != old.getBoolean("overwrite")))) {
                throw new IllegalArgumentException("transferId already belongs to another request");
            }
            return status(old);
        }
        reserveJournal(storage);
        final FileIdentity file = upload ? storage.create(path, id) : storage.stat(path);
        final JSONObject transfer = new JSONObject().put("transferId", id).put("path", path)
                .put("scope", storage.scope())
                .put("upload", upload).put("overwrite", overwrite).put("file", file.json())
                .put("size", upload ? size : file.size).put("offset", 0)
                .put("sha256", upload ? sha : digest(storage.read(file, 0)))
                .put("state", "active");
        try {
            if (!upload) verifySnapshot(file, storage);
            save(transfer);
        } catch (IOException | JSONException failure) {
            if (upload) {
                try { storage.delete(file); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            }
            throw failure;
        }
        return status(transfer);
    }

    private JSONObject upload(JSONObject transfer, JSONObject args, Storage storage) throws IOException, JSONException {
        requireActive(transfer);
        final String encoded = args.getString("data");
        if (encoded.length() > (CHUNK_BYTES + 2) / 3 * 4) throw new IllegalArgumentException("chunk too large");
        final byte[] data = Base64.getDecoder().decode(encoded);
        if (data.length == 0 || data.length > CHUNK_BYTES) throw new IllegalArgumentException("invalid chunk size");
        final long offset = AutomationJsonArguments.requiredLong(args, "offset");
        final long acknowledged = transfer.getLong("offset");
        final long size = transfer.getLong("size");
        if (offset < 0 || offset > size || data.length > size - offset) {
            throw new IllegalArgumentException("chunk exceeds declared file size");
        }
        final FileIdentity file = FileIdentity.parse(transfer.getJSONObject("file"));
        if (offset < acknowledged && data.length <= acknowledged - offset) {
            try (InputStream stream = storage.read(file, offset)) {
                if (!Arrays.equals(data, ByteStreams.readUpTo(stream, data.length))) {
                    throw new IllegalArgumentException("retry contains different bytes");
                }
            }
        } else if (offset == acknowledged) {
            storage.write(file, offset, data);
            // A crash before journal commit is recoverable by rewriting this same chunk.
            transfer.put("offset", offset + data.length);
            save(transfer);
        } else throw new IllegalArgumentException("offset does not match acknowledged upload position");
        return status(transfer);
    }

    private JSONObject commit(JSONObject transfer, Storage storage) throws IOException, JSONException {
        if (transfer.getString("state").equals("completed")) return status(transfer);
        requireActive(transfer);
        if (transfer.getLong("offset") != transfer.getLong("size")) throw new IllegalArgumentException("upload incomplete");
        final FileIdentity file = FileIdentity.parse(transfer.getJSONObject("file"));
        final String target = transfer.getString("path");
        FileIdentity current;
        try { current = storage.stat(file.path); }
        catch (IOException missing) {
            // Publishing may have succeeded before the process or connection disappeared.
            current = storage.stat(target);
            if (!file.sameFile(current)) throw missing;
        }
        if (!file.sameFile(current) || current.size != transfer.getLong("size")
                || !digest(storage.read(current, 0)).equals(transfer.getString("sha256"))) {
            throw new IOException("upload identity, size or SHA-256 mismatch");
        }
        if (!current.path.equals(target)) storage.publish(current, target, transfer.getBoolean("overwrite"));
        transfer.put("state", "completed");
        save(transfer);
        return status(transfer);
    }

    private JSONObject download(JSONObject transfer, JSONObject args, Storage storage) throws IOException, JSONException {
        requireActive(transfer);
        final FileIdentity file = FileIdentity.parse(transfer.getJSONObject("file"));
        final long offset = AutomationJsonArguments.requiredLong(args, "offset");
        final int length = AutomationJsonArguments.optionalInt(args, "length", CHUNK_BYTES);
        if (offset < 0 || offset > file.size || length < 1 || length > CHUNK_BYTES) {
            throw new IllegalArgumentException("invalid download range");
        }
        verifySnapshot(file, storage);
        final byte[] data;
        try (InputStream stream = storage.read(file, offset)) {
            data = ByteStreams.readUpTo(stream, (int) Math.min(length, file.size - offset));
        }
        if (data.length != Math.min(length, file.size - offset)) throw new IOException("file shortened during download");
        verifySnapshot(file, storage);
        return status(transfer).put("offset", offset).put("nextOffset", offset + data.length)
                .put("data", Base64.getEncoder().encodeToString(data)).put("eof", offset + data.length == file.size);
    }

    private static void verifySnapshot(FileIdentity file, Storage storage) throws IOException {
        final FileIdentity now = storage.stat(file.path);
        if (!file.sameFile(now) || file.size != now.size || file.modified != now.modified) {
            throw new IOException("file changed; begin a new download");
        }
    }

    private static void requireActive(JSONObject transfer) throws JSONException {
        if (!transfer.getString("state").equals("active")) throw new IllegalArgumentException("transfer is not active");
    }

    private JSONObject status(JSONObject transfer) throws JSONException, IOException {
        if ("active".equals(transfer.getString("state"))) {
            String id = transfer.getString("transferId");
            long now = System.currentTimeMillis();
            Long last = leaseWrites.get(id);
            // Read-only downloads and resumptions also renew the lease, without writing each chunk.
            if (last == null || now < last || now - last >= 60 * 60 * 1000L) {
                Files.setLastModifiedTime(journal(id), java.nio.file.attribute.FileTime.fromMillis(now));
                leaseWrites.put(id, now);
            }
        }
        return new JSONObject().put("transferId", transfer.getString("transferId"))
                .put("path", transfer.getString("path")).put("size", transfer.getLong("size"))
                .put("sha256", transfer.getString("sha256")).put("offset", transfer.getLong("offset"))
                .put("state", transfer.getString("state")).put("chunkBytes", CHUNK_BYTES);
    }

    static String identifier(String id) {
        if (!id.matches("[a-zA-Z0-9_-]{16,64}")) throw new IllegalArgumentException("transferId must have 16-64 letters, digits, underscores or hyphens");
        return id;
    }

    static String digestArgument(String value) {
        if (!value.matches("[a-fA-F0-9]{64}")) throw new IllegalArgumentException("SHA-256 must be 64 hexadecimal digits");
        return value.toLowerCase(Locale.ROOT);
    }

    static String digest(InputStream source) throws IOException {
        try (InputStream stream = source) {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            final byte[] buffer = new byte[CHUNK_BYTES];
            for (int count; (count = stream.read(buffer)) >= 0;) digest.update(buffer, 0, count);
            final StringBuilder hex = new StringBuilder(64);
            for (byte value : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", value & 255));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private Path journal(String id) { return mDirectory.resolve(id + ".json"); }

    private JSONObject load(String id) throws IOException, JSONException {
        return new JSONObject(PrivateTextJournal.read(journal(id), MAX_JOURNAL_BYTES));
    }

    private JSONObject load(String id, Storage storage) throws IOException, JSONException {
        JSONObject transfer = load(id);
        if (!storage.scope().equals(transfer.optString("scope", "shell")))
            throw new IllegalArgumentException("transferId belongs to a different executor");
        return transfer;
    }

    private void save(JSONObject transfer) throws IOException, JSONException {
        final String id = transfer.getString("transferId");
        final Path path = journal(id);
        PrivateTextJournal.write(path, transfer.toString(), MAX_JOURNAL_BYTES);
        if ("active".equals(transfer.getString("state"))) leaseWrites.put(id, System.currentTimeMillis());
        else leaseWrites.remove(id);
    }

    private void reserveJournal(Storage storage) throws IOException, JSONException {
        Files.createDirectories(mDirectory);
        final List<Path> records;
        try (var paths = Files.list(mDirectory)) {
            records = paths.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparingLong(p -> p.toFile().lastModified())).toList();
        }
        int count = records.size();
        final long staleBefore = System.currentTimeMillis() - ABANDONED_AFTER_MILLIS;
        for (Path record : records) {
            if (count < MAX_TRANSFERS) break;
            final String id = record.getFileName().toString().replace(".json", "");
            final JSONObject transfer = load(id);
            final boolean active = transfer.getString("state").equals("active");
            if (active && record.toFile().lastModified() >= staleBefore) continue;
            if (active && transfer.getBoolean("upload")) {
                if (!storage.scope().equals(transfer.optString("scope", "shell"))) continue;
                try { storage.delete(FileIdentity.parse(transfer.getJSONObject("file"))); }
                catch (IOException unavailable) { continue; } // Retain the identity for a later cleanup.
            }
            Files.delete(record);
            leaseWrites.remove(id);
            count--;
        }
        if (count >= MAX_TRANSFERS) throw new IOException("too many active transfers; abort or finish one first");
    }
}
