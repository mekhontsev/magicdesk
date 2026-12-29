package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class HostedKeyboardTargetTest {
    @Test public void physicalKeyboardSuppressesOnlyImplicitShows() throws Exception {
        RuntimeSourceFixture.verify("""
            static class RuntimeInputCoordinator {
                static boolean physical;
                static boolean hasPhysicalKeyboard() { return physical; }
            }
            static class Manager {
                static final int SHOW_IMPLICIT = 1;
                int restart, show, hide;
                void restartInput(Fixture view) { restart++; }
                void showSoftInput(Fixture view, int flags) {
                    check(flags == SHOW_IMPLICIT, "forced show");
                    show++;
                }
                void hideSoftInputFromWindow(Object token, int flags) { hide++; }
            }
            static class Connection {
                boolean retained;
                int updates;
                boolean observeGuest() { return retained; }
                boolean sameEditor() { return retained; }
                void update(Manager manager, Fixture view) { updates++; }
            }
            final Manager manager = new Manager();
            final Connection textConnection = new Connection();
            boolean editor = true;
            boolean onCheckIsTextEditor() { return editor; }
            boolean hasWindowFocus() { return true; }
            Object getWindowToken() { return this; }
            Fixture getContext() { return this; }
            Manager getSystemService(Class<Manager> type) { return manager; }
            """ + RuntimeSourceFixture.methods("HostedSurfaceView", "textInputChanged")
                    .replace("android.view.inputmethod.InputMethodManager", "Manager") + """
            public static void verify() {
                var view = new Fixture();
                var ime = view.manager;
                RuntimeInputCoordinator.physical = true;
                view.textInputChanged();
                check(ime.restart == 1 && ime.show == 0 && ime.hide == 0, "physical input lost or IME forced");
                view.textConnection.retained = true;
                view.textInputChanged();
                check(ime.restart == 1 && view.textConnection.updates == 1, "composition interrupted");
                view.textConnection.retained = false;
                view.editor = false;
                view.textInputChanged();
                check(ime.hide == 1, "editor closed without dismissing the keyboard");
                RuntimeInputCoordinator.physical = false;
                view.editor = true;
                view.textInputChanged();
                check(ime.restart == 3 && ime.show == 1 && ime.hide == 1, "touch-only automatic show lost");
            }
            """);
    }

    @Test public void admissionUsesTheFocusedTaskOnTheSelectedDisplayNotGlobalPhoneFocus() throws Exception {
        RuntimeSourceFixture.verify("""
            static class HostedKeyboardShortcuts {
                interface Target {}
                interface Host { boolean acceptsHostedShortcuts(); Target keyboardShortcuts(); }
            }
            static class Surface {
                HostedKeyboardShortcuts.Target target=new HostedKeyboardShortcuts.Target() {};
                HostedKeyboardShortcuts.Target keyboardShortcuts() { return target; }
            }
            record Display(int getDisplayId) {}
            record Component(String flattenToShortString) {}
            static class Activity {
                int task=10,display=4; boolean destroyed,finishing;
                boolean isDestroyed() { return destroyed; } boolean isFinishing() { return finishing; }
                int getTaskId() { return task; } String getPackageName() { return "app"; }
                Display getDisplay() { return new Display(display); }
                Component getComponentName() { return new Component("app/.Host"); }
            }
            static class Host extends Activity implements HostedKeyboardShortcuts.Host {
                boolean desktop=true; Surface surface=new Surface();
                public boolean acceptsHostedShortcuts() { return desktop; }
                public HostedKeyboardShortcuts.Target keyboardShortcuts() { return surface.keyboardShortcuts(); }
            }
            static class AppProfile {
                static AppProfile current(Activity a) { return new AppProfile(); }
                boolean owns(int id) { return id==0; }
            }
            static class FrameworkTaskSnapshot {
                int taskId=10,displayId=4,userId; boolean focused=true,visible=true;
                String packageName="app",topActivityName="app/.Host";
            }
            static class ShellAccess {
                static int reads; static boolean fail;
                static FrameworkTaskSnapshot task=new FrameworkTaskSnapshot();
                static FrameworkTaskSnapshot[] readTaskSnapshots(int display,int limit) throws IOException {
                    reads++; check(display==4,"queried another display");
                    if(fail) throw new IOException("unavailable");
                    return new FrameworkTaskSnapshot[]{task};
                }
                static String usefulMessage(Exception e) { return e.getMessage(); }
            }
            static class CompatibilityDiagnostics { static void record(String a,String b,String c,Exception e) {} }
            static List<java.lang.ref.WeakReference<Activity>> WINDOWS=new ArrayList<>();
            """ + RuntimeSourceFixture.methods("BuiltInWindowRegistry", "hostedKeyboardShortcuts") + """
            public static void verify() {
                check(hostedKeyboardShortcuts(4)==null && ShellAccess.reads==0,"no host queried framework");
                Host host=new Host(); WINDOWS.add(new java.lang.ref.WeakReference<>(host));
                check(hostedKeyboardShortcuts(4)==host.surface.target,"selected display's host not admitted");
                ShellAccess.task.taskId=11; check(hostedKeyboardShortcuts(4)==null,"background host admitted");
                ShellAccess.task.taskId=10; ShellAccess.task.userId=10;
                check(hostedKeyboardShortcuts(4)==null,"another profile admitted"); ShellAccess.task.userId=0;
                ShellAccess.task.focused=false; check(hostedKeyboardShortcuts(4)==null,"unknown focus guessed");
                ShellAccess.task.focused=true; ShellAccess.task.topActivityName="permission/.Dialog";
                check(hostedKeyboardShortcuts(4)==null,"permission activity bypassed");
                ShellAccess.task.topActivityName="app/.Host"; ShellAccess.task.visible=false;
                check(hostedKeyboardShortcuts(4)==null,"invisible host admitted"); ShellAccess.task.visible=true;
                host.desktop=false; int reads=ShellAccess.reads;
                check(hostedKeyboardShortcuts(4)==null && ShellAccess.reads==reads,"individual client acquired keyboard");
                host.desktop=true; host.display=0;
                check(hostedKeyboardShortcuts(4)==null && ShellAccess.reads==reads,"phone host selected");
                host.display=4; host.finishing=true;
                check(hostedKeyboardShortcuts(4)==null,"closing host admitted"); host.finishing=false;
                ShellAccess.fail=true; check(hostedKeyboardShortcuts(4)==null,"failure guessed focus");
            }
            """);
    }

    @Test public void outputFocusAndKeyboardRevocationCancelTheCapturedStream() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static class KeyEvent {
                static final int ACTION_DOWN=0,ACTION_UP=1,KEYCODE_BACK=4,KEYCODE_FORWARD=125;
                int key,scan,action,source;
                KeyEvent(int key,int scan,int action) { this.key=key; this.scan=scan; this.action=action; }
                KeyEvent(KeyEvent e) { this(e.key,e.scan,e.action); }
                int getKeyCode() { return key; } int getScanCode() { return scan; } int getAction() { return action; }
                boolean isFromSource(int mask) { return (source & mask)==mask; }
            }
            static class InputDevice { static final int SOURCE_MOUSE=0x2002, SOURCE_MOUSE_RELATIVE=0x20004; }
            static class HostedPointerInput {
            """ + RuntimeSourceFixture.methods("HostedPointerInput", "navigationKey") + """
            }
            static class HostedKeyboardShortcuts {
                interface Target { boolean key(KeyEvent event); void release(); }
            }
            static class SparseIntArray {
                TreeMap<Integer,Integer> values=new TreeMap<>();
                void put(int k,int v) { values.put(k,v); } void delete(int k) { values.remove(k); }
                int size() { return values.size(); }
                int keyAt(int i) { return new ArrayList<>(values.keySet()).get(i); }
                int valueAt(int i) { return new ArrayList<>(values.values()).get(i); }
                void clear() { values.clear(); }
                public SparseIntArray clone() { var copy = new SparseIntArray(); copy.values.putAll(values); return copy; }
            }
            static class Output {
                List<String> events=new ArrayList<>();
                void key(int k,int s,boolean down) { events.add(k+":"+s+(down?"+":"-")); }
            }
            SparseIntArray keys=new SparseIntArray(); Output output=new Output();
            long keyboardGeneration; boolean inputAllowed=true,keyboardAllowed=true,shown=true,attached=true,focused=true;
            boolean isAttachedToWindow() { return attached; } boolean isShown() { return shown; } boolean isFocused() { return focused; }
            """ + RuntimeSourceFixture.topLevelMethods("HostedSurfaceView", "keyboardShortcuts", "sendKey", "releaseHeldKeys", "releaseHeld", "mouseNavigationButton") + """
            public static void verify() {
                Fixture view=new Fixture(); var first=view.keyboardShortcuts();
                for (int source : new int[]{InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_MOUSE_RELATIVE}) {
                    for (int code : new int[]{4,125}) for (int action : new int[]{0,1}) {
                        var mouse=new KeyEvent(code,0,action); mouse.source=source;
                        check(first.key(mouse), "mouse navigation duplicate not consumed");
                    }
                }
                first.release();
                check(view.output.events.isEmpty(), "mouse navigation leaked into the keyboard stream");
                KeyEvent alt=new KeyEvent(57,56,0);
                check(first.key(alt),"Alt rejected"); alt.key=99; // Accessibility owns and recycles its event.
                first.release(); first.release();
                check(view.output.events.equals(List.of("57:56+","57:56-")),"release retained borrowed event or repeated");
                first=view.keyboardShortcuts(); check(first.key(new KeyEvent(57,56,0)),"next chord rejected");
                view.releaseHeldKeys(); Output old=view.output; view.output=new Output();
                check(!first.key(new KeyEvent(61,15,0)),"revoked chord entered new output"); first.release();
                check(view.output.events.isEmpty() && old.events.size()==4,"old lease modified replacement");
                var current=view.keyboardShortcuts(); check(current.key(new KeyEvent(113,29,0)),"current chord rejected");
                view.shown=false; check(!current.key(new KeyEvent(61,15,0)),"hidden surface accepted key");
                current.release(); check(view.output.events.equals(List.of("113:29+","113:29-")),"hidden surface retained Ctrl");
                check(view.keyboardShortcuts()==null,"hidden surface acquired keyboard"); view.shown=true;
                view.keyboardAllowed=false; check(view.keyboardShortcuts()==null,"disabled keyboard acquired");
                view.keyboardAllowed=true; view.attached=false; check(view.keyboardShortcuts()==null,"detached surface acquired");
                view.attached=true; view.focused=false; check(view.keyboardShortcuts()==null,"unfocused view acquired");
                view.focused=true;
                var failed=new IllegalStateException("lost keyboard");
                var replacement=new Output();
                var broken=new Output(){
                    void key(int key,int scan,boolean down){
                        super.key(key,scan,down);
                        if (!down) {view.output=replacement; view.releaseHeldKeys(); throw failed;}
                    }
                };
                view.output=broken; var chord=view.keyboardShortcuts();
                chord.key(new KeyEvent(57,56,0)); chord.key(new KeyEvent(113,29,0));
                try {chord.release(); throw new AssertionError("lost failure");}
                catch(IllegalStateException e){check(e==failed,"masked failure");}
                check(broken.events.equals(List.of("57:56+","113:29+","57:56-","113:29-"))
                    && replacement.events.isEmpty() && view.keys.size()==0,"release crossed output or skipped key");
            }
            """, "ResourceCleanup");
    }
}
