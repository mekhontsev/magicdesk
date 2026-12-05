package io.github.mekhontsev.magicdesk;

/** Newest UTF-16 text only. The stream handoff serializes append, drain and clear. */
final class AppLogBuffer {
    private final int limit;
    private final StringBuilder data = new StringBuilder();
    private int start;

    AppLogBuffer(int limit) {
        if (limit <= 0) throw new IllegalArgumentException("log text limit must be positive");
        this.limit = limit;
    }

    void append(char[] chunk, int count) {
        java.util.Objects.checkFromIndexSize(0, count, chunk.length);
        if (count >= limit) {
            int offset = count - limit;
            if (Character.isLowSurrogate(chunk[offset]) && (offset > 0
                    ? Character.isHighSurrogate(chunk[offset - 1])
                    : size() > 0 && Character.isHighSurrogate(data.charAt(data.length() - 1)))) offset++;
            clear();
            data.append(chunk, offset, count - offset);
            return;
        }
        // Advance a cursor on overflow. Move retained text only once per bufferful.
        if ((long) data.length() + count > 2L * limit) {
            data.delete(0, start);
            start = 0;
        }
        data.append(chunk, 0, count);
        if (size() > limit) start = safeStart(data, data.length() - limit);
    }

    int size() { return data.length() - start; }

    String drain() {
        String text = data.substring(start);
        clear();
        return text;
    }

    void clear() {
        data.setLength(0);
        start = 0;
    }

    static int displayCut(CharSequence text, int limit) {
        int excess = text.length() - limit;
        if (excess <= 0 || text.charAt(excess - 1) == '\n') return Math.max(0, excess);
        for (int i = excess; i < text.length() - 1; i++) {
            if (text.charAt(i) == '\n') return i + 1;
        }
        // A long last line is still useful, even when it alone exceeds the limit.
        return safeStart(text, excess);
    }

    private static int safeStart(CharSequence text, int offset) {
        return Character.isHighSurrogate(text.charAt(offset - 1))
                && Character.isLowSurrogate(text.charAt(offset)) ? offset + 1 : offset;
    }
}
