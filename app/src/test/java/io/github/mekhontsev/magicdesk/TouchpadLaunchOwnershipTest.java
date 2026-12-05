package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class TouchpadLaunchOwnershipTest {
    @Test public void idleRequestDoesNotCallShellUnderWatcherLock() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static final String TAG="test";
                static class Log {static void w(String tag,String message,Exception failure){}}
                int task=73;
                List<Integer> writes=new ArrayList<>();
                class ShellTaskObserverHandle {
                    boolean isClosed(){return false;}
                    final PhoneTouchpadPreservation phoneTouchpad=new PhoneTouchpadPreservation(()->task,id->{
                        check(!Thread.holdsLock(Fixture.this),"Binder called under watcher lifecycle lock");
                        writes.add(id);
                    });
                }
                ShellTaskObserverHandle mHandle=new ShellTaskObserverHandle();
                public static void verify() throws Exception {
                    var watcher=new Fixture();
                    watcher.syncPhoneTouchpadRequest();
                    check(watcher.writes.isEmpty(),"idle observation reached Shell");
                    try (var scope=watcher.preservePhoneTouchpad()) {
                        watcher.task=81;
                        watcher.syncPhoneTouchpadRequest();
                    }
                    check(watcher.writes.equals(List.of(73,81,-1)),"active scope missed a task change");
                }
                """ + RuntimeSourceFixture.methods("DesktopTaskWatcher","syncPhoneTouchpadRequest",
                        "preservePhoneTouchpad","currentHandle"), "PhoneTouchpadPreservation");
    }

    @Test public void reroutingReleasesOnlyTheCapturedObserverAndNeverReopensAnotherDisplay() throws Exception {
        RuntimeSourceFixture.verify("""
                static class DesktopOperations {
                    static int restored;
                    static boolean isTouchpadVisible() { return true; }
                    static void restoreTouchpadIfMissing() { restored++; }
                    static void restoreTouchpadIfMissing(int id) { if (id == MagicDeskRuntime.display) restored++; }
                }
                static class MagicDeskRuntime {
                    static int display = 7;
                    static Map<Integer,Integer> leases = new HashMap<>();
                    static int inputDisplayId() { return display; }
                    static java.io.Closeable preservePhoneTouchpad(int id) {
                        leases.merge(id, 1, Integer::sum);
                        return () -> leases.merge(id, -1, Integer::sum);
                    }
                    static void beginExplicitWindowedLaunch(int d, int t) {}
                    static void noteManualFreeformTransition(int d, int t) {}
                }
                static class Log { static void w(String tag, String message, Exception error) {} }
                public static void verify() {
                    var old = WindowedTaskLaunchLease.acquire(7);
                    MagicDeskRuntime.display = 8;
                    var current = WindowedTaskLaunchLease.acquire(8);
                    old.close(); old.close();
                    check(MagicDeskRuntime.leases.get(7) == 0 && MagicDeskRuntime.leases.get(8) == 1,
                            "routed cleanup did not release the original owner");
                    check(DesktopOperations.restored == 0, "restored a different display");
                    current.close();
                    check(MagicDeskRuntime.leases.get(8) == 0 && DesktopOperations.restored == 1,
                            "current owner not restored");
                }
                """ + "static " + RuntimeSourceFixture.nestedClass("WindowedTaskLaunchLease", "WindowedTaskLaunchLease")
                        .replace("android.util.Log.", "Log."));
    }

    @Test public void nestedReservationsReleaseTheSameObserverOnlyAfterTheLastOwner() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class ITaskObserverCallback {}
                static class IShellCommandService {
                    List<Integer> writes=new ArrayList<>();
                    void setPhoneTouchpadTask(ITaskObserverCallback callback,int id) {writes.add(id);}
                }
                static class ShellObserverRegistration {boolean closed;boolean isClosed(){return closed;}}
                static class MagicDeskTouchpadActivity {static int requestedTaskId(int d){return d==7 ? 73 : -1;}}
                static class ShellTaskObserverHandle {
                    final PhoneTouchpadPreservation phoneTouchpad;
                    final ITaskObserverCallback mCallback;
                    final IShellCommandService mService;
                    final ShellObserverRegistration mRegistration;
                    void callService(Runnable command) { command.run(); }
                """ + RuntimeSourceFixture.topLevelMethods("ShellTaskObserverHandle", "<init>","isClosed") + """
                }
                public static void verify() throws Exception {
                    var registration=new ShellObserverRegistration();
                    var handle=new ShellTaskObserverHandle(new IShellCommandService(), new ITaskObserverCallback(),
                            registration, 7);
                    var a=handle.phoneTouchpad.acquire(); var b=handle.phoneTouchpad.acquire();
                    b.close(); b.close();
                    check(handle.mService.writes.equals(List.of(73)), "nested release disabled a live reservation");
                    a.close(); a.close();
                    check(handle.mService.writes.equals(List.of(73,-1)), "first and last owner did not bracket preservation");
                    var c=handle.phoneTouchpad.acquire(); registration.closed=true; c.close();
                    check(handle.mService.writes.equals(List.of(73,-1,73)), "retired observer received late command");
                }
                """, "PhoneTouchpadPreservation");
    }

    @Test public void retargetOrStopEndsTheGestureBeforeTheDisplayChanges() throws Exception {
        final String source = "MagicDeskTouchpadActivity";
        RuntimeSourceFixture.assertOrder(RuntimeSourceFixture.methods(source, "updateTargetDisplay"),
                "cancelPointerGesture();", "mTargetDisplayId = targetDisplayId");
        RuntimeSourceFixture.assertOrder(RuntimeSourceFixture.methods(source, "onStop"),
                "cancelPointerGesture();", "mTouchSurface.dismiss();");
        RuntimeSourceFixture.verify("""
                static class MotionEvent {
                    static final int ACTION_DOWN=0,ACTION_UP=1,ACTION_MOVE=2,ACTION_CANCEL=3,
                            ACTION_POINTER_DOWN=5,ACTION_POINTER_UP=6,BUTTON_PRIMARY=1,BUTTON_SECONDARY=2;
                    int action; MotionEvent(int a) { action=a; }
                    static MotionEvent obtain(long d,long t,int a,float x,float y,int s) { return new MotionEvent(a); }
                    int getActionMasked(){return action;} float getX(){return 0;} float getY(){return 0;}
                    void recycle(){} int getPointerCount(){return 1;}
                }
                static class Clock { static long uptimeMillis(){return 1;} }
                static final List<Integer> releases=new ArrayList<>();
                static class MagicDeskRuntime {
                    static void setPointerButtonPressed(int id,int button,boolean pressed) { releases.add(id); }
                }
                static class Detector { List<Integer> seen=new ArrayList<>();
                    void onTouchEvent(MotionEvent e) {seen.add(e.action);} }
                static class View { public boolean onTouchEvent(MotionEvent e){return false;} }
                static class Surface extends View {
                    int mTargetDisplayId=7, clicks, moves;
                    float mLastX,mLastY,mPendingScroll,mPendingDragX,mPendingDragY,mTravel,mTouchSlop=4;
                    boolean mGestureActive,mPointerDragActive,mUsedTwoFingers,mScrolling,mLongPressHandled;
                    Detector mGestureDetector=new Detector();
                    float averageX(MotionEvent e){return 0;} float averageY(MotionEvent e){return 0;}
                    void handleMove(MotionEvent e){moves++;} void stopPointerMotion(){}
                    void click(int b){clicks++;} void performClick(){clicks++;}
                """ + RuntimeSourceFixture.methods(source, "onTouchEvent", "cancelGesture", "finishPointerDrag", "resetGesture")
                        .replace("android.os.SystemClock.", "Clock.") + """
                }
                public static void verify() {
                    Surface s=new Surface();
                    s.onTouchEvent(new MotionEvent(0)); s.mPointerDragActive=true;
                    s.cancelGesture(); s.mTargetDisplayId=8; s.cancelGesture();
                    s.onTouchEvent(new MotionEvent(2)); s.onTouchEvent(new MotionEvent(1));
                    check(releases.equals(List.of(7)), "drag was not released once on its original display");
                    check(s.clicks==0 && s.moves==0 && s.mGestureDetector.seen.equals(List.of(0,3)),
                            "old event sequence reached the new route");
                    s.onTouchEvent(new MotionEvent(0)); s.onTouchEvent(new MotionEvent(1));
                    check(s.clicks==1, "new gesture rejected");
                }
                """);
    }

    @Test public void releasedTouchpadCannotStealFocusEvenDuringLaunch() throws Exception {
        RuntimeSourceFixture.verify("""
                boolean mClosed,mRestoringPhoneTouchpad;
                int mPhoneTouchpadTaskId=-1; Object mService=new Object();
                static final String TAG="test";
                static class Display { static final int DEFAULT_DISPLAY=0; }
                static class TaskWindowingCommand {
                    static int focused;
                    static void focusFullscreenTask(Object service,int d,int t) throws ReflectiveOperationException {
                        check(d==0 && t==73,"wrong focus"); focused++;
                    }
                }
                static class Log { static void i(String t,String m){} static void w(String t,String m,Exception failure){} }
                public static void verify() {
                    Fixture f=new Fixture();
                    f.setPhoneTouchpadTask(73); f.setPhoneTouchpadTask(-1);
                    f.preservePhoneTouchpad(19);
                    check(TaskWindowingCommand.focused==0,"preservation revived a released touchpad");
                    f.setPhoneTouchpadTask(73); f.preservePhoneTouchpad(73);
                    check(TaskWindowingCommand.focused==0,"focused the touchpad over itself");
                    f.preservePhoneTouchpad(19);
                    check(TaskWindowingCommand.focused==1 && !f.mRestoringPhoneTouchpad,"requested touchpad not restored");
                }
                """ + RuntimeSourceFixture.methods("ShellTaskObserver", "preservePhoneTouchpad", "setPhoneTouchpadTask"));
    }
}
