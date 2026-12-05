package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class HostedEditorDeleteTest {
    @Test public void keyFallbackEitherSendsTheWholeEditOrNothing() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("HostedTextInputConnection", "deleteWithKeys") + """
            static class KeyEvent { static final int KEYCODE_DEL = 1, KEYCODE_FORWARD_DEL = 2; }
            final List<Integer> keys = new ArrayList<>();
            void press(int key) { keys.add(key); }
            public static void verify() {
                var ime = new Fixture();
                check(!ime.deleteWithKeys(1, Integer.MAX_VALUE) && !ime.deleteWithKeys(1025, 1)
                        && ime.keys.isEmpty(), "oversized edit changed guest text");
                check(ime.deleteWithKeys(2,1) && ime.keys.equals(List.of(1,1,2)), "wrong deletion");
                ime.keys.clear();
                check(ime.deleteWithKeys(0,1024) && ime.keys.size() == 1024, "exact bound refused");
            }
            """);
    }
}
