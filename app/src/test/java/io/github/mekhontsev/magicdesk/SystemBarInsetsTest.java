package io.github.mekhontsev.magicdesk;

import org.junit.Test;

import static org.junit.Assert.assertTrue;

public final class SystemBarInsetsTest {
    @Test public void consoleReservesKeyboardSpace() throws Exception {
        assertTrue(RuntimeSourceFixture.methods("ConsoleTerminalWindow", "createContentView")
                .contains("UiToolLayout.page(mActivity, UiColor.BACKGROUND, true, 0, 0)"));
        assertTrue(RuntimeSourceFixture.methods("UiToolLayout", "page").contains("SystemBarInsets.addToPadding(page, ime)"));
    }

    @Test public void keyboardPaddingDoesNotAccumulateOrDoubleCountNavigation() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Insets {
                    final int left, top, right, bottom;
                    Insets(int l,int t,int r,int b) { left=l; top=t; right=r; bottom=b; }
                    static final Insets NONE=new Insets(0,0,0,0);
                    static Insets of(int l,int t,int r,int b) { return new Insets(l,t,r,b); }
                    static Insets max(Insets a,Insets b) {
                        return of(Math.max(a.left,b.left),Math.max(a.top,b.top),Math.max(a.right,b.right),Math.max(a.bottom,b.bottom));
                    }
                    @Override public boolean equals(Object value) {
                        return value instanceof Insets b && left==b.left && top==b.top && right==b.right && bottom==b.bottom;
                    }
                }
                static class Rect {
                    int left,top,right,bottom;
                    Rect(int l,int t,int r,int b) { left=l;top=t;right=r;bottom=b; }
                }
                static class Intent {
                    Rect previous;
                }
                static class TypedExtras {
                    static <T> T get(Intent intent,String key,Class<T> type) { return type.cast(intent.previous); }
                }
                static class HostedWindowPresentation {
                    interface ContentHost { boolean wholeDesktopViewer(); }
                    void host(Activity activity) {}
                    void refreshHost(Activity activity) {}
                    void viewerChanged() {}
                }
                static class HostedStartupWindow { static void layout(Activity activity) {} }
                static class HostedUiScale {
                    static class Area {}
                    static Area measure(Activity activity) { return new Area(); }
                }
                static class Activity {
                    Intent intent=new Intent(); boolean multi=true;
                    Window w=new Window(); Display display=new Display();
                    Window getWindow() { return w; } Display getDisplay() { return display; }
                    public void onConfigurationChanged(Configuration c) {}
                    public void onWindowFocusChanged(boolean focused) {}
                    boolean isFinishing() { return false; }
                    protected void onStart() {}
                    protected void onStop() {}
                    Intent getIntent() { return intent; }
                    boolean isInMultiWindowMode() { return multi; }
                }
                static class WindowInsets {
                    static class Type {
                        static int systemBars() { return 1; }
                        static int displayCutout() { return 2; }
                        static int ime() { return 4; }
                        static int captionBar() { return 8; }
                        static int statusBars() { return 16; }
                        static int navigationBars() { return 32; }
                    }
                    int visible;
                    boolean isVisible(int type) { return (visible & type) == type; }
                    int keyboard, requested, caption, navigation;
                    Insets getInsets(int mask) {
                        if(mask==8) return Insets.of(0,caption,0,0);
                        requested=mask;
                        return new Insets((mask&2)!=0?30:0, (mask&1)!=0?24:0, 0,
                                Math.max((mask&1)!=0?20:(mask&32)!=0?navigation:0, (mask&4)!=0?keyboard:0));
                    }
                }
                static class View {
                    interface Listener { WindowInsets apply(View view,WindowInsets insets); }
                    int left=8,top=6,right=8,bottom=6; Listener listener;
                    WindowInsets published;
                    WindowInsets getRootWindowInsets() { return published; }
                    void requestApplyInsets() {}
                    int getPaddingLeft() { return left; } int getPaddingTop() { return top; }
                    int getPaddingRight() { return right; } int getPaddingBottom() { return bottom; }
                    void setPadding(int l,int t,int r,int b) { left=l;top=t;right=r;bottom=b; }
                    void setOnApplyWindowInsetsListener(Listener value) { listener=value; }
                }
                static class Configuration {}
                static class Display { static final int DEFAULT_DISPLAY=0; int id; int getDisplayId() {return id;} }
                static class WindowInsetsController {
                    static final int BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE=2;
                    int hides, shown, behavior=5;
                    int getSystemBarsBehavior(){return behavior;} void setSystemBarsBehavior(int b){behavior=b;}
                    void hide(int mask){hides++;} void show(int mask){shown=mask;}
                }
                static class RuntimeInputCoordinator {
                    static final RuntimeInputCoordinator inventory = new RuntimeInputCoordinator();
                    static RuntimeInputCoordinator shared(Activity activity) {return inventory;}
                    interface Listener {void changed(RuntimeInputCoordinator state,boolean keyboard,boolean mouse,boolean devices);}
                    boolean hardwareKeyboard=true;
                    Listener listener;
                    RuntimeInputCoordinator subscribe(Listener l){listener=l;return this;}
                    void unsubscribe(Listener l){check(l==listener,"wrong subscriber");listener=null;}
                    void scheduleRefresh(){}
                }
                @interface SuppressLint { String[] value(); }
                static class LayoutParams {
                    static final int SOFT_INPUT_MASK_STATE=15, SOFT_INPUT_STATE_ALWAYS_HIDDEN=3;
                    int softInputMode=0x10;
                }
                static class Window {
                    LayoutParams attrs=new LayoutParams();
                    LayoutParams getAttributes(){return attrs;}
                    void setAttributes(LayoutParams a){attrs=a;}
                    View decor=new View(); WindowInsetsController controller=new WindowInsetsController();
                    boolean fits=true; void setDecorFitsSystemWindows(boolean value){fits=value;}
                    View getDecorView(){return decor;} WindowInsetsController getInsetsController(){return controller;}
                }
                """ + "static " + RuntimeSourceFixture.nestedClass("HostedViewerActivity", "HostedViewerActivity")
                        + "static " + RuntimeSourceFixture.nestedClass("CaptionInsetsHandoff", "CaptionInsetsHandoff") + """
                static class Viewer extends HostedViewerActivity {
                    boolean desktop=true; public boolean wholeDesktopViewer(){return desktop;}
                }
                static class SystemBarInsets {
                    static final String CAPTION_HANDOFF="caption";
                """ + RuntimeSourceFixture.methods("SystemBarInsets", "addToPadding").replace("Predicate<","java.util.function.Predicate<") + """
                }
                public static void verify() {
                    View view=new View(); WindowInsets insets=new WindowInsets();
                    SystemBarInsets.addToPadding(view,true);
                    check(view.listener.apply(view,insets)==insets, "insets consumed for child views");
                    check(insets.requested==7 && view.bottom==26, "missing inset types or base padding");
                    check(view.left==38 && view.top==30 && view.right==8, "bars or cutout not reserved");
                    insets.keyboard=300; view.listener.apply(view,insets);
                    check(view.bottom==306, "keyboard missing or navigation double counted");
                    view.listener.apply(view,insets);
                    check(view.bottom==306 && view.top==30, "padding accumulated");
                    insets.keyboard=0; view.listener.apply(view,insets);
                    check(view.bottom==26, "hidden keyboard left padding behind");
                    View other=new View(); SystemBarInsets.addToPadding(other);
                    insets.keyboard=300; other.listener.apply(other,insets);
                    check(insets.requested==3 && other.bottom==26, "changed non-IME consumers");
                    Activity host=new Activity(); host.intent.previous=new Rect(0,40,0,0);
                    View restored=new View(); SystemBarInsets.addToPadding(restored,true,host);
                    restored.published=new WindowInsets();
                    restored.listener.apply(restored,insets);
                    check(restored.top==46 && restored.bottom==306, "first layout lost the known caption or IME");
                    restored.listener.apply(restored,insets);
                    check(restored.top==46, "caption padding accumulated");
                    restored.published.caption=32; restored.listener.apply(restored,insets);
                    check(restored.top==30, "caption consumed by DecorView was counted twice");
                    restored.published.caption=0; restored.listener.apply(restored,insets);
                    check(restored.top==30, "hidden caption restored stale handoff");
                    View fullscreen=new View(); SystemBarInsets.addToPadding(fullscreen,true,host);
                    host.multi=false; fullscreen.listener.apply(fullscreen,insets);
                    check(fullscreen.top==30, "fullscreen retained caption handoff");
                    host.multi=true; fullscreen.listener.apply(fullscreen,insets);
                    check(fullscreen.top==30, "old caption returned on later multiwindow entry");
                    Viewer viewer=new Viewer(); View root=new View(); viewer.installViewerInsets(root);
                    var area=Viewer.displayArea(viewer);
                    check(area==Viewer.displayArea(viewer), "queried display again without configuration change");
                    viewer.onConfigurationChanged(new Configuration());
                    check(area!=Viewer.displayArea(viewer), "retained obsolete display metrics");
                    viewer.onStart();
                    check(viewer.w.attrs.softInputMode==0x13,"physical keyboard must suppress implicit show only");
                    var devices=RuntimeInputCoordinator.inventory;
                    devices.hardwareKeyboard=false;
                    devices.listener.changed(devices,true,false,true);
                    check(viewer.w.attrs.softInputMode==0x10,"unplug lost the original adjustment");
                    devices.hardwareKeyboard=true;
                    devices.listener.changed(devices,true,false,true);
                    viewer.onStop();
                    check(devices.listener==null && viewer.w.attrs.softInputMode==0x10,"stopped viewer retained input");
                    viewer.onStart();
                    viewer.w.attrs.softInputMode=0x22;
                    viewer.onStop();
                    check(viewer.w.attrs.softInputMode==0x22,"viewer replaced a newer window policy");
                    var bars=viewer.w.controller; viewer.w.decor.published=insets;
                    insets.visible=32; insets.keyboard=0; root.listener.apply(root,insets);
                    check(bars.hides==0 && bars.shown==0, "windowed host took the system bars");
                    viewer.display.id=1; root.listener.apply(root,insets);
                    check(bars.hides==0 && viewer.w.fits, "external freeform took the system bars");
                    viewer.multi=false; root.listener.apply(root,insets);
                    check(bars.hides==1 && !viewer.w.fits, "external full desktop did not request immersion");
                    viewer.multi=true; root.listener.apply(root,insets);
                    check(bars.shown==32 && bars.behavior==5 && viewer.w.fits, "external exit lost prior bars");
                    bars.hides=bars.shown=0;
                    viewer.multi=false;
                    viewer.display.id=0; viewer.desktop=false; root.listener.apply(root,insets);
                    check(bars.hides==0, "individual client acquired desktop immersion");
                    viewer.desktop=true; root.listener.apply(root,insets);
                    check(!viewer.w.fits && bars.hides==1 && root.left==8 && root.top==6, "phone desktop retained a band");
                    root.listener.apply(root,insets);
                    check(bars.hides==1, "transient swipe was hidden");
                    insets.keyboard=300; insets.visible=36; root.listener.apply(root,insets);
                    check(root.bottom==306 && bars.hides==1, "keyboard overlap");
                    insets.keyboard=0; insets.visible=32; root.listener.apply(root,insets);
                    check(root.bottom==6 && bars.hides==2, "IME left navigation visible");
                    viewer.clientFullscreen(true); viewer.multi=true; root.listener.apply(root,insets);
                    check(viewer.w.fits && bars.shown==0, "viewer exit revoked independent client request");
                    viewer.clientFullscreen(false);
                    check(bars.shown==32 && bars.behavior==5, "previously hidden status bar or behavior not preserved");

                    Viewer external=new Viewer(); external.display.id=24; external.multi=false;
                    View child=new View(); external.installViewerInsets(child);
                    WindowInsets nav=new WindowInsets(); nav.visible=32; nav.navigation=96;
                    external.w.decor.published=nav;
                    // Decor may consume the entire first dispatch before it reaches the content view.
                    external.onWindowFocusChanged(true);
                    check(external.w.controller.hides==1 && !external.w.fits, "viewer waited for consumed insets");
                    child.listener.apply(child,nav);
                    check(child.bottom==102, "fullscreen surface under visible navigation buttons");
                    nav.visible=0; nav.navigation=0; child.listener.apply(child,nav);
                    external.onWindowFocusChanged(false); external.onWindowFocusChanged(true);
                    check(child.bottom==6 && external.w.controller.hides==1, "stale navigation inset or redundant hide");
                    external.multi=true; external.onConfigurationChanged(new Configuration());
                    check(external.w.fits && external.w.controller.shown==32, "freeform needs no child dispatch to restore bars");
                }
                """);
    }
}
