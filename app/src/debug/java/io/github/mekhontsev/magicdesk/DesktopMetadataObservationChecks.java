package io.github.mekhontsev.magicdesk;

import android.os.SystemClock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Exercise real inotify replacement ordering without using the user's Desktop. */
final class DesktopMetadataObservationChecks {
    static void verify(Path parent) throws Exception {
        Path temp = Files.createTempDirectory(parent, "desktop-observer-");
        Path root = temp.resolve("Desktop"), metadata = root.resolve(ShellDesktopDirectory.METADATA_DIRECTORY);
        var events = new LinkedBlockingQueue<String>();
        try (var owner = new ShellDesktopDirectory(root)) {
            owner.startObserver(new IDesktopFolderObserverCallback.Stub() {
                @Override public void onDesktopFolderChanged(String path) { events.add(path); }
            });
            if (Files.exists(metadata)) throw new AssertionError("Subscription created metadata");
            Files.createDirectory(metadata);
            await(events, ShellDesktopDirectory.METADATA_DIRECTORY);
            Files.move(metadata, temp.resolve("saved"));
            await(events, ShellDesktopDirectory.METADATA_DIRECTORY);
            if (owner.readState() != null || owner.openWallpaper() != null || owner.deleteWallpaper()
                    || Files.exists(metadata)) throw new AssertionError("Absent metadata was recreated");
            Files.createFile(metadata);
            Files.createFile(root.resolve("barrier"));
            if (!await(events, "barrier").contains(ShellDesktopDirectory.METADATA_DIRECTORY))
                throw new AssertionError("Invalid replacement was not published");
            Files.delete(metadata);
            Files.move(temp.resolve("saved"), metadata);
            Files.createFile(root.resolve("restored"));
            await(events, "restored");
            owner.writeState(new byte[]{42});
            await(events, ShellDesktopDirectory.STATE_RELATIVE_PATH);
            if (!java.util.Arrays.equals(owner.readState(), new byte[]{42}))
                throw new AssertionError("Restored metadata not readable");
        } finally {
            FileTreeDeletion.deleteIfExists(temp);
        }
    }

    private static List<String> await(LinkedBlockingQueue<String> events, String expected) throws InterruptedException {
        var seen = new ArrayList<String>();
        long deadline = SystemClock.elapsedRealtime() + 5000;
        // EVENT_WAIT: exact inotify publication or failure; other events do not extend the deadline.
        while (true) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            String event = remaining <= 0 ? null : events.poll(remaining, TimeUnit.MILLISECONDS);
            if (event == null) throw new AssertionError("Missing " + expected + ", observed " + seen);
            seen.add(event);
            if (expected.equals(event)) return seen;
        }
    }

    private DesktopMetadataObservationChecks() {}
}
