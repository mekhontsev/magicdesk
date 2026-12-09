package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ShellPhoneChromeHomeTest {
    @Test public void repeatedHomeRoutesButOnlyAnExclusiveChromeRootIsDemoted() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Display { static final int DEFAULT_DISPLAY=0; }
                static class BuildConfig { static final String APPLICATION_ID="test"; }
                static class TaskDisplayAreaHandle { enum Parent { DEFAULT_TASK_CONTAINER; int featureId(){return 1;} } }
                static class RemoteException extends Exception {}
                static class Log { static void w(String tag,String msg,Exception e){throw new AssertionError(e);} }
                interface IActivityLaunchCallback { boolean presentPhoneHomeForLauncher(int u,String c) throws RemoteException; }
                record Component(String flattenToShortString) {}
                static class FrameworkTaskSnapshot {
                    static final int ACTIVITY_TYPE_UNDEFINED=0, ACTIVITY_TYPE_HOME=2;
                    int rootTaskId=30,taskId=31,displayId=0,userId=1,activityType=0,displayAreaFeatureId=42;
                    String componentName="vendor/.Home",topActivityName=componentName;
                    boolean visible=true,focused;
                    int[] children={};
                }
                static class HiddenTaskApi {
                    static FrameworkTaskSnapshot root=new FrameworkTaskSnapshot(),leaf=new FrameworkTaskSnapshot();
                    static int reads;
                    static List<?> getRootTaskInfos(Object s,int d){ reads++; return List.of(root); }
                    static int getTaskId(Object t){return task(t).taskId;}
                    static int[] getRootTaskChildTaskIds(Object t){return task(t).children;}
                    static int getTaskDisplayId(Object t){return task(t).displayId;}
                    static int getTaskActivityType(Object t){return task(t).activityType;}
                    static int getTaskUserId(Object t){return task(t).userId;}
                    static int getTaskDisplayAreaFeatureId(Object t) throws ReflectiveOperationException {return task(t).displayAreaFeatureId;}
                    static Component getTaskComponent(Object t){return new Component(task(t).componentName);}
                    static Component getTaskTopComponent(Object t){return new Component(task(t).topActivityName);}
                    static Object getTaskToken(Object t){return task(t).taskId;}
                    static Object findTask(Object s,int d,int id){return id==leaf.taskId ? leaf : null;}
                    static FrameworkTaskSnapshot task(Object t){return (FrameworkTaskSnapshot)t;}
                }
                static class FrameworkRuntime {
                    static FrameworkRuntime current(){return new FrameworkRuntime();}
                    FrameworkWindowingApi windowing(){return new FrameworkWindowingApi();}
                }
                static class FrameworkWindowingApi {
                    StringBuilder newTransaction(){return new StringBuilder();}
                    Class<?> transactionClass(){return StringBuilder.class;}
                    void setFocusable(Object tx,Object t,boolean v){((StringBuilder)tx).append(t+":"+v);}
                    void setHidden(Object tx,Object t,boolean v){((StringBuilder)tx).append("/"+t+":"+v);}
                    void reorder(Object tx,Object t,boolean top){((StringBuilder)tx).append("/"+t+":"+top);}
                }
                static class ShellWindowTransitionExecutor {
                    static List<String> txs=new ArrayList<>();
                    static void applyAtomic(Object s,Class<?> c,Object tx){txs.add(tx.toString());}
                }
                static class FrameworkTaskSnapshotSource {
                    static String flatten(Component c){return c.flattenToShortString();}
                """ + RuntimeSourceFixture.methods("FrameworkTaskSnapshotSource", "findHomeRoot") + "}\n"
                + RuntimeSourceFixture.nestedClass("FrameworkTaskSnapshotSource", "HomeRoot")
                + "static " + RuntimeSourceFixture.nestedClass("ShellPhoneChromeHome", "ShellPhoneChromeHome")
                        .replace("android.app.ActivityManager.RunningTaskInfo", "FrameworkTaskSnapshot")
                + """
                public static void verify(){
                    var root=HiddenTaskApi.root; var leaf=HiddenTaskApi.leaf;
                    root.taskId=30; root.activityType=2; root.children=new int[]{31};
                    int[] visits={0}; boolean[] allowed={false}; Runnable[] during={()->{}};
                    var f=new ShellPhoneChromeHome(new Object(),(u,c)->{
                        visits[0]++; during[0].run();return allowed[0];},()->42);
                    var txs=ShellWindowTransitionExecutor.txs;
                    f.configure(true);
                    f.onFront(leaf); check(visits[0]==1 && txs.isEmpty(),"hidden without role consent");
                    allowed[0]=true;
                    root.children=new int[]{31,32}; f.onFront(leaf); f.onFront(root);
                    check(visits[0]==1 && txs.isEmpty(),"shared root affected");
                    root.children=new int[]{31}; root.activityType=1; f.onFront(leaf);
                    root.activityType=2; root.displayAreaFeatureId=1; f.onFront(leaf);
                    root.displayAreaFeatureId=42; leaf.displayId=7; f.onFront(leaf);
                    leaf.displayId=0; leaf.activityType=1; f.onFront(leaf);
                    leaf.activityType=0; leaf.userId=-1; f.onFront(leaf);
                    leaf.userId=1; leaf.topActivityName="other/.App"; f.onFront(leaf);
                    leaf.topActivityName=leaf.componentName;
                    check(visits[0]==1 && txs.isEmpty(),"non-HOME, foreign placement or identity accepted");
                    during[0]=()->root.children=new int[]{31,32};
                    f.onFront(leaf); check(txs.isEmpty(),"root acquired sibling while routing");
                    during[0]=()->{}; root.children=new int[]{31};
                    f.observe(List.of(leaf)); int reads=HiddenTaskApi.reads;
                    f.observe(List.of(leaf)); f.observe(List.of(leaf));
                    check(reads==HiddenTaskApi.reads && visits[0]==3,"unchanged sample rerouted");
                    String demote="30:false/30:true/30:false", release="30:true/30:false";
                    check(txs.equals(List.of(demote)),"wrong token/order or non-atomic demotion: "+txs);
                    f.onFront(leaf); check(visits[0]==4 && txs.equals(List.of(demote,demote)),
                            "reactivation of already contained chrome root ignored");
                    root.taskId=root.rootTaskId=91; root.children=new int[]{91}; root.displayAreaFeatureId=1;
                    root.userId=2; f.onFront(root); root.userId=1;
                    f.onFront(root); f.onFront(root);
                    check(visits[0]==6 && txs.size()==2,"standard workspace should only navigate");
                    f.configure(false); check(txs.get(2).equals(release),"did not restore original root");
                    f.configure(true); f.onFront(root); check(visits[0]==6,"identity outlived session");
                    root.displayAreaFeatureId=42; f.onFront(root);
                    check(txs.get(3).equals("91:false/91:true/91:false"),"flat HOME not demoted");
                    f.removed(91); f.configure(false); check(txs.size()==4,"restored removed root");
                    f.configure(true); root.taskId=root.rootTaskId=30; root.children=new int[]{31};
                    f.onFront(leaf); f.removed(31);
                    check(txs.subList(4,6).equals(List.of(demote,release)),"orphaned root left hidden");
                    f.onFront(leaf);
                    var sibling=new FrameworkTaskSnapshot(); sibling.taskId=32; sibling.activityType=1;
                    root.children=new int[]{31,32};
                    f.observe(List.of(leaf,sibling));
                    check(txs.subList(6,8).equals(List.of(demote,release)),"new sibling left hidden");
                    f.configure(false); check(txs.size()==8,"restored root twice");
                }
                """);
    }
}
