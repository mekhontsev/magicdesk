package io.github.mekhontsev.magicdesk.guestapp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.view.GestureDetector;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import com.termux.terminal.MagicDeskTerminalRenderer;
import com.termux.terminal.TerminalFrame;
import io.github.mekhontsev.magicdesk.ConsoleTerminalInput;
import io.github.mekhontsev.magicdesk.ConsoleTerminalInputConnection;
import io.github.mekhontsev.magicdesk.TerminalViewport;

final class EnvironmentTerminalView extends View {
    private final MagicDeskTerminalRenderer renderer;
    private final ConsoleTerminalInput keys=new ConsoleTerminalInput(KeyCharacterMap::getDeadChar);
    private final GestureDetector gestures;
    private EnvironmentService session;
    private final ConsoleTerminalInputConnection.Attachment input=new ConsoleTerminalInputConnection.Attachment();
    private final TerminalViewport viewport=new TerminalViewport();

    EnvironmentTerminalView(Context context) {
        super(context);
        setFocusable(true); setFocusableInTouchMode(true);
        setBackgroundColor(0xff000000);
        renderer=new MagicDeskTerminalRenderer(Typeface.MONOSPACE,14*getResources().getDisplayMetrics().scaledDensity);
        viewport.metrics(renderer.cellWidth(),renderer.cellHeight(),0);
        gestures=new GestureDetector(context,new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onSingleTapUp(MotionEvent event) {
                if (!input.active()) return false;
                requestFocus(); context.getSystemService(InputMethodManager.class).showSoftInput(EnvironmentTerminalView.this,InputMethodManager.SHOW_IMPLICIT);
                return true;
            }
            @Override public boolean onScroll(MotionEvent one,MotionEvent two,float x,float y) {
                if (session!=null) {
                    viewport.scroll(y,session.emulator().getScreen().getActiveTranscriptRows());
                    invalidate();
                }
                return true;
            }
            @Override public void onLongPress(MotionEvent event) {
                if (session==null) return;
                var owner=session;
                long binding=input.generation();
                String[] actions=input.active() ? new String[]{"Copy transcript","Paste"} : new String[]{"Copy transcript"};
                new android.app.AlertDialog.Builder(context).setItems(actions,(dialog,which) -> {
                    if (session!=owner || input.generation()!=binding) return;
                    var clipboard=context.getSystemService(android.content.ClipboardManager.class);
                    if (which==0) clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Terminal",session.emulator().getScreen().getTranscriptText()));
                    else if (input.active(binding)) {
                        var clip=clipboard.getPrimaryClip();
                        CharSequence text=clip==null || clip.getItemCount()==0 ? null : clip.getItemAt(0).coerceToText(context);
                        if (text!=null) session.emulator().paste(text.toString());
                    }
                }).show();
            }
        });
    }
    void attach(EnvironmentService value) {
        if (session==value) return;
        session=value; viewport.live(); refreshInput(); resize(); invalidate();
        if (session!=null) session.emulator().clearScrollCounter();
    }
    void refreshInput() {
        if (!input.bind(isAttachedToWindow() ? session : null)) return;
        keys.reset();
        if (isAttachedToWindow()) getContext().getSystemService(InputMethodManager.class).restartInput(this);
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow(); refreshInput();
    }
    @Override protected void onDetachedFromWindow() {
        input.bind(null); keys.reset(); super.onDetachedFromWindow();
    }
    private void resize() {
        if (session==null || getWidth()<=0 || getHeight()<=0) return;
        viewport.resize(getWidth(),getHeight());
        session.resize(viewport.columns(),viewport.rows(),(int)renderer.cellWidth(),(int)renderer.cellHeight());
    }
    void outputChanged() {
        if (session==null) return;
        var emulator=session.emulator();
        viewport.outputChanged(emulator.getScrollCounter(),emulator.getScreen().getActiveTranscriptRows());
        emulator.clearScrollCounter();
        invalidate();
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh) { resize(); }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (session==null) return;
        var emulator=session.emulator();
        viewport.clamp(emulator.getScreen().getActiveTranscriptRows());
        renderer.draw(canvas,TerminalFrame.capture(emulator,viewport.topRow(),viewport.visibleRows()),
                viewport.topRow(),viewport.rows(),viewport.rowOffset(),Integer.MIN_VALUE,Integer.MIN_VALUE,0,0,hasFocus());
    }
    @Override public boolean onTouchEvent(MotionEvent event) { return gestures.onTouchEvent(event); }
    @Override public boolean onKeyDown(int code,KeyEvent event) {
        if (!input.active() || code==KeyEvent.KEYCODE_BACK) return super.onKeyDown(code,event);
        String text=keys.key(event,session.emulator());
        if (text==null) return super.onKeyDown(code,event);
        session.write(text); viewport.live(); invalidate(); return true;
    }
    @Override public boolean onCheckIsTextEditor() { return input.active(); }
    @Override public InputConnection onCreateInputConnection(EditorInfo info) {
        return input.connect(this,info,() -> { viewport.live(); invalidate(); });
    }
}
