package io.github.mekhontsev.magicdesk;

import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import com.termux.terminal.KeyHandler;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Android owns connection lifetime; the window attachment rejects late callbacks. */
public final class ConsoleTerminalInputConnection extends BaseInputConnection {
    public interface Session {
        com.termux.terminal.TerminalEmulator emulator();
        default void write(byte[] data) { emulator().sendInput(data); }
        default void write(String text) { emulator().sendInput(text); }
        /** Changes when the PTY changes; null when no process accepts input. */
        default Object inputIdentity() { return this; }
    }

    /** Main-thread binding shared by the console and standalone Linux terminal views. */
    public static final class Attachment {
        private Session session;
        private Object identity;
        private long generation;

        public boolean bind(Session next) {
            Object token = next == null ? null : next.inputIdentity();
            if (token == null) next = null;
            if (next == session && token == identity) return false;
            session = next;
            identity = token;
            generation++;
            return true;
        }

        public long generation() { return generation; }
        public boolean active() { return active(generation); }
        public boolean active(long expected) {
            return expected == generation && session != null && session.inputIdentity() == identity;
        }

        public ConsoleTerminalInputConnection connect(View view, EditorInfo info, Runnable onInput) {
            final long expected = generation;
            if (!active(expected)) return null;
            // Ask for literal typing, not predictive word commits. A PTY is
            // not an Editable; its foreground process owns the cursor.
            info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_ACTION_NONE;
            return new ConsoleTerminalInputConnection(view, session, () -> active(expected), onInput);
        }
    }
    private static final byte[] EMPTY = {};
    private final View mView;
    private final Session mSession;
    private final java.util.function.BooleanSupplier mAttached;
    private final Runnable mOnInput;
    private boolean mClosed;
    private String mComposingText = "";
    /** UTF-16 offset of the suffix this connection may still erase. */
    private int mEditableFrom;
    private long mComposingSequence;

    private ConsoleTerminalInputConnection(View view, Session session,
            java.util.function.BooleanSupplier attached, Runnable onInput) {
        super(view, false);
        mView = view;
        mSession = session;
        mAttached = attached;
        mOnInput = onInput;
    }

    private boolean isActive() {
        // Creating another connection does not close this one. Android owns its
        // lifetime; the attachment token also rejects callbacks after detach/rebind.
        return !mClosed && mAttached.getAsBoolean();
    }

    @Override
    public void closeConnection() {
        mClosed = true;
        super.closeConnection();
    }

    @Override
    public boolean commitText(
            final CharSequence text, final int newCursorPosition) {
        if (!isActive()) { return false; }
        return replaceComposingText(text, false);
    }

    @Override
    public boolean setComposingText(
            final CharSequence text, final int newCursorPosition) {
        if (!isActive()) { return false; }
        return replaceComposingText(text, true);
    }

    @Override
    public boolean finishComposingText() {
        clearComposition();
        return isActive();
    }

    private void clearComposition() {
        mComposingText = "";
        mEditableFrom = 0;
    }

    private boolean replaceComposingText(CharSequence text, boolean composing) {
        if (text != null && text.length() > PtyControlProtocol.MAX_DATA_BYTES) return false;
        String value = text == null ? "" : text.toString();
        String old = mComposingText;
        if (old.equals(value)) {
            // A repeated preedit is not a write and cannot reclaim the cursor.
            if (!composing) clearComposition();
            return true;
        }
        // Tab, Enter, paste or another writer commits everything sent so far.
        // An IME can still extend that prefix, then revise only its new suffix.
        int boundary = mComposingSequence == mSession.emulator().inputSequence()
                ? mEditableFrom : old.length();
        int keep = 0;
        while (keep < old.length() && keep < value.length()) {
            int codePoint = old.codePointAt(keep);
            if (codePoint != value.codePointAt(keep)) break;
            keep += Character.charCount(codePoint);
        }
        int erase = old.codePointCount(Math.max(keep, boundary), old.length());
        // A change inside the committed prefix starts a new word at the cursor.
        // Shortening the prefix alone only updates the IME's view of it.
        if (keep < boundary && keep < value.length()) keep = 0;
        byte[] suffix = keep == value.length() ? EMPTY : value.substring(keep).getBytes(StandardCharsets.UTF_8);
        if (!writeEdit(erase, suffix, 1)) return false;
        if (composing) {
            mComposingText = value;
            mEditableFrom = Math.min(keep, boundary);
            mComposingSequence = mSession.emulator().inputSequence();
        } else clearComposition();
        return true;
    }

    private boolean writeEdit(int erase, byte[] suffix, int repeats) {
        long size = erase + (long) suffix.length * repeats;
        if (size > PtyControlProtocol.MAX_DATA_BYTES) return false;
        if (size == 0) return true;
        if (erase == 0 && repeats == 1) {
            mSession.write(suffix);
        } else {
            byte[] data = new byte[(int) size];
            Arrays.fill(data, 0, erase, (byte) 0x7f);
            for (int offset = erase; offset < data.length; offset += suffix.length)
                System.arraycopy(suffix, 0, data, offset, suffix.length);
            mSession.write(data);
        }
        mOnInput.run();
        return true;
    }

    @Override
    public boolean deleteSurroundingText(
            final int beforeLength, final int afterLength) {
        if (!isActive() || beforeLength < 0 || afterLength < 0) return false;
        if (beforeLength == 0 && afterLength == 0) return true;
        byte[] forward = EMPTY;
        if (afterLength != 0) {
            String delete = KeyHandler.getCode(KeyEvent.KEYCODE_FORWARD_DEL, 0,
                    mSession.emulator().isCursorKeysApplicationMode(),
                    mSession.emulator().isKeypadApplicationMode());
            if (delete == null || delete.isEmpty()) return false;
            forward = delete.getBytes(StandardCharsets.UTF_8);
        }
        if (!writeEdit(beforeLength, forward, afterLength)) return false;
        clearComposition();
        return true;
    }

    @Override
    public boolean deleteSurroundingTextInCodePoints(int before, int after) {
        // A PTY has no editable text buffer. Its line editor interprets each delete key.
        return deleteSurroundingText(before, after);
    }

    @Override
    public boolean sendKeyEvent(final KeyEvent event) {
        return isActive() && mView.dispatchKeyEvent(event);
    }

    @Override
    public boolean performEditorAction(final int actionCode) {
        if (!isActive()) { return false; }
        mSession.write("\r");
        return true;
    }

}
