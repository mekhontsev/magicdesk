package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopObserverRetirementTest {
    private static final String FIXTURE = """
            interface Consumer<T> extends java.util.function.Consumer<T> {}
            static class Context {}
            static class Handler {
                boolean post(Runnable r){r.run();return true;}
            }
            static class DesktopWorkspaceRuntime {
                int displayId; boolean isClosed(){return false;}
            }
            static class Target {int workspaceDisplayId;}
            record DesktopSessionSnapshot(Target target, int hostTaskId) {
                boolean hasHost(){return hostTaskId>=0;}
            }
            static class DesktopRuntimeBridge {
                static DesktopSessionSnapshot getSessionSnapshot(int id){return new DesktopSessionSnapshot(null,-1);}
                static DesktopWorkspaceRuntime getWorkspaceRuntime(int id){return null;}
                static boolean isDesktopReadyOnDisplay(int id){return false;}
                static boolean hasWorkspace(int id){return false;}
            }
            interface DesktopTaskRuntime {}
            interface DesktopTaskParkingRuntime {}
            interface Snapshot {void report(int id,int state,int area,boolean ready,int owned,int bounds);}
            static class DesktopTaskController implements DesktopTaskRuntime {
                final int display; final Runnable changed; final Snapshot snapshot;
                CompletableFuture<Void> drained; boolean destroyed;
                DesktopTaskController(int display,Context context,Handler handler,Runnable changed,Snapshot snapshot){
                    this.display=display; this.changed=changed; this.snapshot=snapshot;
                }
                void observe(int state){snapshot.report(display,state,0,true,0,0);}
                void start(int id){}
                void stop(){}
                void setTaskWatcherEnabled(boolean active){}
                CompletableFuture<Void> destroy(){destroyed=true;return drained=new CompletableFuture<>();}
            }
            static class DesktopTaskParkingController implements DesktopTaskParkingRuntime {
                Map<Integer,Integer> observations=new HashMap<>();
                void observe(int id,int state,int area,boolean ready,int owned,int bounds){observations.put(id,state);}
                void retire(int id){observations.remove(id);}
                void clear(){observations.clear();}
                void restoreWhenReady(Target t){}
                boolean isWorkspacePrepared(DesktopSessionSnapshot session){return true;}
            }
            """;

    @Test public void pendingShutdownCannotRetireNewObserversOnReusedDisplays() throws Exception {
        verify("""
                var c=f.new RuntimeDesktopTaskCoordinator(new Context(),new Handler(),
                        ()->changed[0]++,ignored->{});
                c.prepare(4); c.prepare(9);
                var a=(DesktopTaskController)c.operations(4);
                var b=(DesktopTaskController)c.operations(9);
                var parking=(DesktopTaskParkingController)c.parking();
                a.observe(1); b.observe(2);
                c.releaseSession().thenRun(()->closed[0]++);
                check(closed[0]==0,"shutdown skipped pending observers");
                check(parking.observations.isEmpty() && a.drained!=null && b.drained!=null,
                        "unrelated display kept live until another observer released");
                c.prepare(4); c.prepare(9);
                ((DesktopTaskController)c.operations(4)).observe(3);
                ((DesktopTaskController)c.operations(9)).observe(4);
                a.observe(10); b.observe(20); a.changed.run(); b.changed.run();
                check(parking.observations.equals(Map.of(4,3,9,4)) && changed[0]==0,
                        "retired observer published into new sessions");
                b.drained.complete(null);
                check(closed[0]==0 && parking.observations.equals(Map.of(4,3,9,4)),
                        "release of a different observer retired a replacement display");
                a.drained.complete(null);
                check(closed[0]==1 && a.destroyed && b.destroyed,"shutdown did not join both observers");
                ((DesktopTaskController)c.operations(4)).changed.run();
                check(changed[0]==1,"replacement notifications were lost");
                """);
    }

    @Test public void workspaceAndPreparationReleaseDetachOnlyTheirOwnDisplay() throws Exception {
        verify("""
                for (boolean failedPreparation: List.of(false,true)) {
                    var c=f.new RuntimeDesktopTaskCoordinator(new Context(),new Handler(),
                            ()->changed[0]++,ignored->{});
                    c.prepare(4); c.prepare(9);
                    var old=(DesktopTaskController)c.operations(4);
                    var peer=(DesktopTaskController)c.operations(9);
                    var parking=(DesktopTaskParkingController)c.parking();
                    old.observe(1); peer.observe(2);
                    var workspace=new DesktopWorkspaceRuntime(); workspace.displayId=4;
                    var first=failedPreparation ? c.releaseFailedPreparation(4) : c.releaseWorkspace(workspace);
                    first.thenRun(()->closed[0]++);
                    var duplicate=failedPreparation ? c.releaseFailedPreparation(4) : c.releaseWorkspace(workspace);
                    check(!duplicate.isDone(),"duplicate detached close returned early");
                    c.prepare(4);
                    ((DesktopTaskController)c.operations(4)).observe(3);
                    if(!failedPreparation)check(c.releaseWorkspace(workspace)==first,
                            "old workspace retired newly prepared controller");
                    peer.changed.run(); old.changed.run(); old.observe(100);
                    old.drained.complete(null);duplicate.join();
                    check(parking.observations.equals(Map.of(4,3,9,2)) && !peer.destroyed,
                            "old display affected new observer or peer");
                    c.destroy();
                    peer.observe(100); peer.changed.run();
                    check(parking.observations.isEmpty(),"destroyed coordinator accepted an observation");
                }
                check(changed[0]==2 && closed[0]==2,"wrong callback ownership");
                """);
    }

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", FIXTURE
                + RuntimeSourceFixture.nestedClass("RuntimeDesktopTaskCoordinator","RuntimeDesktopTaskCoordinator")
                + "public static void verify(){var f=new Fixture();int[] closed={0},changed={0};"
                + scenario + "}", "ResourceCleanup");
    }

    @Test public void globalShutdownJoinsAnAlreadyDetachedWorkspaceAndKeepsItsFailure() throws Exception {
        verify("""
                var c=f.new RuntimeDesktopTaskCoordinator(new Context(),new Handler(),()->{},ignored->{});
                c.prepare(4); var old=(DesktopTaskController)c.operations(4);
                var workspace=new DesktopWorkspaceRuntime();workspace.displayId=4;
                var first=c.releaseWorkspace(workspace);
                var stopping=c.releaseSession();var destruction=c.destroy();var duplicate=c.destroy();
                check(!first.isDone() && !stopping.isDone() && !destruction.isDone() && !duplicate.isDone(),
                        "empty active registry skipped retiring observer");
                var error=new IllegalArgumentException("close");
                old.drained.completeExceptionally(error);
                for(var receipt:List.of(first,stopping,destruction,duplicate)){
                    try{receipt.join();throw new AssertionError("observer failure reported as success");}
                    catch(CompletionException expected){check(expected.getCause()==error,"lost cause");}
                }
                """);
    }
}
