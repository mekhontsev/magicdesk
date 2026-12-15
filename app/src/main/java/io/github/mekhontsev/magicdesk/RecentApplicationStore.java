package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Bounded private launch history. Each record is a complete Desktop Entry, never a live task. */
final class RecentApplicationStore {
    static final int LIMIT = 24;
    private static final Comparator<Entry> NEWEST_FIRST =
            Comparator.comparingLong(Entry::lastUsed).reversed().thenComparing(Entry::key);
    record Entry(DesktopApplicationShortcut shortcut, String sourcePath, String termuxPackage, long lastUsed) {
        Entry {
            // Launch recipes contain Android paths, independent of the build host's filesystem.
            if (shortcut == null || sourcePath == null || termuxPackage == null || lastUsed <= 0 || lastUsed == Long.MAX_VALUE
                    || sourcePath.indexOf('\0') >= 0
                    || !sourcePath.isEmpty() && !sourcePath.startsWith("/")
                    || !termuxPackage.isEmpty() && !PackageNameValidator.isSafe(termuxPackage)
                    || shortcut.launchTarget != null && shortcut.application == null
                    || shortcut.hasExecLaunch() && shortcut.execBackend == DesktopExecBackend.TERMUX
                            && termuxPackage.isEmpty()) {
                throw new IllegalArgumentException("Invalid recent launch");
            }
        }

        String key() { return ApplicationRecipeKey.of(shortcut, sourcePath, termuxPackage); }

        Entry usedAt(long time) { return new Entry(shortcut, sourcePath, termuxPackage, time); }
    }

    private final Path directory;
    RecentApplicationStore(Path directory) { this.directory = directory; }

    List<Entry> read() throws IOException {
        if (!Files.exists(directory)) return List.of();
        final List<Entry> entries = new ArrayList<>();
        try (var paths = Files.newDirectoryStream(directory, "*.desktop")) {
            for (Path path : paths) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 64 * 1024) continue;
                try (var input = Files.newInputStream(path)) {
                    Entry entry = DesktopEntryFile.parseRecent(DesktopEntryFile.readUtf8(input));
                    if (entry != null && path.getFileName().toString().equals(entry.key() + ".desktop")) entries.add(entry);
                } catch (IllegalArgumentException ignored) {
                    // One malformed record must not hide the remaining history.
                }
            }
        }
        entries.sort(NEWEST_FIRST);
        return List.copyOf(entries);
    }

    List<Entry> record(Entry entry) throws IOException {
        final List<Entry> previous = read();
        // Preserve a strict order when clocks move backwards or launches share a millisecond.
        long time = previous.isEmpty() ? entry.lastUsed() : Math.max(entry.lastUsed(), Math.min(Long.MAX_VALUE - 1, previous.get(0).lastUsed() + 1));
        entry = entry.usedAt(time);
        final String encoded = DesktopEntryFile.encodeRecent(entry);
        final String key = entry.key();
        final Entry stored = DesktopEntryFile.parseRecent(encoded);
        if (stored == null || !key.equals(stored.key())) throw new IOException("Cannot persist recent launch identity");
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, ".recent-", ".tmp");
        try {
            Files.write(temporary, encoded.getBytes(StandardCharsets.UTF_8));
            Files.move(temporary, directory.resolve(key + ".desktop"),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
        // RecentApplications serializes edits. The other records in this snapshot did not change.
        List<Entry> current = new ArrayList<>(previous);
        current.removeIf(old -> old.key().equals(key));
        current.add(stored);
        current.sort(NEWEST_FIRST);
        for (int i = LIMIT; i < current.size(); i++) Files.deleteIfExists(directory.resolve(current.get(i).key() + ".desktop"));
        return List.copyOf(current.subList(0, Math.min(LIMIT, current.size())));
    }

    List<Entry> removeSource(String termuxPackage, String sourcePath) throws IOException {
        if (termuxPackage == null || termuxPackage.isEmpty() || sourcePath == null || sourcePath.isEmpty())
            throw new IllegalArgumentException("A bound launcher source is required");
        List<Entry> remaining = new ArrayList<>();
        for (Entry entry : read()) {
            if (entry.termuxPackage().equals(termuxPackage) && entry.sourcePath().equals(sourcePath)) {
                Files.deleteIfExists(directory.resolve(entry.key() + ".desktop"));
            } else {
                remaining.add(entry);
            }
        }
        return List.copyOf(remaining);
    }

    List<Entry> remove(Entry entry) throws IOException {
        Files.deleteIfExists(directory.resolve(entry.key() + ".desktop"));
        return read();
    }

    List<Entry> clear() throws IOException {
        if (!Files.exists(directory)) return List.of();
        // Clear invalid history records too, without following links or touching launch sources.
        try (var paths = Files.newDirectoryStream(directory, "*.desktop")) {
            for (Path path : paths) {
                if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(path);
            }
        }
        return List.of();
    }
}
