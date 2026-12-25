package io.github.mekhontsev.magicdesk;

import java.nio.file.Path;
import org.junit.Test;

public final class IndependentEnvironmentLifecycleTest {
    @Test public void ptyOutputBorrowsBufferUntilConsumedWithoutRefreshingSessionState() throws Exception {
        String source=Path.of("../guest-template/src/main/java/io/github/mekhontsev/magicdesk/guestapp/EnvironmentService.java")
                .toAbsolutePath().normalize().toString();
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                RuntimeSourceFixture.methods(source,"deliverOutput") + """
                static class Main {
                    final BlockingQueue<Runnable> queue=new LinkedBlockingQueue<>();
                    boolean stopped;
                    boolean post(Runnable work) { return !stopped && queue.add(work); }
                    void consume() throws Exception {
                        var work=queue.poll(5,TimeUnit.SECONDS); check(work!=null,"no output delivered"); work.run();
                    }
                }
                final Main main=new Main();
                boolean closed;
                final byte[] buffer={42,0};
                final List<Byte> captured=new ArrayList<>();
                final class Emulator {
                    void append(byte[] data,int count) {
                        check(data==buffer && count==1,"not the borrowed output slice");
                        captured.add(data[0]);
                    }
                }
                final Emulator emulator=new Emulator();
                final class Observer { int frames; void screenChanged() { frames++; } }
                final Observer observer=new Observer();
                public static void verify() throws Exception {
                    var service=new Fixture();
                    var reader=Executors.newSingleThreadExecutor();
                    try {
                        var read=reader.submit(() -> {
                            service.deliverOutput(service.buffer,1);
                            service.buffer[0]=43; service.deliverOutput(service.buffer,1);
                            return null;
                        });
                        service.main.consume(); service.main.consume(); read.get(5,TimeUnit.SECONDS);
                        check(service.captured.equals(List.of((byte)42,(byte)43)) && service.observer.frames==2,
                                "chunk ordering or redraw lost");
                        service.closed=true;
                        var late=reader.submit(() -> { service.deliverOutput(service.buffer,1); return null; });
                        service.main.consume(); late.get(5,TimeUnit.SECONDS);
                        check(service.observer.frames==2 && service.captured.size()==2,"delivery after shutdown");
                        service.main.stopped=true;
                        try { service.deliverOutput(service.buffer,1); throw new AssertionError("closed queue accepted"); }
                        catch (IOException expected) {}
                    } finally { reader.shutdownNow(); }
                }
                """);
    }

    @Test public void connectionAndArchiveResultsSurviveLateServiceBinding() throws Exception {
        var guest=Path.of("../guest-template/src/main/java/io/github/mekhontsev/magicdesk/guestapp").toAbsolutePath().normalize();
        String methods=RuntimeSourceFixture.methods(guest.resolve("EnvironmentActivity.java").toString(),
                "onActivityResult","deliverConnectionResult","onServiceConnected");
        String archive=RuntimeSourceFixture.nestedClass(guest.resolve("EnvironmentService.java").toString(),"Archive");
        RuntimeSourceFixture.verify("""
                interface IBinder { }
                static class ComponentName { }
                static class Intent {
                    final Object uri=new Object(); Object getData() { return uri; }
                    boolean hasExtra(String key) { return false; }
                    String getStringExtra(String key) { throw new AssertionError(key); }
                }
                static class EnvironmentService {
                """ + archive + """
                    Runnable observer;
                    Intent accepted;
                    int cancelled;
                    void acceptHost(Intent reply) { accepted=reply; }
                    void cancelConnection() { cancelled++; }
                    static class Connection implements IBinder {
                        final EnvironmentService owner;
                        Connection(EnvironmentService owner) { this.owner=owner; }
                        EnvironmentService service() { return owner; }
                    }
                }
                static class Terminal { void attach(EnvironmentService service) { } }
                static class Base { protected void onActivityResult(int request,int result,Intent data) { } }
                static class Activity extends Base {
                    static final int RESULT_OK=-1, VIEWER=12, CONNECT=5, IMPORT=1, BACKUP=7, EXPORT=10, RESTORE=16;
                    void showError(String message) { throw new AssertionError(message); }
                    EnvironmentService service;
                    Terminal terminal=new Terminal();
                    Runnable updated=() -> { };
                    Object pending;
                    EnvironmentService.Archive pendingAction;
                    boolean waitingForArchive,pendingConnectionResult;
                    Intent pendingConnection;
                    Object receivedUri;
                    EnvironmentService.Archive receivedAction;
                    void openPending() {
                        if (service==null || pending==null) return;
                        check(receivedUri==null,"Archive delivered twice");
                        receivedUri=pending; receivedAction=pendingAction; pending=null;
                    }
                """ + methods + """
                }
                public static void verify() {
                    for (boolean accept : new boolean[]{false,true}) {
                        for (boolean bound : new boolean[]{false,true}) {
                            Activity activity=new Activity();
                            EnvironmentService service=new EnvironmentService();
                            if (bound) activity.service=service;
                            Intent reply=accept ? new Intent() : null;
                            activity.onActivityResult(5,accept ? -1 : 0,reply);
                            check(bound!=activity.pendingConnectionResult,"Result custody lost before binding");
                            if (!bound) activity.onServiceConnected(new ComponentName(),new EnvironmentService.Connection(service));
                            check(service.accepted==reply && service.cancelled==(accept ? 0 : 1),"Incorrect result delivery");
                            check(!activity.pendingConnectionResult && activity.pendingConnection==null,"Result retained after delivery");
                            activity.deliverConnectionResult();
                            check(service.cancelled==(accept ? 0 : 1),"Cancellation delivered twice");
                            check(activity.receivedUri==null,"Connection result treated as archive");
                        }
                    }
                    var actions=Map.of(1,EnvironmentService.Archive.IMPORT,7,EnvironmentService.Archive.BACKUP,
                            10,EnvironmentService.Archive.TRANSFER,16,EnvironmentService.Archive.RESTORE);
                    for (var route : actions.entrySet()) for (boolean bound : new boolean[]{false,true}) {
                        for (boolean accept : new boolean[]{false,true}) {
                            var activity=new Activity();
                            var service=new EnvironmentService();
                            if (bound) activity.service=service;
                            activity.waitingForArchive=true;
                            var reply=new Intent();
                            activity.onActivityResult(route.getKey(),accept ? -1 : 0,reply);
                            check(!activity.waitingForArchive,"Picker stayed pending");
                            if (!bound) {
                                check(activity.pending==(accept ? reply.uri : null),"Archive lost before binding");
                                activity.onServiceConnected(new ComponentName(),new EnvironmentService.Connection(service));
                            }
                            check(activity.receivedUri==(accept ? reply.uri : null)
                                    && activity.receivedAction==(accept ? route.getValue() : null),"Wrong archive delivery");
                            check(service.accepted==null && service.cancelled==0,"Archive result treated as connection");
                        }
                    }
                }
                """);
    }

    @Test public void terminalCompletionPublishesOnceBeforeAdmittingAnotherOperation() throws Exception {
        String source=Path.of("../guest-template/src/main/java/io/github/mekhontsev/magicdesk/guestapp/EnvironmentService.java")
                .toAbsolutePath().normalize().toString();
        String completion=RuntimeSourceFixture.finallyBlock(source,"startTerminal");
        String link=java.nio.file.Files.readString(Path.of(source).resolveSibling("CapsuleConnection.java"));
        String state=RuntimeSourceFixture.methods(source,"active","endTerminal");
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                """ + link.substring(link.indexOf("enum CapsuleConnection")) + """
                static final class MainQueue {
                    final java.util.ArrayDeque<Runnable> callbacks=new java.util.ArrayDeque<>();
                    void post(Runnable task) { callbacks.add(task); }
                }
                static final class Service {
                    static class R { static class string { static int capsule_ended; } }
                    String getString(int resource) { return "Session ended"; }
                    final MainQueue main=new MainQueue();
                    OperationResources operation;
                    Object terminal=new Object();
                    Object host;
                    enum CapsuleProfile { LINUX,NATIVE,FULL }
                    CapsuleProfile running=CapsuleProfile.LINUX;
                    boolean closed;
                    CapsuleConnection link=CapsuleConnection.NONE;
                    record Grant(boolean scoped) {}
                    record Launch(boolean graphical) {}
                    Grant grant=new Grant(false);
                    Launch launch=new Launch(false);
                    void disconnectHost() { host=null; }
                    int replacements;
                    void startTerminal(CapsuleProfile profile) {
                        check(profile==CapsuleProfile.LINUX,"Replaced host grant used outside Linux");
                        replacements++;
                    }
                    String status="Starting Linux";
                    int notifications;
                    void notifyChanged() { notifications++; }
                """ + state + """
                    void complete(Exception failure, OperationResources resources, OperationResources.Slot owner)
                """ + completion + """
                }
                public static void verify() {
                    for (boolean cancel : new boolean[]{false,true}) {
                        for (Exception failure : new Exception[]{null,new IOException("PTY read failed")}) {
                            Service service=new Service();
                            OperationResources lifetime=new OperationResources();
                            OperationResources operation=new OperationResources();
                            var owner=lifetime.reserve(); owner.attach(operation);
                            int[] released={0}; operation.reserve().attach(() -> released[0]++);
                            service.operation=operation;
                            if (cancel) service.endTerminal();
                            service.complete(failure,operation,owner);
                            check(service.active(),"A replacement launch was admitted before UI completion");
                            check(service.terminal!=null,"The UI lost its retained operation prematurely");
                            check(service.notifications==0,"Worker mutated the UI");
                            check(released[0]==1,"PTY ownership was not released exactly once");
                            check(service.main.callbacks.size()==1,"Missing or duplicate completion");
                            service.main.callbacks.remove().run();
                            check(!service.active() && service.terminal==null && service.running==null,"Completion retained the operation");
                            check(service.notifications==1,"Completion was not published");
                            check(service.status.equals(cancel || failure==null ? "Session ended" : failure.toString()),
                                    "Cancellation/EOF/error status was lost: "+service.status);
                            lifetime.close(); check(released[0]==1,"Completion released the resource twice");
                        }
                    }
                    for (boolean stillOwned : new boolean[]{false,true}) {
                        Service service=new Service();
                        service.host=stillOwned ? new Object() : null;
                        service.link=stillOwned ? CapsuleConnection.REPLACING : CapsuleConnection.NONE;
                        service.operation=new OperationResources();
                        service.complete(null,service.operation,new OperationResources().reserve());
                        service.main.callbacks.remove().run();
                        check(service.replacements==(stillOwned ? 1 : 0),"Launched terminal with stale consent");
                    }
                }
                """, "OperationResources", "ResourceCleanup");
    }
}
