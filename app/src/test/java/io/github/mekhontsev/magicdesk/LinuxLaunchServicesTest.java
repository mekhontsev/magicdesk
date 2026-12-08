package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class LinuxLaunchServicesTest {
    @Test public void partialPreparationAndFailingReleaseDoNotLeakEarlierServices() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static final List<String> events=new ArrayList<>();
                static boolean reject=true;
                static final RuntimeException failure=new IllegalStateException("automation unavailable");
                static class Context {}
                enum GraphicalProtocol { X11, WAYLAND }
                static class CommandExecution { int uid; interface Completion { void complete(int code,String text,Throwable error); } }
                static class GraphicalPreferences { static boolean venus(Context context){ throw new AssertionError("non-routed launch checked Venus"); } }
                static class VenusSession extends Lease {
                    VenusSession(){super("venus");}
                    static VenusSession start(Context c,CommandExecution executor) throws IOException {return new VenusSession();}
                    CommandExecution.Completion observe(CommandExecution.Completion c){return c;}
                }
                static class Lease implements Closeable {
                    final String name; Lease(String name){this.name=name;}
                    public void close(){events.add(name); if(name.equals("gamepad")) throw new IllegalStateException(name);}
                    String exports(){return "";}
                }
                static class LinuxAudio extends Lease {
                    LinuxAudio(){super("audio");}
                    static LinuxAudio prepare(Context ctx,CommandExecution cmd){return new LinuxAudio();}
                }
                static class LinuxGamepads extends Lease {
                    LinuxGamepads(){super("gamepad");}
                    static LinuxGamepads prepare(Context ctx,CommandExecution cmd) throws IOException {return new LinuxGamepads();}
                }
                static class LinuxAutomationLaunch extends Lease {
                    LinuxAutomationLaunch(Context ctx,CommandExecution cmd,String id,String env) throws IOException {
                        super("automation"); if(reject) throw failure;
                    }
                }
                static class CompatibilityDiagnostics { static void record(String code,String msg,String detail,Throwable e){} }
                static class ShellAccess { static String usefulMessage(Throwable e){return e.getMessage();} }
                static class LinuxAutomationEnvironment { static String command(String cmd,String shell){return cmd;} }
                """ + "static " + RuntimeSourceFixture.nestedClass("LinuxLaunchServices", "LinuxLaunchServices") + """
                public static void verify() throws Exception {
                    try { LinuxLaunchServices.prepare(null,null,"id","",null); throw new AssertionError("accepted"); }
                    catch(RuntimeException expected) {check(expected==failure,"launch error masked");}
                    check(events.equals(List.of("gamepad","audio")), "partial startup leaked " + events);
                    check(failure.getSuppressed().length==1, "cleanup error lost");
                    events.clear(); reject=false;
                    var services=LinuxLaunchServices.prepare(null,null,"id","",GraphicalProtocol.WAYLAND);
                    try { services.close(); throw new AssertionError("release error lost"); }
                    catch(IllegalStateException expected){check(expected.getMessage().equals("gamepad"),"release cause");}
                    services.close();
                    check(events.equals(List.of("automation","gamepad","audio")), "incomplete or duplicate release " + events);
                    events.clear();
                    var early=LinuxLaunchServices.prepare(null,null,"id","",null);
                    var handle=early.start(done->{
                        done.complete(0,"out",null);
                        return () -> events.add("late-server");
                    },(code,text,error)->{
                        check(code==-1 && error.getMessage().equals("gamepad") && text.equals("out"),"lost completion");
                        events.add("done");
                    });
                    handle.close();
                    check(events.equals(List.of("automation","gamepad","audio","done","late-server")), "early exit " + events);
                    events.clear();
                    var broken=LinuxLaunchServices.prepare(null,null,"id","",null);
                    var primary=new IOException("spawn");
                    try {broken.start(done->{throw primary;},(code,text,error)->{throw new AssertionError("not started");});
                        throw new AssertionError("accepted");}
                    catch(IOException ex){check(ex==primary && ex.getSuppressed().length==1,"lost startup failure");}
                    check(events.equals(List.of("automation","gamepad","audio")),"failed spawn leaked services");
                }
                """, "OperationResources", "ResourceCleanup");
    }
}
