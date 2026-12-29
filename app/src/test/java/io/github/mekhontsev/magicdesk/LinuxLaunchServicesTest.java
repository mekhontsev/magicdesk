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
                static class GraphicalPreferences {
                    static boolean venus(Context context) {
                        check(context!=null,"non-routed launch checked Venus");
                        return true;
                    }
                }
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
                static class ExecutorEndpointBroker extends Lease {
                    Object factory = new Object();
                    ExecutorEndpointBroker(Context ctx,CommandExecution cmd, java.util.function.Consumer<Throwable> failed)
                            throws IOException {super("broker");}
                }
                static class AndroidWindow { record Link(int taskId) {} }
                static class AndroidWindowService extends Lease {
                    List<AndroidWindow.Link> links() { return List.of(new AndroidWindow.Link(17)); }
                    AndroidWindowService(Context ctx,int uid,Object factory,String id,GraphicalProtocol p)
                            throws IOException {super("windows");}
                }
                static class LinuxAutomationLaunch extends Lease {
                    LinuxAutomationLaunch(Context ctx,int uid,Object factory,String id,String env) throws IOException {
                        super("automation"); if(reject) throw failure;
                    }
                }
                static class CompatibilityDiagnostics { static void record(String code,String msg,String detail,Throwable e){} }
                static class ShellAccess { static String usefulMessage(Throwable e){return e.getMessage();} }
                static class LinuxAutomationEnvironment { static String command(String cmd,String shell){return cmd;} }
                static class AndroidWindowEnvironment { static String nativeMenu(String path){return "menu:" + path;} }
                """ + "static " + RuntimeSourceFixture.nestedClass("LinuxLaunchServices", "LinuxLaunchServices") + """
                public static void verify() throws Exception {
                    var cmd=new CommandExecution();
                    try { LinuxLaunchServices.prepare(null,cmd,"id","",GraphicalProtocol.X11,false,false); throw new AssertionError("accepted"); }
                    catch(RuntimeException expected) {check(expected==failure,"launch error masked");}
                    check(events.equals(List.of("broker","gamepad","audio")), "partial startup leaked " + events);
                    check(failure.getSuppressed().length==1, "cleanup error lost");
                    events.clear(); reject=false;
                    for (var protocol : GraphicalProtocol.values()) {
                        var services=LinuxLaunchServices.prepare(new Context(),cmd,"id","",protocol,true,true);
                        check(services.exports("/runtime").endsWith("menu:/runtime"),"missing native menu");
                        check(LinuxLaunchServices.links(services).get(0).taskId() == 17, "missing window link");
                        try { services.close(); throw new AssertionError("release error lost"); }
                        catch(IllegalStateException expected){check(expected.getMessage().equals("gamepad"),"release cause");}
                        services.close();
                        check(events.equals(List.of("venus","windows","automation","broker","gamepad","audio")),
                                protocol + " incomplete or duplicate release " + events);
                        events.clear();
                    }
                    var early=LinuxLaunchServices.prepare(null,cmd,"id","",GraphicalProtocol.X11,false,false);
                    check(early.exports("/runtime").equals(early.exports()),"menu without a desktop");
                    check(LinuxLaunchServices.links(early).isEmpty(), "link without a desktop");
                    var handle=early.start(done->{
                        done.complete(0,"out",null);
                        return () -> events.add("late-server");
                    },(code,text,error)->{
                        check(code==-1 && error.getMessage().equals("gamepad") && text.equals("out"),"lost completion");
                        events.add("done");
                    });
                    handle.close();
                    check(events.equals(List.of("automation","broker","gamepad","audio","done","late-server")), "early exit " + events);
                    events.clear();
                    var broken=LinuxLaunchServices.prepare(null,cmd,"id","",GraphicalProtocol.X11,false,false);
                    var primary=new IOException("spawn");
                    try {broken.start(done->{throw primary;},(code,text,error)->{throw new AssertionError("not started");});
                        throw new AssertionError("accepted");}
                    catch(IOException ex){check(ex==primary && ex.getSuppressed().length==1,"lost startup failure");}
                    check(events.equals(List.of("automation","broker","gamepad","audio")),"failed spawn leaked services");
                }
                """, "OperationResources", "ResourceCleanup");
    }
}
