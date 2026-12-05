package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ShellPhoneChromeHomeTest {
    @Test public void containmentRequiresLiveConsentAndEndsWithItsTask() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Display { static final int DEFAULT_DISPLAY=0, INVALID_DISPLAY=-1; }
                static class BuildConfig { static final String APPLICATION_ID="test"; }
                static class TaskDisplayAreaHandle { enum Parent { DEFAULT_TASK_CONTAINER; int featureId(){return 1;} } }
                static class RemoteException extends Exception {}
                static class Log { static void w(String tag,String msg,Exception e){throw new AssertionError(e);} }
                static class FrameworkTaskSnapshot {
                    static final int ACTIVITY_TYPE_HOME=2;
                    int taskId=31,displayId=0,userId=1,activityType=2,displayAreaFeatureId=42;
                    String componentName="vendor/.Home",topActivityName=componentName;
                    boolean visible=true;
                    Object task=this;
                    boolean isHome(){return activityType==2;}
                }
                static class FrameworkTaskSnapshotSource {
                    static FrameworkTaskSnapshot live;
                    static FrameworkTaskSnapshot findTask(Object s,int d,int t) throws ReflectiveOperationException {
                        return live;
                    }
                }
                static class HiddenTaskApi {
                    static Object findTask(Object s,int d,int t) throws ReflectiveOperationException {
                        return FrameworkTaskSnapshotSource.live;
                    }
                }
                static class Launcher {
                    boolean allowed;
                    boolean presentPhoneHomeForLauncher(int u,String c) throws RemoteException {return allowed;}
                }
                Object service=new Object(); Launcher launcher=new Launcher();
                java.util.function.IntSupplier chromeArea=()->42;
                boolean enabled; int contained=-1,lastVisible=-1;
                List<Boolean> changes=new ArrayList<>();
                void setContained(Object task,boolean value){
                    check(task==FrameworkTaskSnapshotSource.live,"wrong leaf");
                    changes.add(value);
                }
                public static void verify(){
                    var f=new Fixture(); var t=new FrameworkTaskSnapshot();
                    FrameworkTaskSnapshotSource.live=t;
                    f.configure(true); f.route(42,t);
                    check(f.changes.isEmpty(),"hidden without active lease");
                    f.launcher.allowed=true;
                    var moved=new FrameworkTaskSnapshot(); moved.displayAreaFeatureId=1;
                    FrameworkTaskSnapshotSource.live=moved;
                    f.route(42,t); check(f.changes.isEmpty(),"acted on a stale observation");
                    FrameworkTaskSnapshotSource.live=t;
                    f.observe(List.of(t)); f.route(42,t);
                    check(f.changes.equals(List.of(true)),"repeated window transaction");
                    f.configure(false);
                    check(f.changes.equals(List.of(true,false)),"containment outlived lease");
                    f.configure(true); f.route(42,t); f.removed(t.taskId); f.configure(false);
                    check(f.changes.equals(List.of(true,false,true)),"touched a removed task");
                }
                """ + RuntimeSourceFixture.methods("ShellPhoneChromeHome", "matches", "configure",
                        "route", "observe", "departed", "removed", "restore"));
    }
}
