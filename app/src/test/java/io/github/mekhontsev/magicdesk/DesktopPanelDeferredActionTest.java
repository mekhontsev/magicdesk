package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopPanelDeferredActionTest {
    private static final String[] LAYOUT = {"ShellLayoutScope", "ShellLayout", "ShellSurface", "ShellBounds",
            "ShellReservation", "ShellChangeListeners", "ResourceCleanup"};

    @Test public void revokedAndroidAttachRollsBackOnlyItsOwnDecorAndManager() throws Exception {
        RuntimeSourceFixture.verify("""
            static class UiAppearance {static class Paint {}}
            static class View {Object getBackground(){return new UiAppearance.Paint();}}
            static class UiPanelWindow {
                final View decor=new View(); boolean closed; static UiPanelWindow latest;
                UiPanelWindow(View v){latest=this;} void attributes(WindowManager.LayoutParams p){}
                View view(){return decor;} void close(){closed=true;}
            }
            static class WindowManager {
                static class LayoutParams {Object token;}
                Runnable onAdd=()->{}; Set<View> attached=new HashSet<>();
                void addView(View v, LayoutParams p){check(attached.add(v),"double add");onAdd.run();}
                void removeViewImmediate(View v){check(attached.remove(v),"removed from the wrong owner");}
            }
            WindowManager mWindowManager=new WindowManager(); Object mWindowToken=new Object();int mDisplayId;
            Map<View,UiPanelWindow> mDecorations=new IdentityHashMap<>();
            static final String TAG="fixture";
            static class Log {static void w(Object... ignored){}}
            static class CompatibilityDiagnostics {static void record(Object... ignored){}}
            public static void verify(){
                for(boolean replaceHost:List.of(false,true)){
                    var f=new Fixture();var original=f.mWindowManager;var panel=new View();var params=new WindowManager.LayoutParams();
                    boolean[] current={true};UiPanelWindow[] old={null};
                    original.onAdd=()->{
                        original.onAdd=()->{};old[0]=UiPanelWindow.latest;
                        if(replaceHost){f.mWindowManager=new WindowManager();f.mWindowToken=new Object();}
                        else current[0]=false;
                        check(f.addView(panel,params,"new","panel",()->true),"replacement failed");
                    };
                    check(!f.addView(panel,params,"old","panel",()->current[0]),"revoked add reported live");
                    var next=f.mDecorations.get(panel);
                    check(next!=null && next!=old[0] && !next.closed && old[0].closed,"disposed wrong decoration");
                    check(f.mWindowManager.attached.equals(Set.of(next.view())) && !original.attached.contains(old[0].view()),
                            "stale window remained attached");
                }
            }
            """ + RuntimeSourceFixture.methods("DesktopPanelWindowController","addView"));
    }

    @Test public void panelPlacementCanBeRevokedDuringPublication() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            final ShellLayoutScope mLayout = new ShellLayoutScope();
            interface ShellPanelPlacement {
                ShellSurface.Placement resolve(ShellLayout.Snapshot s);
                default boolean hasMappedOwner(ShellLayout.Snapshot s) {return true;}
            }
            public static void verify(){
                var f=new Fixture(); var output=new ShellBounds(0,0,800,600);
                f.mLayout.resize(output,output);
                ShellPanelPlacement placement=s->new ShellSurface.Placement(ShellSurface.Reference.PANEL,0,100,80,ShellSurface.Margins.NONE);
                var first=f.mLayout.bind(); var next=f.mLayout.bind();
                f.mLayout.listen(()->{
                    if(first.surface("panel")!=null){first.close();f.place(next,placement,true);}
                });
                check(f.place(first,placement,false)==null,"revoked panel still has bounds");
                check(next.surface("panel").content().width()==100,"revocation destroyed replacement");
                check(f.place(first,placement,false)==null,"revoked binding was recommitted");
            }
            """ + RuntimeSourceFixture.methods("DesktopPanelWindowController","place"), LAYOUT);
    }

    @Test public void closingLayoutCannotClearWindowsPublishedByItsListeners() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static class View {
                static final int GONE=8; int visibility; Object getParent(){return null;}
                void setVisibility(int v){visibility=v;}
            }
            static class FrameLayout extends View {void removeView(View v){}}
            static class Decoration {View view(){return null;} void close(){}}
            static class Bounds {void setEmpty(){}}
            Decoration mChildDecoration; FrameLayout mChildHost;
            View mVisiblePanel,mChildPanel,mTransientView,mOwnerFocusBeforeChild;
            boolean mVisibleRequested,mVisibleAdded,mVisibleFocusable,mChildRequested,mChildAdded,mChildFocusable,
                    mTransientRequested,mTransientAdded;
            Object mPanelPlacement,mChildPlacement,mTransientPlacement,mVisibleParams,mChildParams,mTransientParams;
            String mVisibleTitle,mChildTitle;long mTransientDurationMillis;
            final Bounds mBounds=new Bounds(),mChildBounds=new Bounds();
            ShellLayoutScope.Binding mPanelLayout,mChildLayout,mTransientLayout;
            void updateHostFocus(){} void notifyPanelVisibilityChanged(View panel,boolean visible){}
            public static void verify(){
                for(int slot=0;slot<3;slot++){
                    final int selected=slot;
                    var f=new Fixture();var scope=new ShellLayoutScope();var output=new ShellBounds(0,0,800,600);
                    scope.resize(output,output);var old=scope.bind();var replacement=scope.bind();
                    var first=new View();var next=new View();
                    var surface=new ShellSurface("panel",true,ShellSurface.Layer.OVERLAY,ShellSurface.Keyboard.NONE,
                            new ShellSurface.Placement(ShellSurface.Reference.PANEL,0,100,80,ShellSurface.Margins.NONE),
                            ShellSurface.Margins.NONE,ShellSurface.Input.CONTENT,List.of());
                    old.commit(List.of(surface));
                    f.mVisiblePanel=f.mChildPanel=f.mTransientView=first;
                    f.mPanelLayout=f.mChildLayout=f.mTransientLayout=old;
                    scope.listen(()->{
                        if(selected==0){f.mPanelLayout=replacement;f.mVisiblePanel=next;f.mVisibleRequested=true;}
                        if(selected==1){f.mChildLayout=replacement;f.mChildPanel=next;f.mChildRequested=true;}
                        if(selected==2){f.mTransientLayout=replacement;f.mTransientView=next;f.mTransientRequested=true;}
                    });
                    switch(selected){
                        case 0 -> {f.clearVisibleRequest(false);check(f.mVisiblePanel==next && f.mVisibleRequested,"lost replacement panel");}
                        case 1 -> {f.clearChildRequest();check(f.mChildPanel==next && f.mChildRequested,"lost replacement child");}
                        case 2 -> {f.clearTransientRequest();check(f.mTransientView==next && f.mTransientRequested,"lost replacement transient");}
                    }
                    check(first.visibility==View.GONE && next.visibility!=View.GONE,"changed wrong view visibility");
                }
            }
            """ + RuntimeSourceFixture.methods("DesktopPanelWindowController","clearVisibleRequest","clearChildRequest",
                    "clearTransientRequest","isRequested"), LAYOUT);
    }

    @Test public void focusRestoreBelongsToTheSamePanelRequestWithoutAPendingChild() throws Exception {
        RuntimeSourceFixture.verify("""
            static class View {
                Runnable posted;
                int restores;
                boolean isAttachedToWindow() { return true; }
                void post(Runnable callback) { posted = callback; }
                void requestFocusFromTouch() { restores++; }
            }
            View mVisiblePanel = new View();
            Object mVisibleParams = new Object();
            boolean mVisibleAdded = true, mVisibleFocusable = true, mChildRequested;
            public static void verify() {
                var host = new Fixture(); var input = host.mVisiblePanel;
                host.restoreOwnerFocus(input);
                host.mVisibleParams = new Object(); input.posted.run();
                check(input.restores == 0, "previous panel request claimed focus");
                host.restoreOwnerFocus(null);
                host.mChildRequested = true; input.posted.run();
                check(input.restores == 0, "pending child lost focus");
                host.mChildRequested = false; host.restoreOwnerFocus(null); input.posted.run();
                check(input.restores == 1, "owner not restored");
            }
            """ + RuntimeSourceFixture.methods("DesktopPanelWindowController", "restoreOwnerFocus"));
    }

    @Test public void frameForReusedViewDoesNotRestorePreviousGeometry() throws Exception {
        RuntimeSourceFixture.verify("""
            static class WindowManager { static class LayoutParams {} }
            static class View {
                Runnable frame;
                void postOnAnimation(Runnable callback) { frame = callback; }
                boolean isAttachedToWindow() { return true; }
                void invalidate() {}
            }
            static class Log { static void w(String tag, String msg, Throwable error) {} }
            static class CompatibilityDiagnostics { static void record(String id, String title, String msg, Throwable error) {} }
            static String TAG;
            WindowManager mWindowManager = new WindowManager();
            WindowManager.LayoutParams mVisibleParams, mChildParams, last;
            void updateWindow(View view, WindowManager.LayoutParams params) { last = params; }
            public static void verify() {
                var host = new Fixture(); var view = new View();
                var first = new WindowManager.LayoutParams(); var next = new WindowManager.LayoutParams();
                host.mVisibleParams = first; host.requestFrame(view, first, "first");
                host.mVisibleParams = next; view.frame.run();
                check(host.last == null, "obsolete frame restored stale geometry");
                host.requestFrame(view, next, "replacement"); view.frame.run();
                check(host.last == next, "matching window frame omitted");
            }
            """ + RuntimeSourceFixture.methods("DesktopPanelWindowController", "requestFrame"));
    }

    @Test public void retiredChildCannotDismissOrDispatchSecondaryClickToReplacement() throws Exception {
        String child = RuntimeSourceFixture.nestedClass("DesktopPanelWindowController", "ChildPanelHost")
                .replace("DesktopPanelWindowController.this", "Fixture.this");
        RuntimeSourceFixture.verify("""
            static class Context {}
            static class FrameLayout {
                Runnable queued;
                FrameLayout(Context context) {}
                void post(Runnable callback) { queued = callback; }
                public boolean dispatchTouchEvent(MotionEvent e) { return false; }
                public boolean dispatchGenericMotionEvent(MotionEvent e) { return false; }
            }
            static class Rect {
                Rect() {} Rect(Rect other) {}
                boolean contains(int x, int y) { return false; }
                void set(Rect other) {}
            }
            record MotionEvent(int action, boolean secondary) {
                static final int ACTION_DOWN=0, ACTION_UP=1, ACTION_CANCEL=3, ACTION_BUTTON_PRESS=11,
                        ACTION_BUTTON_RELEASE=12, BUTTON_SECONDARY=2;
                int getActionMasked() { return action; }
                int getButtonState() { return secondary ? 2 : 0; }
                int getActionButton() { return getButtonState(); }
                float getX(){return 0;} float getY(){return 0;}
                float getRawX(){return 5;} float getRawY(){return 6;}
            }
            interface ChildInputListener { void onSecondaryClick(float x, float y); }
            FrameLayout mChildHost;
            int hides, clicks;
            void hideChild() { hideChild(true); }
            void hideChild(boolean restore) { hides++; mChildHost = null; }
            public static void verify() {
                for (boolean secondary : new boolean[]{false,true}) {
                    var host = new Fixture();
                    var old = host.new ChildPanelHost(new Context(), new Rect(), (x,y) -> host.clicks++);
                    host.mChildHost = old;
                    old.dispatchTouchEvent(new MotionEvent(0, secondary));
                    if (secondary) old.dispatchTouchEvent(new MotionEvent(1, true));
                    Runnable dispatch = old.queued;
                    check(dispatch != null, "click not queued");
                    host.mChildHost = new FrameLayout(new Context()); dispatch.run();
                    check(host.hides == 0 && host.clicks == 0, "retired child acted on its replacement");
                    host.mChildHost = old; dispatch.run();
                    check(host.hides == 1 && host.clicks == (secondary ? 1 : 0), "live click not delivered");
                }
            }
            """ + child);
    }
}
