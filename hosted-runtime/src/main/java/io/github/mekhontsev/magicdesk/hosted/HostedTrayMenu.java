package io.github.mekhontsev.magicdesk.hosted;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * The menu (com.canonical.dbusmenu) of tray item {@code item}, flattened in display order: each
 * entry's {@code depth} nests it under the nearest earlier {@link #SUBMENU} entry one level up.
 * Validated again at each process boundary (see native/linux-settings/tray.c).
 */
public record HostedTrayMenu(int item, List<Entry> entries) {
    public static final int ENABLED = 1, SEPARATOR = 2, CHECK = 4, RADIO = 8, CHECKED = 16, SUBMENU = 32;
    /** The helper's limits. */
    public static final int ENTRIES = 96, DEPTH = 3, LABEL_BYTES = 128, FRAME_BYTES = 16384;
    private static final int FLAGS = ENABLED | SEPARATOR | CHECK | RADIO | CHECKED | SUBMENU;

    public record Entry(int id, int depth, int flags, String label) {
        public Entry {
            if (depth < 0 || depth >= DEPTH || (flags & ~FLAGS) != 0
                    || ((flags & SEPARATOR) != 0 && flags != SEPARATOR))
                throw new IllegalArgumentException("Invalid Linux tray menu entry");
            HostedWireText.require(label, LABEL_BYTES, true);
        }

        public boolean has(int flag) { return (flags & flag) != 0; }
    }

    public HostedTrayMenu {
        if (item == 0 || entries == null || entries.size() > ENTRIES)
            throw new IllegalArgumentException("Invalid Linux tray menu");
        int depth = 0;
        boolean submenu = false;
        for (Entry entry : entries) {
            // A nested entry follows its submenu entry or a sibling nested under it.
            if (entry.depth() > depth + (submenu ? 1 : 0))
                throw new IllegalArgumentException("Linux tray menu entry has no parent");
            depth = entry.depth();
            submenu = entry.has(SUBMENU);
        }
        entries = List.copyOf(entries);
    }

    public byte[] encode() {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ByteBuffer header = ByteBuffer.allocate(6);
        output.write(header.putInt(item).putShort((short) entries.size()).array(), 0, header.capacity());
        for (Entry entry : entries) {
            header.clear();
            header.putInt(entry.id()).put((byte) entry.depth()).put((byte) entry.flags());
            output.write(header.array(), 0, header.capacity());
            HostedWireText.write(output, entry.label(), 1);
        }
        return output.toByteArray();
    }

    public static HostedTrayMenu decode(byte[] payload) throws IOException {
        if (payload == null || payload.length > FRAME_BYTES) throw new IOException("Invalid Linux tray menu length");
        try {
            ByteBuffer input = ByteBuffer.wrap(payload);
            int item = input.getInt(), count = input.getShort() & 0xffff;
            if (count > ENTRIES) throw new IOException("Too many Linux tray menu entries");
            List<Entry> entries = new ArrayList<>(count);
            for (int index = 0; index < count; index++) {
                int id = input.getInt(), depth = input.get() & 0xff, flags = input.get() & 0xff;
                entries.add(new Entry(id, depth, flags, HostedWireText.read(input, 1)));
            }
            if (input.hasRemaining()) throw new IOException("Trailing Linux tray menu data");
            return new HostedTrayMenu(item, entries);
        } catch (BufferUnderflowException | IllegalArgumentException error) {
            throw new IOException("Malformed Linux tray menu", error);
        }
    }
}
