package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopNotificationTextTest {
    @Test public void trimmedNotificationTextNeverEndsWithAnUnpairedSurrogate() throws Exception {
        RuntimeSourceFixture.verify("static class BoundedText {" + RuntimeSourceFixture.methods("BoundedText", "prefix") + "}\n"
                + RuntimeSourceFixture.methods("DesktopNotificationMapper", "trimText") + """
                public static void verify() {
                    String emoji = "\\uD83D\\uDE00";
                    String trimmed = trimText("a".repeat(158) + emoji + emoji, 160);
                    check(trimmed.length() <= 160, "limit exceeded");
                    for (int i = 0; i < trimmed.length(); i++) {
                        char c = trimmed.charAt(i);
                        if (Character.isHighSurrogate(c)) check(i + 1 < trimmed.length() && Character.isLowSurrogate(trimmed.charAt(i + 1)), "split pair at " + i);
                    }
                    check(trimmed.endsWith("\\u2026"), "ellipsis missing");
                    check(trimText("short", 160).equals("short"), "short text changed");
                }
                """);
    }
}
