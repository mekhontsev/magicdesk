package com.termux.terminal;

import java.util.Locale;

/** OSC color parameters: indexed palette and dynamic colors have separate reset domains. */
final class TerminalPaletteControl {
    private TerminalPaletteControl() {}

    static void apply(int command, String params, String terminator, TerminalColors colors, TerminalOutput out) {
        boolean changed = false;
        int paletteSize = TextStyle.COLOR_INDEX_FOREGROUND;
        if (command >= 110) {
            changed = colors.reset(paletteSize + command - 110);
        } else if (command == 104 && params.isEmpty()) {
            for (int index = 0; index < paletteSize; index++) changed |= colors.reset(index);
        } else {
            int dynamic = command;
            int length = params.length();
            for (int start = 0; start < length;) {
                int end = fieldEnd(params, start);
                int index;
                if (command == 4 || command == 104) {
                    index = paletteIndex(params, start, end);
                    if (command == 104) {
                        if (index >= 0) changed |= colors.reset(index);
                        start = end + 1;
                        continue;
                    }
                    if (end == length) break; // No specification for the trailing index.
                    start = end + 1;
                    end = fieldEnd(params, start);
                } else {
                    if (dynamic > 12) break;
                    index = paletteSize + dynamic++ - 10;
                }
                if (index >= 0 && start < end) {
                    if (end == start + 1 && params.charAt(start) == '?') {
                        int rgb = colors.mCurrentColors[index];
                        String selector = command == 4 ? "4;" + index : Integer.toString(dynamic - 1);
                        out.write(String.format(Locale.ROOT, "\033]%s;rgb:%04x/%04x/%04x%s", selector,
                                ((rgb >> 16) & 255) * 257, ((rgb >> 8) & 255) * 257, (rgb & 255) * 257, terminator));
                    } else {
                        changed |= colors.tryParseColor(index, params.substring(start, end));
                    }
                }
                start = end + 1;
            }
        }
        if (changed) out.onColorsChanged();
    }

    private static int fieldEnd(String text, int start) {
        int end = text.indexOf(';', start);
        return end < 0 ? text.length() : end;
    }

    private static int paletteIndex(String text, int start, int end) {
        if (start == end) return -1;
        int value = 0;
        for (int i = start; i < end; i++) {
            int digit = text.charAt(i) - '0';
            if (digit < 0 || digit > 9) return -1;
            value = value * 10 + digit;
            if (value >= TextStyle.COLOR_INDEX_FOREGROUND) return -1;
        }
        return value;
    }
}
