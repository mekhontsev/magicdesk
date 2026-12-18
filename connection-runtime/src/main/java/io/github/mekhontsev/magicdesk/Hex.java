package io.github.mekhontsev.magicdesk;

import java.util.Objects;

/** Lowercase wire representation with strict ASCII decoding. */
public final class Hex {
    private static final String DIGITS = "0123456789abcdef";
    private Hex() { }

    public static String encode(byte[] bytes) {
        char[] text = new char[Math.multiplyExact(bytes.length, 2)];
        for (int i = 0; i < bytes.length; i++) {
            text[i * 2] = DIGITS.charAt((bytes[i] & 255) >>> 4);
            text[i * 2 + 1] = DIGITS.charAt(bytes[i] & 15);
        }
        return new String(text);
    }

    public static byte[] decode(String text) { return decode(text, 0, text.length()); }

    public static byte[] decode(String text, int start, int end) {
        Objects.checkFromToIndex(start, end, text.length());
        if (((end - start) & 1) != 0) throw new IllegalArgumentException("Odd hex length");
        byte[] bytes = new byte[(end - start) / 2];
        for (int i = 0; i < bytes.length; i++) {
            int offset = start + i * 2;
            bytes[i] = (byte) ((digit(text.charAt(offset)) << 4) | digit(text.charAt(offset + 1)));
        }
        return bytes;
    }

    private static int digit(char ch) {
        if (ch >= '0' && ch <= '9') return ch - '0';
        int lower = ch | 32;
        if (lower >= 'a' && lower <= 'f') return lower - 'a' + 10;
        throw new IllegalArgumentException("Invalid hex digit");
    }
}
