package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.regex.Pattern;

/** Fixed-size admission records shared with native/android-window/launch.c. */
record AndroidWindowProtocol(String packageName, byte[] activation, boolean catalog, boolean fullscreen) {
    private static final int SECRET = 64, ACTIVATION = 256, PACKAGE = 224, TITLE = 256;
    private static final Pattern NAME = Pattern.compile("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)*");
    static final int REQUEST = SECRET + ACTIVATION + PACKAGE + 8;
    static final int RESPONSE = TITLE + PACKAGE;

    static boolean validPackage(String name) {
        return name.length() < PACKAGE && NAME.matcher(name).matches();
    }

    static AndroidWindowProtocol parse(ByteBuffer request, byte[] secret) throws IOException {
        var bytes = request.array();
        if (!MessageDigest.isEqual(Arrays.copyOf(bytes, SECRET), secret)) throw new IOException("Invalid window token");
        Arrays.fill(bytes, 0, SECRET, (byte)0);
        int start = SECRET + ACTIVATION, end = start;
        while (end < start + PACKAGE && bytes[end] != 0) end++;
        var name = new String(bytes, start, end - start, StandardCharsets.US_ASCII);
        request.order(ByteOrder.LITTLE_ENDIAN);
        int menu = request.getInt(start + PACKAGE), full = request.getInt(start + PACKAGE + 4);
        if ((!name.isEmpty() && !validPackage(name)) || (full & ~1) != 0 || (menu & ~1) != 0
                || menu == 1 && (full != 0 || !name.isEmpty())) throw new IOException("Invalid window request");
        return new AndroidWindowProtocol(name, Arrays.copyOfRange(bytes, SECRET, start), menu == 1, full == 1);
    }

    static ByteBuffer response(String label, String name) {
        var result = ByteBuffer.allocate(RESPONSE);
        var title = label.replace('\0', ' ').replace('\r', ' ').replace('\n', ' ').strip();
        var text = (title.isEmpty() ? name : title).getBytes(StandardCharsets.UTF_8);
        int size = Math.min(TITLE - 1, text.length);
        while (size < text.length && (text[size] & 0xc0) == 0x80) size--;
        result.put(text, 0, size);
        result.position(TITLE);
        result.put(name.getBytes(StandardCharsets.US_ASCII));
        result.clear();
        return result;
    }

    ByteBuffer activate() {
        var result = ByteBuffer.allocate(16 + ACTIVATION).order(ByteOrder.LITTLE_ENDIAN);
        result.putInt(3).putInt(fullscreen ? 1 : 0);
        result.position(16);
        result.put(activation);
        result.flip();
        return result;
    }
}
