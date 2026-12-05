package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopPointerInjectorTest {
    @Test public void mouseUsesOneDeviceUntilTheLastRelease() throws Exception {
        verify("""
                Point start = new Point(2, 3), end = new Point(10, 11);
                DesktopPointerInjector.injectClickAt(9, start, 2);
                check(events.equals(List.of("0:2:0", "11:2:2", "12:0:2", "1:0:0")), "secondary click " + events);
                check(devices.equals(Collections.nCopies(4, 1)), "device changed inside click " + devices);
                events.clear(); devices.clear();
                DesktopPointerInjector.injectMouseDrag(9, start, end, 7);
                check(devices.equals(Collections.nCopies(12, 2)), "device changed inside drag " + devices);
                check(SystemClock.now == 7, "short drag lost its duration");
                check(recycled == 16, "unrecycled event");
                """);
    }

    @Test public void interruptedMouseStreamIsCancelledWithoutCompletingClickOrDrop() throws Exception {
        verify("""
                for (int stage : List.of(0, 11, 12, 2)) {
                    failAction = stage; events.clear(); devices.clear();
                    try {
                        DesktopPointerInjector.injectMouseDrag(9, new Point(1,2), new Point(9,10), 0);
                        throw new AssertionError("missing failure");
                    } catch (IllegalStateException error) { check(error == rejected, "original error lost"); }
                    check(events.get(events.size()-1).equals("3:0:0") && !events.contains("1:0:0"), "completed failed drag " + events);
                    check(new HashSet<>(devices).size()==1, "cancel on different device");
                }
                events.clear(); failAction = 11; failCancel = true;
                try { DesktopPointerInjector.injectClickAt(9, new Point(1,2), 1); throw new AssertionError("accepted"); }
                catch (IllegalStateException error) {
                    check(error == rejected && List.of(error.getSuppressed()).contains(cleanup), "cleanup masked rejection");
                }
                check(events.equals(List.of("0:1:0","11:1:1","3:0:0")), "cancel count " + events);
                """);
    }

    @Test public void syntheticTouchCancelsUncertainDownButDoesNotRetryUp() throws Exception {
        verify("""
                for (int stage : List.of(0, 1)) {
                    failAction=stage; events.clear(); devices.clear();
                    try { DesktopPointerInjector.injectSyntheticTouchLongPress(9,new Point(3,4),0); throw new AssertionError("accepted"); }
                    catch (IllegalStateException error) { check(error==rejected, "wrong failure"); }
                    check(events.equals(List.of("0:0:0", stage==0?"3:0:0":"1:0:0")), "touch " + events);
                    check(devices.equals(List.of(-1,-1)) && scans==0,"touch used physical input");
                }
                """);
    }

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static final List<String> events = new ArrayList<>();
            static final List<Integer> devices = new ArrayList<>();
            static final IllegalStateException rejected=new IllegalStateException("injection"), cleanup=new IllegalStateException("cleanup");
            static int scans, recycled, failAction=-1; static boolean failCancel;
            static class Point { final int x,y; Point(int x,int y){this.x=x; this.y=y;} }
            static class SystemClock { static long now; static long uptimeMillis(){return now;} }
            static class RuntimeDelays { enum Reason{INPUT_GESTURE} static void pause(Reason reason,long n){SystemClock.now+=n;} }
            static class KeyCharacterMap { static final int VIRTUAL_KEYBOARD=-1; }
            static class InputDevice {
                static final int SOURCE_MOUSE=8194,SOURCE_TOUCHSCREEN=4098;
                static int[] getDeviceIds(){return new int[]{++scans};}
                static InputDevice getDevice(int id){return new InputDevice();}
                boolean supportsSource(int source){return source==SOURCE_MOUSE;}
            }
            static class InputEvent {}
            static class MotionEvent extends InputEvent {
                static final int TOOL_TYPE_MOUSE=3,TOOL_TYPE_FINGER=1, BUTTON_PRIMARY=1,BUTTON_SECONDARY=2;
                static final int ACTION_DOWN=0,ACTION_UP=1,ACTION_MOVE=2,ACTION_CANCEL=3,ACTION_HOVER_MOVE=7,
                    ACTION_BUTTON_PRESS=11,ACTION_BUTTON_RELEASE=12;
                static class PointerProperties { int id,toolType; }
                static class PointerCoords { float x,y,pressure,size; }
                int action,state,button,device;
                static MotionEvent obtain(long down,long time,int action,int count,PointerProperties[] props,PointerCoords[] coords,
                        int meta,int state,float xp,float yp,int device,int edge,int source,int flags) {
                    MotionEvent e=new MotionEvent();e.action=action;e.state=state;e.device=device;return e;
                }
                void recycle(){recycled++;}
            }
            static class FrameworkRuntime {
                static FrameworkRuntime current(){return new FrameworkRuntime();}
                FrameworkInputInjectionApi inputInjection() throws ReflectiveOperationException{return new FrameworkInputInjectionApi();}
            }
            static class FrameworkInputInjectionApi {
                void actionButton(MotionEvent e,int button){e.button=button;}
                void inject(int display,InputEvent input,int mode) throws ReflectiveOperationException {
                    MotionEvent e=(MotionEvent)input;
                    check(display==9 && mode==1,"wrong display or mode");
                    events.add(e.action+":"+e.state+":"+e.button);devices.add(e.device);
                    if(e.action==failAction) throw rejected;
                    if(e.action==3 && failCancel) throw cleanup;
                }
            }
            """ + "static " + RuntimeSourceFixture.nestedClass("DesktopPointerInjector","DesktopPointerInjector")
                        + "public static void verify() throws Exception {" + scenario + "}", "ResourceCleanup");
    }
}
