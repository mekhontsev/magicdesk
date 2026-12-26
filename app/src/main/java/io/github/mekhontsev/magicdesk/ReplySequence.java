package io.github.mekhontsev.magicdesk;

import android.view.KeyEvent;
import com.termux.terminal.KeyHandler;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Compiled once per rule. Only literal runs and a closed set of keys can reach a terminal. */
final class ReplySequence {
    sealed interface Input permits Text, Key {
        String local(boolean applicationCursor);
    }

    record Text(String value) implements Input {
        @Override public String local(boolean applicationCursor) { return value; }
    }

    enum Key implements Input {
        ENTER("Enter", KeyEvent.KEYCODE_ENTER), ESC("Escape", KeyEvent.KEYCODE_ESCAPE),
        TAB("Tab", KeyEvent.KEYCODE_TAB), UP("Up", KeyEvent.KEYCODE_DPAD_UP),
        DOWN("Down", KeyEvent.KEYCODE_DPAD_DOWN), LEFT("Left", KeyEvent.KEYCODE_DPAD_LEFT),
        RIGHT("Right", KeyEvent.KEYCODE_DPAD_RIGHT);

        final String tmux;
        private final int code;
        Key(String tmux, int code) { this.tmux = tmux; this.code = code; }
        String token() { return "{" + name().toLowerCase(Locale.ROOT) + "}"; }

        @Override public String local(boolean applicationCursor) {
            return KeyHandler.getCode(code, 0, applicationCursor, false);
        }
    }

    static final String PAUSE = "{pause}";
    // tmux send-keys -H takes one argument per UTF-8 byte. Keep a literal run in one command.
    static final int MAX_BYTES = 4096;
    private static final Pattern COMMAND = Pattern.compile("([a-z]+|ctrl\\+[a-z])(?::([1-9][0-9]{0,3}))?");
    private static final int MAX_STEPS = 2048;
    record Step(Input input, int pauses) { }
    final String source;
    final List<Step> steps;
    final int trailingPauses;

    static boolean tooLong(String source) {
        return source.length() > MAX_BYTES || source.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES;
    }

    ReplySequence(String source) {
        if (tooLong(source)) throw new IllegalArgumentException("Reply too long");
        this.source = source;
        var result = new ArrayList<Step>();
        var literal = new StringBuilder();
        int pauses = 0, totalPauses = 0;
        for (int i = 0; i < source.length();) {
            int ch = source.codePointAt(i);
            i += Character.charCount(ch);
            if ((ch == '{' || ch == '}') && i < source.length() && source.charAt(i) == ch) {
                literal.appendCodePoint(ch);
                i++;
                continue;
            }
            if (ch != '{' && ch != '\n') {
                if (ch == '}' || Character.isISOControl(ch) || Character.getType(ch) == Character.SURROGATE)
                    throw new IllegalArgumentException("Invalid reply character");
                literal.appendCodePoint(ch);
                continue;
            }
            if (literal.length() > 0) {
                result.add(new Step(new Text(literal.toString()), pauses));
                literal.setLength(0);
                pauses = 0;
            }
            int count = 1;
            Input input = Key.ENTER;
            if (ch == '{') {
                int end = source.indexOf('}', i);
                if (end < 0) throw new IllegalArgumentException("Missing }");
                var command = COMMAND.matcher(source.substring(i, end).toLowerCase(Locale.ROOT));
                if (!command.matches()) throw new IllegalArgumentException("Invalid command");
                String name = command.group(1);
                if (command.group(2) != null) count = Integer.parseInt(command.group(2));
                i = end + 1;
                if (result.size() + totalPauses + count > MAX_STEPS)
                    throw new IllegalArgumentException("Too many actions");
                if (name.equals("pause")) {
                    pauses += count;
                    totalPauses += count;
                    continue;
                }
                if (name.startsWith("ctrl+")) {
                    // The terminal control alphabet is ASCII 1..26, including Ctrl+C = ETX.
                    input = new Text(String.valueOf((char) (name.charAt(5) - 'a' + 1)));
                } else input = Key.valueOf(name.toUpperCase(Locale.ROOT));
            }
            result.add(new Step(input, pauses));
            pauses = 0;
            if (count > 1) result.addAll(Collections.nCopies(count - 1, new Step(input, 0)));
        }
        if (literal.length() > 0) {
            result.add(new Step(new Text(literal.toString()), pauses));
            pauses = 0;
        }
        if (result.isEmpty() || result.size() + totalPauses > MAX_STEPS)
            throw new IllegalArgumentException("Invalid reply length");
        steps = List.copyOf(result);
        trailingPauses = pauses;
    }
}
