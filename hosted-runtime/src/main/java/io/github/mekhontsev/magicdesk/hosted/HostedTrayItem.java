package io.github.mekhontsev.magicdesk.hosted;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * A tray icon (StatusNotifierItem) of a Linux application session, as its settings helper
 * reports it, validated again at each process boundary. {@code id} identifies it within its
 * helper; {@code itemId} is the application's own stable name for it. The icon is ARGB pixels
 * of at most {@link #PIXMAP_EDGE} square, a PNG file, or absent
 * (see native/linux-settings/tray.h).
 */
public record HostedTrayItem(int id, int status, int flags, String itemId, String title, String tooltip,
        int iconFormat, int iconWidth, int iconHeight, byte[] icon) {
    public static final int PASSIVE = 0, ACTIVE = 1, ATTENTION = 2;
    public static final int ITEM_IS_MENU = 1, HAS_MENU = 2;
    public static final int ICON_NONE = 0, ICON_ARGB = 1, ICON_PNG = 2;
    /** Host actions. */
    public static final int ACTIVATE = 1, SECONDARY = 2, CONTEXT = 3, SCROLL_UP = 4, SCROLL_DOWN = 5;
    /** The helper's limits, in UTF-8 bytes. */
    public static final int ID_BYTES = 128, TEXT_BYTES = 256, TOOLTIP_BYTES = 1024;
    public static final int PIXMAP_EDGE = 64, PNG_BYTES = 49152;
    public static final int FRAME_BYTES = 65535;
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};

    public HostedTrayItem {
        if (id == 0 || status < PASSIVE || status > ATTENTION || (flags & ~(ITEM_IS_MENU | HAS_MENU)) != 0
                || icon == null) throw new IllegalArgumentException("Invalid Linux tray item");
        text(itemId, ID_BYTES);
        text(title, TEXT_BYTES);
        text(tooltip, TOOLTIP_BYTES);
        switch (iconFormat) {
            case ICON_NONE -> {
                if (iconWidth != 0 || iconHeight != 0 || icon.length != 0)
                    throw new IllegalArgumentException("Invalid Linux tray icon");
            }
            case ICON_ARGB -> {
                if (iconWidth < 1 || iconHeight < 1 || iconWidth > PIXMAP_EDGE || iconHeight > PIXMAP_EDGE
                        || icon.length != iconWidth * iconHeight * 4)
                    throw new IllegalArgumentException("Invalid Linux tray pixmap");
            }
            case ICON_PNG -> {
                if (iconWidth != 0 || iconHeight != 0 || icon.length < PNG_SIGNATURE.length || icon.length > PNG_BYTES
                        || !Arrays.equals(icon, 0, PNG_SIGNATURE.length, PNG_SIGNATURE, 0, PNG_SIGNATURE.length))
                    throw new IllegalArgumentException("Invalid Linux tray PNG icon");
            }
            default -> throw new IllegalArgumentException("Unknown Linux tray icon format");
        }
        icon = icon.clone();
    }

    public boolean has(int flag) { return (flags & flag) != 0; }

    @Override public byte[] icon() { return icon.clone(); }

    /** ARGB pixels as Android colors, for {@link #ICON_ARGB}. */
    public int[] colors() {
        if (iconFormat != ICON_ARGB) throw new IllegalStateException("Not a pixmap");
        int[] colors = new int[iconWidth * iconHeight];
        for (int index = 0; index < colors.length; index++) {
            int at = index * 4;
            colors[index] = (icon[at] & 0xff) << 24 | (icon[at + 1] & 0xff) << 16 | (icon[at + 2] & 0xff) << 8
                    | icon[at + 3] & 0xff;
        }
        return colors;
    }

    /** The label an icon is listed by: its title, else its application's name for it. */
    public String label() { return title.isEmpty() ? itemId : title; }

    public static boolean validAction(int action) { return action >= ACTIVATE && action <= SCROLL_DOWN; }

    @Override public boolean equals(Object other) {
        return other instanceof HostedTrayItem item && id == item.id && status == item.status && flags == item.flags
                && itemId.equals(item.itemId) && title.equals(item.title) && tooltip.equals(item.tooltip)
                && iconFormat == item.iconFormat && iconWidth == item.iconWidth && iconHeight == item.iconHeight
                && Arrays.equals(icon, item.icon);
    }

    @Override public int hashCode() {
        return 31 * java.util.Objects.hash(id, status, flags, itemId, title, tooltip, iconFormat, iconWidth, iconHeight)
                + Arrays.hashCode(icon);
    }

    @Override public String toString() {
        return "HostedTrayItem[id=" + id + ", itemId=" + itemId + ", status=" + status + ", icon=" + iconFormat + "]";
    }

    /** The helper's frame payload, as Binder carries it. */
    public byte[] encode() {
        ByteArrayOutputStream output = new ByteArrayOutputStream(64 + icon.length);
        ByteBuffer header = ByteBuffer.allocate(6).putInt(id).put((byte) status).put((byte) flags);
        output.writeBytes(header.array());
        write(output, itemId, 1);
        write(output, title, 2);
        write(output, tooltip, 2);
        output.write(iconFormat);
        byte[] payload = iconFormat == ICON_ARGB
                ? ByteBuffer.allocate(4 + icon.length).putShort((short) iconWidth).putShort((short) iconHeight)
                        .put(icon).array()
                : icon;
        output.write(payload.length >> 8);
        output.write(payload.length);
        output.writeBytes(payload);
        return output.toByteArray();
    }

    public static HostedTrayItem decode(byte[] payload) throws IOException {
        if (payload == null || payload.length > FRAME_BYTES) throw new IOException("Invalid Linux tray item length");
        try {
            ByteBuffer input = ByteBuffer.wrap(payload);
            int id = input.getInt(), status = input.get() & 0xff, flags = input.get() & 0xff;
            String itemId = text(input, 1), title = text(input, 2), tooltip = text(input, 2);
            int format = input.get() & 0xff, length = input.getShort() & 0xffff;
            if (length > input.remaining()) throw new IOException("Truncated Linux tray icon");
            int width = 0, height = 0;
            byte[] icon;
            if (format == ICON_ARGB) {
                if (length < 4) throw new IOException("Truncated Linux tray pixmap");
                width = input.getShort() & 0xffff;
                height = input.getShort() & 0xffff;
                icon = new byte[length - 4];
            } else icon = new byte[length];
            input.get(icon);
            if (input.hasRemaining()) throw new IOException("Trailing Linux tray item data");
            return new HostedTrayItem(id, status, flags, itemId, title, tooltip, format, width, height, icon);
        } catch (BufferUnderflowException | IllegalArgumentException error) {
            throw new IOException("Malformed Linux tray item", error);
        }
    }

    static String text(ByteBuffer input, int width) throws IOException {
        int length = width == 2 ? input.getShort() & 0xffff : input.get() & 0xff;
        if (length > input.remaining()) throw new BufferUnderflowException();
        ByteBuffer bytes = input.slice(input.position(), length);
        input.position(input.position() + length);
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(bytes).toString();
        } catch (CharacterCodingException error) {
            throw new IOException("Linux tray text is not UTF-8", error);
        }
    }

    static void write(ByteArrayOutputStream output, String value, int width) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (width == 2) output.write(bytes.length >> 8);
        output.write(bytes.length);
        output.writeBytes(bytes);
    }

    static void text(String value, int limit) {
        if (value == null || value.indexOf('\0') >= 0 || value.getBytes(StandardCharsets.UTF_8).length > limit)
            throw new IllegalArgumentException("Invalid Linux tray text");
    }
}
