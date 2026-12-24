package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/** Exercises the real View/IME methods without requiring a running Android IME. */
public final class TerminalInputConnectionOwnershipTest {
    @Test public void switchingSessionsRejectsOldImeWithoutWritingToEitherSession() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() {
                    ConsoleTerminalView view = new ConsoleTerminalView();
                    ConsoleTerminalSession a = new ConsoleTerminalSession(), b = new ConsoleTerminalSession();
                    view.attach(a, null);
                    var old = view.onCreateInputConnection(new EditorInfo());
                    view.attach(b, null);
                    check(!old.commitText("stale", 1), "old connection accepted input after switch");
                    check(!old.sendKeyEvent(new KeyEvent()), "old connection dispatched key to new session");
                    var current = view.onCreateInputConnection(new EditorInfo());
                    check(current.commitText("new", 1), "new connection rejected input");
                    check(a.output.toString().isEmpty() && b.output.toString().equals("new"), "input crossed sessions");
                }
                """);
    }
    @Test public void anotherConnectionDoesNotRevokeTheConnectionStillUsedByTheIme() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() {
                    ConsoleTerminalView view = new ConsoleTerminalView();
                    ConsoleTerminalSession session = new ConsoleTerminalSession();
                    view.attach(session, null);
                    var ime = view.onCreateInputConnection(new EditorInfo());
                    var other = view.onCreateInputConnection(new EditorInfo());
                    for (int i=0; i<12; i++) {
                        check(ime.commitText("q", 1), "live IME commit rejected after another connection was created");
                    }
                    check(ime.sendKeyEvent(new KeyEvent()), "live IME key rejected");
                    other.closeConnection();
                    check(ime.commitText("a", 1), "closing another connection revoked the live IME");
                    check(!other.commitText("closed", 1), "closed connection accepted input");
                    check(session.output.toString().equals("qqqqqqqqqqqqa"), "IME text was lost");
                    check(view.dispatchedKeys == 1, "IME key was lost or duplicated");
                }
                """);
    }

    @Test public void detachedViewRejectsEveryLateImeWrite() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() {
                    ConsoleTerminalView view = new ConsoleTerminalView();
                    ConsoleTerminalSession session = new ConsoleTerminalSession();
                    view.attach(session, null);
                    var ime = view.onCreateInputConnection(new EditorInfo());
                    check(ime.setComposingText("abc", 1), "active composing input failed");
                    view.attach(null, null);
                    check(!view.onCheckIsTextEditor(), "detached view remains an editor");
                    check(view.onCreateInputConnection(new EditorInfo()) == null, "detached view created IME connection");
                    check(!ime.commitText("late", 1), "late commit accepted");
                    check(!ime.setComposingText("late", 1), "late composition accepted");
                    check(!ime.finishComposingText(), "late composition completion accepted");
                    check(!ime.deleteSurroundingText(2, 2), "late deletion accepted");
                    check(!ime.deleteSurroundingTextInCodePoints(1, 0), "late codepoint deletion accepted");
                    check(!ime.performEditorAction(0), "late editor action accepted");
                    check(!ime.sendKeyEvent(new KeyEvent()), "late key accepted");
                    check(session.output.toString().equals("abc"), "detached IME wrote to session");
                    check(view.dispatchedKeys == 0, "detached IME dispatched key to Activity");
                }
                """);
    }

    @Test public void closingAndReattachmentNeverReviveAnOldConnection() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() {
                    ConsoleTerminalView view = new ConsoleTerminalView();
                    ConsoleTerminalSession session = new ConsoleTerminalSession();
                    view.attach(session, null);
                    var first = view.onCreateInputConnection(new EditorInfo());
                    var second = view.onCreateInputConnection(new EditorInfo());
                    first.closeConnection();
                    check(!first.commitText("stale", 1), "closed connection accepted input");
                    check(second.commitText("a", 1), "old close invalidated new connection");
                    view.attach(null, null);
                    view.attach(session, null);
                    var third = view.onCreateInputConnection(new EditorInfo());
                    check(!second.commitText("stale", 1), "reattachment revived old connection");
                    check(third.setComposingText("x", 1), "new composition failed");
                    check(third.commitText("y", 1), "new commit failed");
                    check(session.output.toString().equals("ax" + (char)127 + "y"), "composition semantics changed");
                    third.closeConnection();
                    check(!third.performEditorAction(0), "closed connection wrote to PTY");
                }
                """);
    }

    @Test public void replacingCompositionIsOnePtyWritePerEdit() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() {
                    var view=new ConsoleTerminalView();
                    var pty=new ConsoleTerminalSession();
                    view.attach(pty,null);
                    var ime=view.onCreateInputConnection(new EditorInfo());
                    String word="a"+Character.toString(0x1f680)+"b";
                    check(ime.setComposingText(word,1) && ime.commitText("x",1),"replacement rejected");
                    check(pty.output.toString().equals(word+Character.toString(127).repeat(3)+"x"),"incorrect UTF-8 or erase count");
                    check(pty.writes==2,"two IME edits issued "+pty.writes+" PTY writes");
                }
                """);
    }

    @Test public void composingUpdatesOnlySendChangedCodePointsAndNeverReplayOverCompletion() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() {
                    var view=new ConsoleTerminalView();
                    var pty=new ConsoleTerminalSession();
                    view.attach(pty,null);
                    var info=new EditorInfo();
                    var ime=view.onCreateInputConnection(info);
                    int literal=InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
                    check((info.inputType & literal)==literal,"terminal requested predictive typing");
                    check(ime.commitText("ls /home/",1),"prefix");
                    check(ime.setComposingText("A",1) && ime.setComposingText("Ap",1)
                            && ime.setComposingText("App",1),"composing path");
                    check(pty.output.toString().equals("ls /home/App"),"replayed unchanged letters");
                    pty.write("\\t");
                    check(ime.setComposingText("App",1) && ime.commitText("App",1),"confirm after Tab");
                    check(pty.output.toString().equals("ls /home/App\\t") && pty.writes==5,"overwrote completion");
                    String face=Character.toString(0x1f600), other=Character.toString(0x1f601);
                    check(ime.setComposingText("x"+face,1) && ime.setComposingText("x"+other,1)
                            && ime.commitText("x"+other+"y",1),"emoji edit");
                    check(pty.output.toString().endsWith("x"+face+Character.toString(127)+other+"y"),
                            "split surrogate or erased common text");
                }
                """);
    }

    @Test public void continuedCompositionOnlyOwnsTextAfterTheLastIndependentInput() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() {
                    var view=new ConsoleTerminalView();
                    var pty=new ConsoleTerminalSession();
                    view.attach(pty,null);
                    var ime=view.onCreateInputConnection(new EditorInfo());
                    var other=view.onCreateInputConnection(new EditorInfo());
                    String del=Character.toString(127);
                    check(ime.setComposingText("App",1),"preedit");
                    pty.write("\\t");
                    check(ime.setComposingText("App",1) && ime.setComposingText("Apps",1),"continue after Tab");
                    check(pty.output.toString().equals("App\\ts"),"replayed prefix: "+pty.output);
                    String face=Character.toString(0x1f600);
                    check(ime.setComposingText("App"+face,1) && ime.setComposingText("Ap",1),"shrink");
                    check(pty.output.toString().equals("App\\ts"+del+face+del),"erased completion: "+pty.output);
                    check(ime.setComposingText("Apt",1) && other.commitText("!",1),"other writer");
                    check(ime.setComposingText("Aptly",1) && ime.commitText("other",1),"independent replacement");
                    check(pty.output.toString().endsWith("t!ly"+del+del+"other"),"lost edit boundary: "+pty.output);
                    check(ime.setComposingText("cat",1) && ime.performEditorAction(0),"enter");
                    check(ime.setComposingText("cats",1) && ime.commitText("cats ",1),"late edit");
                    check(pty.output.toString().endsWith("cat\\rs "),"rewrote submitted text");
                    check(ime.setComposingText("abc",1) && ime.commitText("z",1),"fresh word");
                    check(pty.output.toString().endsWith("abc"+del.repeat(3)+"z"),"boundary leaked into next word");
                }
                """);
    }

    @Test public void compositionCannotEraseAcrossAnotherInputOrSubmit() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() {
                    var view=new ConsoleTerminalView();
                    var pty=new ConsoleTerminalSession();
                    view.attach(pty,null);
                    var ime=view.onCreateInputConnection(new EditorInfo());
                    var second=view.onCreateInputConnection(new EditorInfo());
                    check(ime.setComposingText("App",1) && second.commitText("!",1),"second input");
                    check(ime.commitText(" ",1),"late separator");
                    check(pty.output.toString().equals("App! "),"deleted another writer's input");
                    check(ime.setComposingText("cat",1) && ime.performEditorAction(0)
                            && ime.commitText("cat",1),"late confirmation");
                    check(pty.output.toString().equals("App! cat\\r"),"edited the next line");
                    check(ime.setComposingText("old",1),"preedit");
                    pty.write("\\t");
                    check(ime.setComposingText("next",1) && ime.commitText("new",1),"resumed editing");
                    check(pty.output.toString().endsWith("old\\tnext"+Character.toString(127).repeat(2)+"w"),
                            "incorrect ownership after interruption");
                    check(ime.setComposingText("App",1),"next path");
                    pty.write("\\t");
                    check(ime.setComposingText("App",1) && ime.commitText(" ",1),"late repeated preedit");
                    check(pty.output.toString().endsWith("App\\t "),"preedit reclaimed text after Tab");
                }
                """);
    }

    @Test public void windowDetachRevokesImeWithoutClosingRetainedPty() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() {
                    var view=new ConsoleTerminalView();
                    var session=new ConsoleTerminalSession();
                    view.attach(session,null);
                    var old=view.onCreateInputConnection(new EditorInfo());
                    view.onDetachedFromWindow();
                    check(!view.onCheckIsTextEditor() && !old.commitText("late",1),"detached window accepted input");
                    view.onAttachedToWindow();
                    var next=view.onCreateInputConnection(new EditorInfo());
                    check(next!=null && next.commitText("a",1) && !old.commitText("stale",1)
                            && session.output.toString().equals("a"),"reattached window did not retain only its PTY");
                }
                """);
    }

    @Test public void bothAndroidDeletionFormsReachPtyWithoutPartialEdits() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() {
                    var view=new ConsoleTerminalView();
                    var pty=new ConsoleTerminalSession();
                    view.attach(pty,null);
                    var ime=view.onCreateInputConnection(new EditorInfo());
                    String del=Character.toString(127);
                    check(ime.deleteSurroundingTextInCodePoints(2,1),"codepoint delete refused");
                    check(pty.output.toString().equals(del.repeat(2)+"delete"),"codepoint delete lost");
                    check(ime.deleteSurroundingText(3,2),"unit delete refused");
                    check(pty.output.toString().equals(del.repeat(2)+"delete"+del.repeat(3)+"deletedelete"),"wrong key order");
                    check(pty.writes==2,"delete split over multiple writes");
                    check(ime.setComposingText("ab",1),"setup");
                    check(ime.deleteSurroundingText(0,0),"empty deletion");
                    check(!ime.deleteSurroundingText(-1,1),"negative deletion");
                    check(!ime.deleteSurroundingText(1,Integer.MAX_VALUE),"oversize deletion");
                    check(ime.commitText("z",1) && pty.output.toString().endsWith("ab"+del.repeat(2)+"z")
                            && pty.writes==4,"empty or refused edit changed composition or wrote bytes");
                }
                """);
    }

    @Test public void retainedCapsuleServiceCannotDeliverInputFromItsPreviousPty() throws Exception {
        var guest=java.nio.file.Path.of("../guest-template/src/main/java/io/github/mekhontsev/magicdesk/guestapp")
                .toAbsolutePath().normalize();
        RuntimeSourceFixture.verify(fixture() + """
                static class EnvironmentService extends ConsoleTerminalSession {
                    Object terminal;
                    boolean closed;
                    static class Operation { boolean cancelled; boolean isClosed() { return cancelled; } }
                    Operation operation=new Operation();
                """ + RuntimeSourceFixture.methods(guest.resolve("EnvironmentService.java").toString(),"inputIdentity") + """
                }
                static class CapsuleView extends View {
                    final ConsoleTerminalInputConnection.Attachment input=new ConsoleTerminalInputConnection.Attachment();
                    final TerminalViewport viewport=new TerminalViewport();
                    void invalidate() {}
                """ + RuntimeSourceFixture.methods(guest.resolve("EnvironmentTerminalView.java").toString(),
                        "onCheckIsTextEditor","onCreateInputConnection") + """
                }
                public static void verify() {
                    var view=new CapsuleView();
                    var service=new EnvironmentService();
                    check(!view.input.bind(service) && view.onCreateInputConnection(new EditorInfo())==null,"editor without PTY");
                    service.terminal=new Object();
                    check(view.input.bind(service),"first PTY did not bind");
                    var old=view.onCreateInputConnection(new EditorInfo());
                    check(!view.input.bind(service) && old.commitText("a",1),"refresh revoked live input");
                    service.operation.cancelled=true;
                    check(!old.sendKeyEvent(new KeyEvent()) && !view.onCheckIsTextEditor(),"input after cancellation");
                    service.operation=new EnvironmentService.Operation();
                    service.terminal=new Object();
                    check(!old.commitText("late",1),"late input before view notified");
                    check(view.input.bind(service) && view.onCheckIsTextEditor(),"replacement not editable");
                    var current=view.onCreateInputConnection(new EditorInfo());
                    check(!old.commitText("late",1) && current.commitText("b",1),"replacement leaked input");
                    view.input.bind(null); view.input.bind(service);
                    check(!current.commitText("stale",1) && service.output.toString().equals("ab"),"reattachment revived input");
                }
                """);
    }

    private static String fixture() throws Exception {
        var emulator = java.nio.file.Path.of("../terminal-emulator/src/main/java/com/termux/terminal/TerminalEmulator.java")
                .toAbsolutePath().normalize();
        return """
                interface Actions {}
                static class KeyEvent { static final int KEYCODE_FORWARD_DEL=112; }
                static class KeyHandler {
                    static String getCode(int key,int meta,boolean cursor,boolean keypad) { return "delete"; }
                }
                static class InputType {
                    static final int TYPE_CLASS_TEXT=1, TYPE_TEXT_FLAG_MULTI_LINE=2, TYPE_TEXT_FLAG_NO_SUGGESTIONS=4;
                    static final int TYPE_TEXT_VARIATION_VISIBLE_PASSWORD=8;
                }
                static class EditorInfo {
                    static final int IME_FLAG_NO_EXTRACT_UI=1, IME_ACTION_NONE=0;
                    int inputType, imeOptions;
                }
                interface InputConnection {
                    boolean commitText(CharSequence text,int cursor);
                    boolean setComposingText(CharSequence text,int cursor);
                    boolean finishComposingText();
                    boolean deleteSurroundingText(int before,int after);
                    default boolean deleteSurroundingTextInCodePoints(int before,int after) { return true; }
                    boolean performEditorAction(int code);
                    boolean sendKeyEvent(KeyEvent event);
                    void closeConnection();
                }
                static class View {
                    boolean dispatchKeyEvent(KeyEvent e) { return false; }
                    protected void onDetachedFromWindow() {} protected void onAttachedToWindow() {}
                }
                static abstract class BaseInputConnection implements InputConnection {
                    BaseInputConnection(View view,boolean fullEditor) {} public void closeConnection() {}
                }
                static class Emulator {
                    final ConsoleTerminalSession mSession;
                    private long mInputSequence;
                    Emulator(ConsoleTerminalSession session) { mSession=session; }
                """ + RuntimeSourceFixture.methods(emulator.toString(),"sendInput","inputSequence")
                        .replace("StandardCharsets.", "java.nio.charset.StandardCharsets.") + """
                    void setScrollListener(Object listener) {} void removeScrollListener(Object listener) {}
                    boolean isCursorKeysApplicationMode() { return false; }
                    boolean isKeypadApplicationMode() { return false; }
                }
                static class ConsoleTerminalSession implements ConsoleTerminalInputConnection.Session {
                    final Emulator emulator=new Emulator(this);
                    StringBuilder output=new StringBuilder();
                    int writes;
                    public void write(byte[] s,int offset,int count) {
                        if (++writes>64) throw new AssertionError("unbounded writes");
                        output.append(new String(s,offset,count,java.nio.charset.StandardCharsets.UTF_8));
                    }
                    public Emulator emulator() { return emulator; }
                }
                static class ConsoleTerminalView extends View {
                    void resetAttachmentInput() {}
                    void restartSessionInput() {}
                    void refreshAppearance() {}
                    Object mAppearanceListener;
                    static class AppearanceStore { static void listen(Object o) {} static void unlisten(Object o) {} }
                    static class Handles { void hide() {} } Handles mSelectionHandles;
                    final Resettable mRegionScroll=new Resettable(); Object mScrollListener;
                    static class Resettable { void reset() {} }
                    boolean isAttachedToWindow() { return true; }
                    ConsoleTerminalSession mSession;
                    Actions mActions;
                    final ConsoleTerminalInputConnection.Attachment mInputAttachment=new ConsoleTerminalInputConnection.Attachment();
                    final TerminalViewport mViewport=new TerminalViewport();
                    int dispatchedKeys;
                    void resizeTerminal() {} void invalidate() {} void scrollToBottom() {}
                    void stopFling() {} void clearSelection() {}
                    boolean dispatchKeyEvent(KeyEvent event) { dispatchedKeys++; return true; }
                """ + RuntimeSourceFixture.methods("ConsoleTerminalView",
                        "attach", "onCheckIsTextEditor", "onCreateInputConnection",
                        "onAttachedToWindow", "onDetachedFromWindow") + "}"
                + "static class PtyControlProtocol { static final int MAX_DATA_BYTES="
                + PtyControlProtocol.MAX_DATA_BYTES + "; }"
                + "static " + RuntimeSourceFixture.nestedClass("TerminalViewport", "TerminalViewport")
                + "static " + RuntimeSourceFixture.nestedClass("ConsoleTerminalInputConnection", "ConsoleTerminalInputConnection")
                        .replace("com.termux.terminal.TerminalEmulator", "Emulator")
                        .replace("StandardCharsets.", "java.nio.charset.StandardCharsets.");
    }
}
