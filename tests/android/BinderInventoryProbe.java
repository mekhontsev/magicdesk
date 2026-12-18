package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;
import java.util.function.Consumer;

/** Run on ART: an SDK stub cannot exercise Parcel's file-descriptor transport. */
public final class BinderInventoryProbe {
    private static int oversized;

    public static void main(String[] args) {
        try {
            checkBlobs();
            checkInventories();
            require(oversized == 0, "incorrect Binder transport for " + oversized + " inventories");
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }

    private static void checkBlobs() {
        for (int size : new int[]{0, 16384, 16385, 2 * 1024 * 1024}) {
            byte[] data = new byte[size];
            for (int i = 0; i < size; i++) data[i] = (byte) (i * 13);
            Parcel wire = Parcel.obtain();
            try {
                ParcelBlob.writeLegacy(wire, data);
                wire.writeInt(93);
                require(wire.hasFileDescriptors() == (size > 16384), "legacy descriptor threshold");
                require(wire.dataSize() < 32768, "unbounded inline blob");
                wire.setDataPosition(0);
                require(java.util.Arrays.equals(data, ParcelBlob.readLegacy(wire)), "legacy blob " + size);
                require(wire.readInt() == 93 && wire.dataAvail() == 0, "legacy blob boundary");
            } finally { wire.recycle(); }
        }
    }

    private static void checkInventories() {
        for (int count : new int[]{0, 6, 7000}) {
            final DesktopFileInfo[] files = new DesktopFileInfo[count];
            final FrameworkTaskSnapshot[] tasks = new FrameworkTaskSnapshot[count];
            for (int i = 0; i < count; i++) {
                String name = "sample-long-file-name-for-the-directory-inventory-test-" + i;
                files[i] = new DesktopFileInfo(name, name, "text/plain", 9000L - i, 4_000_000_000L + i, false);
                tasks[i] = new FrameworkTaskSnapshot(null, i + 1, i, 7, 42, 5, 1, null, null,
                        "example/.Panel", "example/.Panel", "example", "example", 10012,
                        "example:viewer", new Rect(10, 20, 800, 600), true, i == 0, 7);
            }
            roundTrip(files, new DesktopFileInventory(files), DesktopFileInventory.CREATOR, inventory -> {
                require(inventory.files.length == count, "file count");
                for (int i = 0; i < count; i++) {
                    var expected = files[i];
                    var actual = inventory.files[i];
                    require(expected.relativePath.equals(actual.relativePath) && expected.name.equals(actual.name)
                            && expected.mimeType.equals(actual.mimeType) && actual.modified == expected.modified
                            && actual.size == expected.size && actual.directory == expected.directory, "file " + i);
                }
            });
            roundTrip(tasks, new FrameworkTaskInventory(tasks), FrameworkTaskInventory.CREATOR, inventory -> {
                require(inventory.tasks.length == count, "task count");
                for (int i = 0; i < count; i++) {
                    var task = inventory.tasks[i];
                    require(task.taskId == i && task.rootTaskId == i + 1 && task.displayId == 7
                            && task.focused == (i == 0) && "example:viewer".equals(task.topProcessName)
                            && tasks[i].bounds.equals(task.bounds), "task " + i);
                }
            });
        }
        String dir = "/long-component".repeat(96);
        for (int count : new int[]{0, 6, 500}) {
            var entries = new ShellFileInfo[count];
            for (int i = 0; i < count; i++) {
                String name = "file" + i;
                entries[i] = new ShellFileInfo(dir + "/" + name, name, "text/plain", "", 4, 5,
                        6, i + 10L, 10001, 10001, 0100600, false, false, true, true, false, false);
            }
            var page = new ShellFilePage(dir, "/long-component".repeat(95), entries, count, false);
            roundTrip(entries, page, ShellFilePage.CREATOR, result -> {
                require(result.entries.length == count && result.nextOffset == count
                        && !result.complete && dir.equals(result.directoryPath), "page envelope");
                for (int i = 0; i < count; i++)
                    require(entries[i].absolutePath.equals(result.entries[i].absolutePath)
                            && result.entries[i].inode == i + 10L, "page entry " + i);
            });
        }
        for (int count : new int[]{0, 6, 2048}) {
            var processes = new SystemProcessSnapshot[count];
            String name = "p".repeat(256);
            for (int i = 0; i < count; i++)
                processes[i] = new SystemProcessSnapshot(i, 10123, 9, i + 5L, i + 6L, 8000L, name, "S");
            var value = new SystemMonitorSnapshot(true, 99, 42, 8, 7, 1.25f, 123, 100, processes, "warning");
            roundTrip(processes, value, SystemMonitorSnapshot.CREATOR, result -> {
                require(result.available && result.processes.length == count && result.ticksPerSecond == 100
                        && result.loadAverage == 1.25f && "warning".equals(result.error), "monitor envelope");
                for (int i = 0; i < count; i++) {
                    var process = result.processes[i];
                    require(process.pid == i && process.startTicks == i + 5L && name.equals(process.name),
                            "process " + i);
                }
            });
        }
    }

    private static <T extends Parcelable> void roundTrip(Parcelable[] entries, T value,
            Parcelable.Creator<T> creator, Consumer<T> verify) {
        Parcel wire = Parcel.obtain();
        try {
            wire.writeTypedArray(entries, 0);
            int inlineBytes = wire.dataSize();
            boolean large = entries.length > 6;
            require(!large || inlineBytes > 1024 * 1024, "fixture must exceed a Binder buffer");
            wire.setDataSize(0);
            wire.setDataPosition(0);
            wire.writeInt(99);
            wire.writeTypedObject(value, 0);
            wire.writeInt(101);
            if (wire.hasFileDescriptors() != large || wire.dataSize() >= IBinder.getSuggestedMaxIpcSizeBytes())
                oversized++;
            System.out.println(value.getClass().getSimpleName() + " count=" + entries.length
                    + " inlineBytes=" + inlineBytes + " wireBytes=" + wire.dataSize());
            wire.setDataPosition(0);
            require(wire.readInt() == 99, "lost header");
            verify.accept(wire.readTypedObject(creator));
            require(wire.readInt() == 101 && wire.dataAvail() == 0, "lost parcel boundary");
        } finally {
            wire.recycle();
        }
    }

    private static void require(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
}
