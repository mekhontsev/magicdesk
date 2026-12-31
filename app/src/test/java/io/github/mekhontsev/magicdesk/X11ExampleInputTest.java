package io.github.mekhontsev.magicdesk;

import java.nio.file.Path;
import org.junit.Test;

public final class X11ExampleInputTest {
    @Test public void exampleForwardsWheelAxesButtonEdgesAndSupportedScanCodes() throws Exception {
        String source = Path.of("../x11-runtime/example/app/src/main/java/io/github/mekhontsev/x11example/ExampleActivity.java")
                .toAbsolutePath().toString();
        RuntimeSourceFixture.verify("""
                static class MotionEvent {
                    static final int ACTION_DOWN=0,ACTION_UP=1,ACTION_MOVE=2,ACTION_CANCEL=3,
                        ACTION_HOVER_MOVE=7,ACTION_SCROLL=8,ACTION_BUTTON_PRESS=11,ACTION_BUTTON_RELEASE=12,
                        BUTTON_PRIMARY=1,BUTTON_SECONDARY=2,BUTTON_TERTIARY=4,BUTTON_BACK=8,BUTTON_FORWARD=16,
                        TOOL_TYPE_MOUSE=3,AXIS_HSCROLL=10,AXIS_VSCROLL=9;
                    int action,buttons,tool=3; float h,v;
                    int getActionMasked(){return action;} int getActionButton(){return buttons;}
                    int getButtonState(){return buttons;} int getToolType(int index){return tool;}
                    float getX(){return 50;} float getY(){return 50;}
                    float getAxisValue(int axis){return axis==AXIS_HSCROLL?h:v;}
                }
                static class KeyEvent {
                    static final int KEYCODE_BACK=4,ACTION_DOWN=0,ACTION_UP=1;
                    int scan = 248;
                    int getAction(){return ACTION_DOWN;} int getScanCode(){return scan;}
                }
                interface Motion { boolean apply(SurfaceView view, MotionEvent event); }
                interface Key { boolean apply(SurfaceView view,int key,KeyEvent event); }
                interface Focus { void apply(SurfaceView view,boolean focused); }
                static class SurfaceHolder {
                    interface Callback {
                        void surfaceCreated(SurfaceHolder h); void surfaceChanged(SurfaceHolder h,int format,int w,int height);
                        void surfaceDestroyed(SurfaceHolder h);
                    }
                    void addCallback(Callback c){} Object getSurface(){return this;}
                }
                static class SurfaceView {
                    Motion generic,touch; Key key; Focus focus; int width=100,height=100;
                    SurfaceView(Object c){} SurfaceHolder getHolder(){return new SurfaceHolder();}
                    void setFocusable(boolean b){} void setFocusableInTouchMode(boolean b){} void requestFocus(){}
                    void setOnFocusChangeListener(Focus f){focus=f;} void setOnKeyListener(Key k){key=k;}
                    void setOnTouchListener(Motion m){touch=m;} void setOnGenericMotionListener(Motion m){generic=m;}
                    int getWidth(){return width;} int getHeight(){return height;}
                }
                static class TextView { TextView(Object c){} void setText(String text){} }
                static class LinearLayout {
                    static final int VERTICAL=1; static class LayoutParams { LayoutParams(int w,int h,int weight){} }
                    LinearLayout(Object c){} void setOrientation(int n){} void addView(Object child,LayoutParams... p){}
                }
                static class X11Session {
                    static class Output {
                        List<String> events=new ArrayList<>(); void focus(){} void setSurface(Object s,int w,int h){}
                        void key(int key,int scan,boolean down){events.add("scan:"+scan);}
                        void pointer(float x,float y,int button,boolean down) {
                            check(Float.isFinite(x)&&Float.isFinite(y),"nonfinite coordinates");
                            events.add(button+":"+down);
                        }
                        void scroll(float x,float y,float h,float v) {
                            check(x==.5f && y==.5f,"scroll lost its position");
                            if(h!=0||v!=0) events.add(h+":"+(v==0?0f:v));
                        }
                    }
                }
                static class ExampleActivity {
                """ + RuntimeSourceFixture.nestedClass(source,"Pane") + """
                }
                public static void verify() {
                    var output=new X11Session.Output(); var p=new ExampleActivity().new Pane("pane",output);
                    p.frameWidth=200; p.frameHeight=100;
                    var s=p.surface; p.surfaceChanged(s.getHolder(),0,100,100);
                    var e=new MotionEvent(); e.action=MotionEvent.ACTION_SCROLL;
                    e.h=.25f; e.v=.5f; s.generic.apply(s,e);
                    e.v=0; s.generic.apply(s,e); e.h=0; s.generic.apply(s,e);
                    check(output.events.equals(List.of("0.25:-0.5","0.25:0.0")),"wheel: "+output.events);
                    output.events.clear(); e.action=MotionEvent.ACTION_DOWN; e.buttons=MotionEvent.BUTTON_SECONDARY;
                    s.touch.apply(s,e); e.action=MotionEvent.ACTION_BUTTON_PRESS; s.generic.apply(s,e);
                    e.action=MotionEvent.ACTION_BUTTON_RELEASE; e.buttons=0; s.generic.apply(s,e);
                    e.action=MotionEvent.ACTION_UP; s.touch.apply(s,e);
                    check(output.events.equals(List.of("3:true","3:false")),"mouse edges: "+output.events);
                    output.events.clear(); e.action=MotionEvent.ACTION_BUTTON_PRESS; e.buttons=MotionEvent.BUTTON_FORWARD;
                    s.generic.apply(s,e); s.focus.apply(s,false);
                    check(output.events.equals(List.of("9:true","9:false")),"focus release: "+output.events);
                    output.events.clear(); e.tool=1; e.buttons=0;
                    e.action=MotionEvent.ACTION_DOWN; s.touch.apply(s,e); e.action=MotionEvent.ACTION_UP; s.touch.apply(s,e);
                    check(output.events.equals(List.of("1:true","1:false")),"touch click: "+output.events);
                    s.width=0; e.action=MotionEvent.ACTION_HOVER_MOVE; s.generic.apply(s,e);
                    KeyEvent key=new KeyEvent();
                    s.key.apply(s,29,key);
                    key.scan=330; s.key.apply(s,29,key);
                    key.scan=-1; s.key.apply(s,29,key);
                    check(output.events.equals(List.of("1:true","1:false","scan:248","scan:330","scan:0")),
                            "geometry and raw scans for native mapping: "+output.events);
                    output.events.clear(); s.width=100; e.action=MotionEvent.ACTION_DOWN; s.touch.apply(s,e);
                    p.surfaceDestroyed(s.getHolder()); s.touch.apply(s,e);
                    check(output.events.equals(List.of("1:true","1:false")),"surface detach retained input");
                    p.surfaceChanged(s.getHolder(),0,100,100); s.touch.apply(s,e); e.action=MotionEvent.ACTION_CANCEL;
                    s.touch.apply(s,e); s.touch.apply(s,e);
                    check(output.events.equals(List.of("1:true","1:false","1:true","1:false")),"reattach or duplicate cancel");
                }
                """);
    }
}
