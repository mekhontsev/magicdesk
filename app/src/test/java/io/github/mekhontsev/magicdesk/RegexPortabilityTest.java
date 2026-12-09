package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Test;

/**
 * Android compiles regular expressions with ICU, which rejects a literal brace that the JVM
 * accepts, such as the closing brace of {@code \{...}}: a pattern that passes local tests can
 * still fail its class initialization on a device. Every literal pattern in the main sources
 * must escape braces that are not part of a {@code {n,m}} quantifier.
 */
public final class RegexPortabilityTest {
    private static final Pattern CALL = Pattern.compile(
            "(?:Pattern\\.compile|\\.matches|\\.split|\\.replaceAll|\\.replaceFirst)\\(\\s*"
                    + "((?:\"(?:[^\"\\\\]|\\\\.)*\"\\s*\\+?\\s*)+)");
    private static final Pattern LITERAL = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern QUANTIFIER = Pattern.compile("\\{\\d+(?:,\\d*)?\\}");

    @Test
    public void literalPatternsEscapeTheirBraces() throws IOException {
        final List<String> rejected = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (final Path file : (Iterable<Path>) files.filter(
                    path -> path.toString().endsWith(".java"))::iterator) {
                final Matcher call = CALL.matcher(
                        Files.readString(file, StandardCharsets.UTF_8));
                while (call.find()) {
                    final String regex = regex(call.group(1));
                    final String problem = unescapedBrace(regex);
                    if (problem != null) rejected.add(file + ": " + problem + " in " + regex);
                }
            }
        }
        assertEquals(List.of(), rejected);
    }

    @Test
    public void findsTheBracesThatIcuRejects() {
        assertEquals("unescaped }", unescapedBrace("^\\s*bounds=\\{(\\d+)}.*$"));
        assertEquals("unescaped {", unescapedBrace("name{x"));
        assertNull(unescapedBrace("^\\s*bounds=\\{(\\d+)\\}.*$"));
        assertNull(unescapedBrace("[{}]\\d{2,4}x{3}"));
        assertNull(unescapedBrace("\\p{Cntrl}+\\P{L}\\x{1F}"));
        assertEquals("unescaped }", unescapedBrace("\\p{Cntrl}}"));
        assertEquals("unterminated \\p{", unescapedBrace("\\p{Cntrl"));
    }

    /** The regular expression that concatenated Java string literals spell. */
    private static String regex(final String literals) {
        final StringBuilder regex = new StringBuilder();
        final Matcher literal = LITERAL.matcher(literals);
        while (literal.find()) {
            final String body = literal.group(1);
            for (int index = 0; index < body.length(); index++) {
                final char c = body.charAt(index);
                if (c == '\\' && index + 1 < body.length()) {
                    final char next = body.charAt(++index);
                    regex.append(next == 'n' ? '\n' : next == 't' ? '\t' : next);
                } else {
                    regex.append(c);
                }
            }
        }
        return regex.toString();
    }

    /** A brace outside character classes, escapes and quantifiers, or null. */
    private static String unescapedBrace(final String regex) {
        for (int index = 0; index < regex.length(); index++) {
            final char c = regex.charAt(index);
            if (c == '\\') {
                index++;
                // \p{Name}, \P{Name} and \x{hex} delimit their argument with braces.
                if (index + 1 < regex.length() && "pPx".indexOf(regex.charAt(index)) >= 0
                        && regex.charAt(index + 1) == '{') {
                    final int close = regex.indexOf('}', index + 2);
                    if (close < 0) return "unterminated \\" + regex.charAt(index) + "{";
                    index = close;
                }
            } else if (c == '[') {
                index = classEnd(regex, index);
            } else if (c == '{') {
                final Matcher quantifier = QUANTIFIER.matcher(regex).region(index, regex.length());
                if (!quantifier.lookingAt()) return "unescaped {";
                index = quantifier.end() - 1;
            } else if (c == '}') {
                return "unescaped }";
            }
        }
        return null;
    }

    private static int classEnd(final String regex, final int start) {
        int index = start + 1;
        if (index < regex.length() && regex.charAt(index) == '^') index++;
        if (index < regex.length() && regex.charAt(index) == ']') index++;
        while (index < regex.length() && regex.charAt(index) != ']') {
            if (regex.charAt(index) == '\\') index++;
            index++;
        }
        return index;
    }
}
