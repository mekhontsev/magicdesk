package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class TaskManagerProcessAppStopTest {
    @Test public void resolvesOnlyOneCurrentProfilePackageWithoutSharedUid() throws Exception {
        RuntimeSourceFixture.verify("""
                static class android { static class os {
                    static class Process { static boolean isApplicationUid(int uid){return uid%100000>=10000 && uid%100000<20000;} }
                    static class UserHandle { static Integer getUserHandleForUid(int uid){return uid/100000;} }
                }}
                record AppIdentity(int profile, String pkg) {}
                static class AppProfile {
                    static AppProfile current(Context c){return new AppProfile();}
                    AppIdentity application(String p){return new AppIdentity(17,p);}
                }
                static class FrameworkUserApi { static Integer clientUserHandle(Context c){return 10;} }
                static class PackageNameValidator { static boolean isSafe(String p){return "com.example".equals(p);} }
                static class Info { int uid=1010001; }
                static class Pkg { Info applicationInfo=new Info(); String sharedUserId; }
                static class PackageManager {
                    static class NameNotFoundException extends Exception {}
                    String[] names={"com.example"}; Pkg pkg=new Pkg(); int queries; boolean denied;
                    String[] getPackagesForUid(int uid){queries++; if(denied)throw new SecurityException(); return names;}
                    Pkg getPackageInfo(String p,int flags) throws NameNotFoundException {
                        if(pkg==null) throw new NameNotFoundException(); return pkg;
                    }
                }
                static class Context {
                    final Info own=new Info(); final PackageManager pm=new PackageManager();
                    Info getApplicationInfo(){return own;} PackageManager getPackageManager(){return pm;}
                }
                public static void verify() {
                    Context c=new Context(); c.own.uid=1010002; int uid=1010001;
                    for(int other:new int[]{0,2000,10001,c.own.uid,1099001})
                        check(processApplication(c,other)==null,"ineligible UID");
                    check(c.pm.queries==0,"ineligible UID queried");
                    check(new AppIdentity(17,"com.example").equals(processApplication(c,uid)),"wrong profile or package");
                    for(String[] names:new String[][]{null,{},{"com.example","com.other"}}) {
                        c.pm.names=names; check(processApplication(c,uid)==null,"ambiguous UID accepted");
                    }
                    c.pm.names=new String[]{"com.example"}; c.pm.pkg.sharedUserId="shared";
                    check(processApplication(c,uid)==null,"visibility-filtered shared UID accepted");
                    c.pm.pkg.sharedUserId=null; c.pm.pkg.applicationInfo.uid++;
                    check(processApplication(c,uid)==null,"reassigned UID accepted");
                    c.pm.pkg=null; check(processApplication(c,uid)==null,"removed app accepted");
                    c.pm.denied=true; check(processApplication(c,uid)==null,"denied query accepted");
                }
                """ + RuntimeSourceFixture.methods("TaskManagerApplications","processApplication"));
    }

    @Test public void confirmationNeverRetargetsAnApplicationOrSignalsAPid() throws Exception {
        RuntimeSourceFixture.verify("""
                interface Supplier<T> extends java.util.function.Supplier<T> {}
                static class AppIdentity { final String packageName; AppIdentity(String p){packageName=p;} }
                static class ShellAccess { static boolean ready=true; static boolean isReady(){return ready;} }
                static class R { static class string {
                    static int action_force_stop=1,task_manager_force_stop_message=3,task_manager_app_changed=4;
                }}
                static class Activity {
                    String getPackageName(){return "self";}
                    String getString(int id,Object... args){return Arrays.toString(args);}
                }
                final Activity activity=new Activity();
                static class PopupMenu {}
                Runnable item,confirmed; String message; Throwable error;
                void add(PopupMenu menu,int id,Runnable action){check(id==1,"wrong action");item=action;}
                void confirm(int title,String body,Runnable action){check(title==1,"wrong confirmation action");message=body;confirmed=action;}
                String appStopSubject(AppIdentity app){return "Example ("+app.packageName+")";}
                void result(Throwable e){error=e;} void taskResult(Object r){}
                static class MagicDeskRuntime {
                    static AppIdentity stopped;
                    static void forceStopApplication(AppIdentity app,java.util.function.Consumer<Object> done){stopped=app;}
                }
                public static void verify() {
                    var f=new Fixture(); var menu=new PopupMenu(); var selected=new AppIdentity("com.example");
                    ShellAccess.ready=false; f.addAppStop(menu,()->{throw new AssertionError("queried without service");});
                    ShellAccess.ready=true; f.addAppStop(menu,()->null); f.addAppStop(menu,()->new AppIdentity("self"));
                    check(f.item==null,"ineligible action offered");
                    AppIdentity[] owner={selected}; f.addAppStop(menu,()->owner[0]); f.item.run();
                    check(f.message.contains("com.example") && MagicDeskRuntime.stopped==null,"implicit stop");
                    owner[0]=new AppIdentity("com.other"); f.confirmed.run();
                    check(f.error!=null && MagicDeskRuntime.stopped==null,"changed owner force-stopped");
                    owner[0]=selected; f.addAppStop(menu,()->owner[0]); f.item.run(); f.confirmed.run();
                    check(MagicDeskRuntime.stopped==selected,"wrong package target");
                }
                """ + RuntimeSourceFixture.methods("TaskManagerActions","addAppStop"));
    }
}
