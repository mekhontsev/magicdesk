package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DisplayKeyboardTargetTest {
    @Test public void outputCannotReceiveSyntheticKeysAndNeverRedirectsThem() throws Exception {
        RuntimeSourceFixture.verify("""
            static class Display { int id=25; }
            static class Session { boolean visible=true, fullscreen=true; Display source=new Display(); }
            static class DisplayPresentations {
                static Session output=new Session();
                static Session forOutput(int id) { return id==23 ? output : null; }
            }
            static class ShellAccess {
                static List<Integer> calls=new ArrayList<>();
                static void sendDisplayKeys(int id,int[] keys) { calls.add(id); }
            }
            public static void verify() throws IOException {
                try { sendKeys(23, 61); throw new AssertionError("output accepted"); }
                catch (IOException e) { check(e.getMessage().contains("source display 25"), "wrong source"); }
                check(ShellAccess.calls.isEmpty(),"key injected or silently redirected");
                sendKeys(25, 61);
                DisplayPresentations.output.visible=false; sendKeys(23, 61);
                DisplayPresentations.output.visible=true; DisplayPresentations.output.fullscreen=false;
                sendKeys(23, 61);
                DisplayPresentations.output=null; sendKeys(23, 61);
                check(ShellAccess.calls.equals(List.of(25,23,23,23)),"wrong addressing");
            }
            """ + RuntimeSourceFixture.methods("DisplayOperations", "sendKeys"));
    }
}
