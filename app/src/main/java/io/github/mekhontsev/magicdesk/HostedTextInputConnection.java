package io.github.mekhontsev.magicdesk;

import android.os.Build;
import android.text.InputType;
import android.text.Selection;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.SurroundingText;
import android.view.inputmethod.TextSnapshot;
import android.view.inputmethod.CursorAnchorInfo;
import io.github.mekhontsev.magicdesk.hosted.HostedTextState;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Android owns the composition; the guest owns committed text and its selection. */
class HostedTextInputConnection extends BaseInputConnection {
    private final HostedSurfaceOutput output;
    private final HostedTextState editor;
    private final BooleanSupplier allowed;
    private final Predicate<KeyEvent> keys;
    private boolean closed;
    private final View view;
    private final Editor binding;

    private static final class Editor {
        final android.text.Editable composition = new android.text.SpannableStringBuilder();
        final HostedEditorEdits edits = new HostedEditorEdits();
        Context publishedContext;
        HostedTextInputConnection cursorObserver;
        Region region;
        boolean disposed;
        Editor() { Selection.setSelection(composition, 0); }
    }

    private record Region(HostedTextState snapshot, int start, int end) {
        boolean matches(HostedTextState state) {
            return snapshot.sameEditor(state) && snapshot.revision() == state.revision();
        }
    }

    static HostedTextInputConnection create(View view, HostedSurfaceOutput output, BooleanSupplier allowed,
            Predicate<KeyEvent> keys, EditorInfo info, HostedTextInputConnection previous) {
        if (Build.VERSION.SDK_INT >= 33) return new WithSnapshots(view, output, allowed, keys, info, previous);
        if (Build.VERSION.SDK_INT >= 31) return new WithSurroundingText(view, output, allowed, keys, info, previous);
        return new HostedTextInputConnection(view, output, allowed, keys, info, previous);
    }

    private HostedTextInputConnection(View view, HostedSurfaceOutput output, BooleanSupplier allowed,
            Predicate<KeyEvent> keys, EditorInfo info, HostedTextInputConnection previous) {
        super(view, true);
        this.view = view;
        this.output = output; this.allowed = allowed; this.keys = keys;
        editor = output.textState();
        binding = previous != null && previous.ownsEditor(editor) ? previous.binding : new Editor();
        if (previous != null && binding != previous.binding) previous.dispose();
        info.inputType = inputType(editor);
        info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_ACTION_NONE;
        if (editor != null && (editor.hints() & HostedTextState.LATIN) != 0) info.imeOptions |= EditorInfo.IME_FLAG_FORCE_ASCII;
        if (editor != null && editor.privateText()) info.imeOptions |= EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
        var initial = context(editor);
        if (editor != null && !editor.privateText() && editor.surrounding() != null) {
            info.initialSelStart = initial.anchor; info.initialSelEnd = initial.cursor;
            info.setInitialSurroundingSubText(initial.text, 0);
        }
        if (binding.publishedContext == null) binding.publishedContext = initial;
    }

    boolean sameEditor() {
        return sameEditor(output.textState());
    }

    HostedTextState guestState() {
        var state = output.textState();
        return sameEditor(state) ? state : null;
    }

    private boolean sameEditor(HostedTextState state) {
        return !closed && ownsEditor(state);
    }

    private boolean ownsEditor(HostedTextState state) {
        return !binding.disposed && allowed.getAsBoolean() && output.supportsText()
                && (editor == null ? state == null : editor.sameEditor(state));
    }

    // Guest acknowledgements belong to the field even between Android connections.
    boolean observeGuest() {
        var state = output.textState();
        if (ownsEditor(state) && reconcile(state)) return true;
        dispose();
        return false;
    }
    private boolean reconcile(HostedTextState state) {
        return binding.edits.observe(state) && (binding.region == null || binding.region.matches(state));
    }
    private boolean prepareEdit(HostedTextState state) {
        if (!sameEditor(state)) return false;
        return reconcile(state) || restartEditor();
    }

    private boolean restartEditor() {
        // Old queued calls must not become ordinary insertion at the new caret.
        dispose();
        var manager = view.getContext().getSystemService(InputMethodManager.class);
        if (manager != null) manager.restartInput(view);
        return false;
    }

    private static int inputType(HostedTextState state) {
        if (state == null) return InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        int type = switch (state.purpose()) {
            case DIGITS -> InputType.TYPE_CLASS_NUMBER;
            case NUMBER -> InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED;
            case PIN -> InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD;
            case PHONE -> InputType.TYPE_CLASS_PHONE;
            case URL -> InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI;
            case EMAIL -> InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS;
            case NAME -> InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PERSON_NAME;
            case PASSWORD -> InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
            case DATE -> InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_DATE;
            case TIME -> InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME;
            case DATETIME -> InputType.TYPE_CLASS_DATETIME;
            default -> InputType.TYPE_CLASS_TEXT;
        };
        if ((type & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT) {
            int hints = state.hints();
            if ((hints & HostedTextState.HIDDEN) != 0) type = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
            if (state.privateText() || (hints & (HostedTextState.COMPLETION | HostedTextState.SPELLCHECK)) == 0)
                type |= InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            else type |= InputType.TYPE_TEXT_FLAG_AUTO_CORRECT;
            if ((hints & HostedTextState.UPPERCASE) != 0) type |= InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS;
            else if ((hints & HostedTextState.TITLECASE) != 0) type |= InputType.TYPE_TEXT_FLAG_CAP_WORDS;
            else if ((hints & HostedTextState.AUTO_CAPITALIZE) != 0) type |= InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;
            if ((hints & HostedTextState.MULTILINE) != 0) type |= InputType.TYPE_TEXT_FLAG_MULTI_LINE;
        }
        return type;
    }

    @Override public boolean setComposingText(CharSequence text, int cursor) {
        if (!prepareEdit(output.textState())) return false;
        boolean result = super.setComposingText(text, cursor);
        return result && publishPreedit();
    }
    private boolean publishPreedit() {
        var region = binding.region;
        String text = getEditable().toString();
        int cursor = Math.max(0, Selection.getSelectionEnd(getEditable()));
        var base = binding.edits.text();
        if (region != null) {
            if (base == null || !binding.edits.sendAtConfirmedCaret(base.replace(region.start, region.end, ""),
                    s -> output.deleteText(s, s.start() - region.start, region.end - s.end(), false, text, cursor)))
                return restartEditor();
            binding.region = null;
        } else if (!binding.edits.send(base, s -> {
            output.preedit(editor, text, cursor); return true;
        })) return restartEditor();
        binding.publishedContext = context();
        return true;
    }
    @Override public boolean commitText(CharSequence text, int cursor) {
        if (!prepareEdit(output.textState())) return false;
        if (!commit(text.toString())) return false;
        getEditable().clear();
        binding.publishedContext = context();
        return true;
    }
    private boolean commit(String text) {
        var region = binding.region;
        var base = binding.edits.text();
        if (region == null)
            return binding.edits.send(base == null ? null : base.replace(base.start(), base.end(), text),
                    s -> { output.text(editor, text); return true; });
        if (base == null || !binding.edits.sendAtConfirmedCaret(base.replace(region.start, region.end, text),
                s -> output.replaceText(s, s.start() - region.start, region.end - s.end(), text)))
            return restartEditor();
        binding.region = null;
        return true;
    }
    @Override public boolean finishComposingText() {
        if (!prepareEdit(output.textState())) return false;
        if (binding.region != null) {
            // Merely marking committed text did not change the guest buffer.
            binding.region = null;
        } else if (getEditable().length() > 0) {
            if (!commit(getEditable().toString())) return false;
        }
        getEditable().clear();
        binding.publishedContext = context();
        return super.finishComposingText();
    }
    @Override public android.text.Editable getEditable() { return binding.composition; }

    // Android can create a candidate and retain the previous connection. Transport closure
    // must not finish or discard the shared editor's composition through another connection.
    @Override public void closeConnection() {
        closed = true;
        if (binding.cursorObserver == this) binding.cursorObserver = null;
        super.closeConnection();
    }

    void dispose() {
        if (binding.disposed) return;
        binding.disposed = true;
        binding.region = null;
        binding.edits.clear();
        binding.composition.clear();
        closeConnection();
    }

    @Override public boolean deleteSurroundingText(int before, int after) { return delete(before, after, false); }
    @Override public boolean deleteSurroundingTextInCodePoints(int before, int after) { return delete(before, after, true); }
    private boolean delete(int before, int after, boolean codePoints) {
        var state = output.textState();
        if (!prepareEdit(state) || before < 0 || after < 0) return false;
        var region = binding.region;
        String preview = getEditable().toString();
        int cursor = Math.max(0, Selection.getSelectionEnd(getEditable()));
        var base = binding.edits.text();
        if (base != null) {
            int start = region == null ? base.start() : region.start;
            int end = region == null ? base.end() : region.end;
            var range = HostedTextState.Range.surrounding(base.value(), start, end, before, after, codePoints);
            var next = region == null ? base.delete(range) : base.replace(range.left(), range.right(), "");
            int b = base.start() - range.left(), a = range.right() - base.end();
            if (!binding.edits.sendAtConfirmedCaret(next, s -> output.deleteText(s, b, a, false, preview, cursor)))
                return region == null ? false : restartEditor();
            binding.region = null;
            binding.publishedContext = context();
            return true;
        }
        if (binding.edits.pending()) return false;
        if (output.deleteText(state, before, after, codePoints, preview, cursor)) return true;
        return deleteWithKeys(before, after);
    }

    private boolean deleteWithKeys(int before, int after) {
        // Do not acknowledge a partial edit when the guest has no range-deletion protocol.
        if (before > 1024 || after > 1024) return false;
        for (int i = 0; i < before; i++) press(KeyEvent.KEYCODE_DEL);
        for (int i = 0; i < after; i++) press(KeyEvent.KEYCODE_FORWARD_DEL);
        return true;
    }

    private record Context(String text, int anchor, int cursor, int composingStart, int composingEnd) { }
    final Context context() {
        return context(output.textState());
    }
    private Context context(HostedTextState state) {
        if (!prepareEdit(state)) return new Context("", 0, 0, -1, -1);
        var base = binding.edits.text();
        String composition = getEditable().toString();
        int cursor = Math.max(0, Selection.getSelectionEnd(getEditable()));
        if (base == null)
            return new Context(composition, cursor, cursor, composition.isEmpty() ? -1 : 0,
                    composition.isEmpty() ? -1 : composition.length());
        var region = binding.region;
        if (region == null && composition.isEmpty())
            return new Context(base.value(), base.anchor(), base.cursor(), -1, -1);
        int start = region != null ? region.start : base.start();
        int end = region != null ? region.end : base.end();
        return new Context(base.value().substring(0, start) + composition + base.value().substring(end),
                start + cursor, start + cursor, composition.isEmpty() ? -1 : start,
                composition.isEmpty() ? -1 : start + composition.length());
    }
    @Override public CharSequence getTextBeforeCursor(int length, int flags) {
        var c = context(); int end = Math.min(c.anchor, c.cursor);
        return c.text.substring(end - Math.min(Math.max(length, 0), end), end);
    }
    @Override public CharSequence getTextAfterCursor(int length, int flags) {
        var c = context(); int start = Math.max(c.anchor, c.cursor);
        return c.text.substring(start, start + Math.min(Math.max(length, 0), c.text.length() - start));
    }
    @Override public CharSequence getSelectedText(int flags) {
        var c = context(); return c.anchor == c.cursor ? null : c.text.substring(Math.min(c.anchor, c.cursor), Math.max(c.anchor, c.cursor));
    }
    // Android inspects InputConnection methods. Keep absent return types out of older classes.
    @android.annotation.TargetApi(31)
    private static class WithSurroundingText extends HostedTextInputConnection {
        WithSurroundingText(View view, HostedSurfaceOutput output, BooleanSupplier allowed,
                Predicate<KeyEvent> keys, EditorInfo info, HostedTextInputConnection previous) {
            super(view, output, allowed, keys, info, previous);
        }
        @Override public SurroundingText getSurroundingText(int before, int after, int flags) {
            var c = context();
            int low = Math.min(c.anchor, c.cursor), high = Math.max(c.anchor, c.cursor);
            int start = low - Math.min(Math.max(0, before), low);
            int end = high + Math.min(Math.max(0, after), c.text.length() - high);
            return new SurroundingText(c.text.substring(start, end), c.anchor - start, c.cursor - start, start);
        }
    }
    @android.annotation.TargetApi(33)
    private static final class WithSnapshots extends WithSurroundingText {
        WithSnapshots(View view, HostedSurfaceOutput output, BooleanSupplier allowed,
                Predicate<KeyEvent> keys, EditorInfo info, HostedTextInputConnection previous) {
            super(view, output, allowed, keys, info, previous);
        }
        @Override public TextSnapshot takeSnapshot() {
            var c = context();
            return new TextSnapshot(new SurroundingText(c.text, c.anchor, c.cursor, 0), c.composingStart, c.composingEnd,
                    TextUtils.getCapsMode(c.text, c.cursor, InputType.TYPE_TEXT_FLAG_CAP_SENTENCES));
        }
    }
    @Override public ExtractedText getExtractedText(ExtractedTextRequest request, int flags) {
        var c = context(); var text = new ExtractedText();
        text.text = c.text; text.selectionStart = c.anchor; text.selectionEnd = c.cursor;
        text.partialStartOffset = text.partialEndOffset = -1;
        return text;
    }
    @Override public int getCursorCapsMode(int modes) { var c = context(); return TextUtils.getCapsMode(c.text, c.cursor, modes); }
    @Override public boolean setSelection(int start, int end) {
        if (!prepareEdit(output.textState())) return false;
        var c = context();
        if (start == c.anchor && end == c.cursor) return true;
        if (start != end || c.composingStart < 0 || start < c.composingStart || end > c.composingEnd) return false;
        boolean result = super.setSelection(start - c.composingStart, end - c.composingStart);
        if (binding.region != null) {
            binding.publishedContext = context();
            return result;
        }
        return result && publishPreedit();
    }
    @Override public boolean setComposingRegion(int start, int end) {
        var state = output.textState();
        if (!prepareEdit(state) || state == null || state.privateText() || state.surrounding() == null) return false;
        int left = Math.min(start, end), right = Math.max(start, end);
        if (left == right) return finishComposingText();
        var c = context(state);
        if (getEditable().length() > 0) return left == c.composingStart && right == c.composingEnd;
        if (binding.edits.pending() || binding.region != null) return false;
        String text = state.surrounding();
        if (state.start() != state.end() || left > state.cursor() || right < state.cursor()
                || !HostedTextState.boundary(text, left) || !HostedTextState.boundary(text, right)) return false;
        // Wayland has no mark-region request. Keep the word in place until the IME edits it.
        super.setComposingText(text.substring(left, right), 1);
        Selection.setSelection(getEditable(), state.cursor() - left);
        binding.region = new Region(state, left, right);
        binding.publishedContext = context();
        return true;
    }

    void update(InputMethodManager manager, View view) {
        var state = output.textState();
        if (!prepareEdit(state)) return;
        var c = context(state);
        manager.updateSelection(view, c.anchor, c.cursor, c.composingStart, c.composingEnd);
        // Caret updates and guest acknowledgements must not cancel queued IME edits.
        boolean corrected = binding.edits.takeCorrection();
        boolean refresh = !c.equals(binding.publishedContext)
                && (corrected || state == null || !state.inputMethodChange());
        binding.publishedContext = c;
        if (refresh) {
            if (Build.VERSION.SDK_INT >= 33) manager.invalidateInput(view);
            else manager.restartInput(view);
        }
        cursorChanged();
    }
    @Override public boolean requestCursorUpdates(int mode) { return requestCursorUpdates(mode, 0); }

    @Override public boolean requestCursorUpdates(int mode, int filter) {
        if (!(view instanceof HostedSurfaceView) || guestState() == null
                || (mode & ~(CURSOR_UPDATE_IMMEDIATE | CURSOR_UPDATE_MONITOR)) != 0
                || (filter & ~CURSOR_UPDATE_FILTER_INSERTION_MARKER) != 0) return false;
        if ((mode & CURSOR_UPDATE_MONITOR) != 0) binding.cursorObserver = this;
        else if (binding.cursorObserver == this) binding.cursorObserver = null;
        if ((mode & CURSOR_UPDATE_IMMEDIATE) != 0) publishCursor();
        return true;
    }

    void cursorChanged() { if (binding.cursorObserver != null) binding.cursorObserver.publishCursor(); }

    CursorAnchorInfo cursorInfo() {
        var state = guestState();
        if (state == null || state.caret() == null
                || !(view instanceof HostedSurfaceView surface)) return null;
        var geometry = surface.geometry();
        if (geometry.right() <= geometry.left() || geometry.bottom() <= geometry.top()) return null;
        var caret = state.caret();
        var matrix = new android.graphics.Matrix();
        matrix.setScale(geometry.right() - geometry.left(), geometry.bottom() - geometry.top());
        matrix.postTranslate(geometry.left(), geometry.top());
        boolean visible = caret.left() >= 0 && caret.left() <= 1 && caret.top() >= 0 && caret.bottom() <= 1;
        var context = context(state);
        var builder = new CursorAnchorInfo.Builder().setMatrix(matrix)
                .setSelectionRange(context.anchor, context.cursor)
                .setInsertionMarkerLocation(caret.left(), caret.top(), Float.NaN, caret.bottom(),
                        visible ? CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION : CursorAnchorInfo.FLAG_HAS_INVISIBLE_REGION);
        if (context.composingStart >= 0 && !state.privateText())
            builder.setComposingText(context.composingStart,
                    context.text.substring(context.composingStart, context.composingEnd));
        return builder.build();
    }

    private void publishCursor() {
        var info = cursorInfo();
        var manager = view.getContext().getSystemService(InputMethodManager.class);
        if (info != null && manager != null && view.hasWindowFocus()) manager.updateCursorAnchorInfo(view, info);
    }
    private void press(int key) { output.key(key, 0, true); output.key(key, 0, false); }
    @Override public boolean sendKeyEvent(KeyEvent event) { return sameEditor() && keys.test(event); }
    @Override public boolean performEditorAction(int action) {
        if (!sameEditor()) return false;
        press(KeyEvent.KEYCODE_ENTER); return true;
    }
}
