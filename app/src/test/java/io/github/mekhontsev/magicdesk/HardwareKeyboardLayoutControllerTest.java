package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class HardwareKeyboardLayoutControllerTest {
    @Test public void refreshCoalescesQueuedWorkWithoutDroppingAnInFlightChange() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static ArrayDeque<Runnable> work = new ArrayDeque<>(), ui = new ArrayDeque<>();
            static class Looper { static Looper getMainLooper(){ return null; } }
            static class Handler { Handler(Looper l){} void post(Runnable r){ui.add(r);} }
            static class Log { static void w(String tag,String message,Throwable error){} }
            static class DesktopOperations { static void executeSerialized(Runnable r){work.add(r);} }
            static class UiSubscriptions { static class Scope {
                Runnable stop; void acquire(Runnable start,Runnable end){start.run();stop=end;}
            } }
            record HardwareKeyboardLayouts() { record Selection(String descriptor,String code,String name) {
                static final Selection NONE=new Selection("","","");
            } }
            static class ShellAccess {
                static int reads; static boolean fail; static Runnable duringRead;
                static HardwareKeyboardLayouts.Selection next=new HardwareKeyboardLayouts.Selection("de","DE","German");
                static boolean isReady(){return true;}
                static HardwareKeyboardLayouts getHardwareKeyboardLayouts() throws IOException {return null;}
                static HardwareKeyboardLayouts.Selection updateHardwareKeyboardLayout(String m,String d) throws IOException {
                    reads++; var event=duringRead; duringRead=null; if(event!=null)event.run();
                    if(fail)throw new IOException("unavailable"); return next;
                }
            }
            """ + "static " + RuntimeSourceFixture.nestedClass("HardwareKeyboardLayoutController", "HardwareKeyboardLayoutController")
                    .replace("AtomicBoolean", "java.util.concurrent.atomic.AtomicBoolean") + """
            public static void verify() {
                var scope=new UiSubscriptions.Scope();int[] changes={0};
                HardwareKeyboardLayoutController.observe(scope,()->changes[0]++);
                ShellAccess.duringRead=()->{HardwareKeyboardLayoutController.refresh();HardwareKeyboardLayoutController.refresh();};
                HardwareKeyboardLayoutController.refresh();HardwareKeyboardLayoutController.refresh();
                check(work.size()==1,"duplicate queued refresh");
                work.remove().run();
                check(work.size()==1,"lost change during read");
                work.remove().run();while(!ui.isEmpty())ui.remove().run();
                check(ShellAccess.reads==2 && changes[0]==1 && HardwareKeyboardLayoutController.current().code().equals("DE"),
                      "equal snapshots notified twice, or no current selection");
                ShellAccess.fail=true;HardwareKeyboardLayoutController.refresh();work.remove().run();ui.remove().run();
                check(changes[0]==2 && HardwareKeyboardLayoutController.current().code().isEmpty(),"stale failed snapshot");
                ShellAccess.fail=false;ShellAccess.next=HardwareKeyboardLayouts.Selection.NONE;
                Throwable[] failure={null};
                HardwareKeyboardLayoutController.select("de",error->failure[0]=error);work.remove().run();ui.remove().run();
                check(failure[0]!=null && changes[0]==2,"disconnected keyboard acknowledged selection");
                scope.stop.run();ShellAccess.next=new HardwareKeyboardLayouts.Selection("en","EN","English");
                HardwareKeyboardLayoutController.toggle();work.remove().run();ui.remove().run();
                check(changes[0]==2 && HardwareKeyboardLayoutController.current().code().equals("EN"),"detached panel notified");
            }
            """, "ShellChangeListeners", "ResourceCleanup");
    }
}
