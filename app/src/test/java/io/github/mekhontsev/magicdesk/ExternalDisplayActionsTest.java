package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ExternalDisplayActionsTest {
    @Test public void deliveryDependsOnAnUnchangedConnectionAndExplicitAction() throws Exception {
        RuntimeSourceFixture.verify("""
            static class Build { static class VERSION { static int SDK_INT = 30; } }
            static class KeyguardManager {
                boolean isKeyguardLocked() { return locked; }
                boolean isDeviceLocked() { return locked; }
            }
            static class PowerManager { boolean isInteractive() { return true; } }
            static class Handler { void post(Runnable action) { action.run(); } }
            interface BroadcastReceiver { void onReceive(Context c, Intent i); }
            static class Intent { static String ACTION_USER_PRESENT="unlock", ACTION_SCREEN_ON="on"; }
            static class IntentFilter { IntentFilter(String action){} void addAction(String action){} }
            static class Context {
                static int RECEIVER_NOT_EXPORTED;
                Context getApplicationContext(){return this;}
                <T> T getSystemService(Class<T> type){
                    return type.cast(type == PowerManager.class ? new PowerManager() : new KeyguardManager());
                }
                void registerReceiver(BroadcastReceiver r,IntentFilter f,int flags){check(receiver==null,"duplicate");receiver=r;}
                void unregisterReceiver(BroadcastReceiver r){check(receiver==r,"unexpected unregister");receiver=null;}
                String getString(int resource,String message){return message;}
            }
            static class ShellAccess {
                static boolean isReady(){return shell;}
                static String usefulMessage(Throwable error){return error.getMessage();}
            }
            static class Toast {
                static int LENGTH_LONG;
                static Toast makeText(Context c,String m,int l){return new Toast();}
                void show(){}
            }
            static class R { static class string {static int connection_failed;} }
            static class DisplayOperations {
                interface Callback {void done(DesktopDisplayInfo[] catalog,String error);}
                static void readDisplays(Callback cb){reads.add(cb);}
            }
            static class DesktopDisplayInfo {
                String uniqueId = key;
                boolean externalOutput(){return external;}
                boolean requiresPortableDesktop;
            }
            static class DesktopDisplayCatalog {
                static DesktopDisplayInfo require(DesktopDisplayInfo[] all, int id, String expected) {
                    if(expected!=null && !key.equals(expected))throw new IllegalStateException("changed output");
                    return new DesktopDisplayInfo();
                }
            }
            static class RuntimeCapabilities {
                enum Service { DESKTOP, SHELL }
                static RuntimeCapabilities current(Context c){return new RuntimeCapabilities();}
                void require(Context c, Service service){
                    check((service==Service.SHELL)==composed, "wrong prerequisite for connection action");
                }
            }
            interface DisplayConnectionAction {
                enum Choice implements DisplayConnectionAction{NONE,RESUME,DESKTOP,PORTABLE}
                record AndroidApp(String reference) implements DisplayConnectionAction{}
                record LinuxApp(String target,String recipe) implements DisplayConnectionAction{}
                static DisplayConnectionAction read(Context c){return configured;}
            }
            static class DisplayPresentations {
                static void displayRemoved(int id){}
                static Object forOutput(int id){return busy?new Object():null;}
                static void resumeParked(Context c,DesktopDisplayInfo output,java.util.function.Consumer<Throwable> cb){
                    launches.add("resume");cb.accept(null);
                }
            }
            static class DesktopRuntimeBridge {static boolean hasWorkspace(int id){return false;}}
            static class DisplayAppLauncher {
                static void launch(Context c,String app,DesktopDisplayInfo output,java.util.function.BooleanSupplier valid,
                        java.util.function.Consumer<Throwable> cb){launches.add(app);validity=valid;}
            }
            static class LauncherEntries {
                static void open(Context c,DisplayConnectionAction.LinuxApp app,int id,String uniqueId,
                        java.util.function.BooleanSupplier valid,java.util.function.Consumer<Throwable> cb){
                    launches.add(app.target()+":"+uniqueId+":"+app.recipe());validity=valid;
                }
            }
            static boolean composed, local;
            static class BuiltInWindowRegistry { static Object composed(int id,String key){return local?key:null;} }
            enum DesktopEngine {
                SYSTEM,MAGICDESK;
                static DesktopEngine preferred(Context c){return composed?MAGICDESK:SYSTEM;}
                RuntimeCapabilities.Service service(){return this==SYSTEM?RuntimeCapabilities.Service.DESKTOP:RuntimeCapabilities.Service.SHELL;}
                void launch(Context c,DesktopDisplayInfo d,boolean portable,java.util.function.Consumer<Throwable> cb){
                    launches.add((this==MAGICDESK?"windowed-":"")+(portable?"portable":"desktop"));
                }
            }
            static class DesktopAutomationEventJournal {static void record(String a,String b,boolean c,String d){}}
            static class CompatibilityDiagnostics {static void record(String a,String b,String c,Throwable d){}}
            static boolean shell=true,locked,busy,external=true;
            static String key="monitor";
            static BroadcastReceiver receiver;
            static DisplayConnectionAction configured=DisplayConnectionAction.Choice.NONE;
            static final Queue<DisplayOperations.Callback> reads=new ArrayDeque<>();
            static final List<String> launches=new ArrayList<>();
            static java.util.function.BooleanSupplier validity;
            static void reply(){reads.remove().done(null,null);}
            """ + "static " + RuntimeSourceFixture.nestedClass("ExternalDisplayActions", "ExternalDisplayActions") + """
            public static void verify(){
                var actions=new ExternalDisplayActions(new Context(),new Handler());
                actions.added(2);
                check(reads.isEmpty(),"queried catalog while disabled");
                configured=DisplayConnectionAction.Choice.DESKTOP;
                actions.added(2);actions.added(2);reply();
                check(reads.isEmpty() && launches.equals(List.of("desktop")),"duplicated attachment");
                actions.removed(2);actions.added(2);actions.removed(2);actions.added(2);
                reply();check(launches.size()==1,"stale reply hit reused ID");
                external=false;reply();external=true;
                check(launches.size()==1,"created a desktop on a virtual output");
                locked=true;actions.added(3);reply();actions.added(4);reply();
                check(receiver!=null && launches.size()==1,"ran while locked");
                actions.removed(3);locked=false;receiver.onReceive(null,null);
                check(receiver==null && reads.size()==1,"unlock replayed a removed output");
                key="another";reply();
                check(launches.size()==1,"unlocked on a different monitor");
                configured=DisplayConnectionAction.Choice.RESUME;
                actions.added(5);configured=DisplayConnectionAction.Choice.PORTABLE;reply();
                check(launches.size()==1,"changed action applied retroactively");
                actions.added(6);busy=true;reply();busy=false;
                check(launches.size()==1,"replaced a manual presentation");
                actions.added(7);reply();
                configured=DisplayConnectionAction.Choice.RESUME;actions.added(8);reply();
                configured=new DisplayConnectionAction.AndroidApp("app");actions.added(9);reply();
                check(validity.getAsBoolean(),"cancelled a live launcher");actions.removed(9);
                check(!validity.getAsBoolean(),"retained launcher after disconnect");
                configured=new DisplayConnectionAction.LinuxApp("Plasma","approved");actions.added(10);reply();
                check(launches.equals(List.of("desktop","portable","resume","app","Plasma:another:approved")),
                    "choice did not reach its owner: "+launches);
                locked=true;
                check(!validity.getAsBoolean(),"launched while locked after catalog resolution");
                locked=false;configured=DisplayConnectionAction.Choice.NONE;
                check(!validity.getAsBoolean(),"disabling the action did not cancel a pending launch");
                configured=DisplayConnectionAction.Choice.DESKTOP;
                composed=true;local=true;actions.added(13);reply();local=false;
                actions.added(14);reply();
                check(launches.size()==6 && launches.get(5).equals("windowed-desktop"),"changed a live desktop or ignored engine");
                locked=true;actions.added(11);reply();actions.added(12);actions.stop();reply();
                locked=false;configured=new DisplayConnectionAction.LinuxApp("Plasma","approved");
                check(receiver==null && !validity.getAsBoolean() && launches.size()==6,"work survived service stop");
            }
            """);
    }
}
