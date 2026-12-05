package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public class LauncherInstallerResultTest {
    @Test public void externalResultWaitsForValidatedRecordAndIsConsumedOnce() throws Exception {
        String methods = RuntimeSourceFixture.topLevelMethods("LauncherExportActivity", "onActivityResult", "deliverResult")
                .replace("android.content.ComponentName", "ComponentName").replace("android.content.ClipData", "ClipData");
        RuntimeSourceFixture.verify("""
                record ComponentName(String pkg, String component) {}
                record ClipData(Object uri) { static ClipData newRawUri(String name, Object uri) { return new ClipData(uri); } }
                static class Intent {
                    static final String ACTION_MAIN="main"; static final int FLAG_GRANT_READ_URI_PERMISSION=1;
                    Object data; ClipData clip; ComponentName component; int flags;
                    Intent(String a) { check(ACTION_MAIN.equals(a), "action"); }
                    Intent setData(Object d) { data=d; return this; }
                    Intent setComponent(ComponentName c) { component=c; return this; }
                    Intent addFlags(int f) { flags|=f; return this; }
                    void setClipData(ClipData c) { clip=c; }
                }
                static class Activity { void onActivityResult(int request,int result,Intent data) {} }
                static class Entry { String packageName(String host) { return host+".capsule"; } }
                static class Model {
                    Entry entry; Throwable error; Object uri,archive;
                    boolean capsule=true; boolean environment() { return capsule; }
                }
                static class LauncherExports {
                    static boolean installed(Screen s,Entry e) { return s.installed; }
                    static boolean signedByUs(Screen s,Entry e) { return s.trusted; }
                }
                static class R { static class string { static int launcher_export_install_failed; } }
                static final int INSTALL_PERMISSION=1, INSTALL=2, REMOVE=3, RESULT_OK=-1, RESULT_CANCELED=0;
                static class Screen extends Activity {
                    Model model=new Model(); int pendingRequest, launches, finishes, removals, installs;
                    Integer returnedResult; boolean allowed, installed, trusted=true;
                    Screen(int request) { pendingRequest=request; }
                    Screen getPackageManager() { return this; }
                    boolean canRequestPackageInstalls() { return allowed; }
                    String getPackageName() { return "host"; }
                    String getString(int id) { return "installer failure"; }
                    void cleared() { check(pendingRequest==0 && returnedResult==null, "reentrant delivery"); }
                    void forget() { cleared(); removals++; }
                    void install() { cleared(); installs++; }
                    void finish() { cleared(); finishes++; }
                    void startActivity(Intent i) {
                        cleared();
                        check(i.component.pkg().equals("host.capsule") && i.component.component().endsWith(".EnvironmentActivity"), "target");
                        check(i.data==model.archive && i.clip.uri()==model.archive && i.flags==1, "archive read grant");
                        launches++;
                    }
                    void render() { deliverResult(); }
                """ + methods + """
                }
                public static void verify() {
                    Screen s=new Screen(INSTALL);
                    s.onActivityResult(REMOVE,RESULT_OK,null);
                    check(s.returnedResult==null,"unrelated result");
                    s.onActivityResult(INSTALL,RESULT_OK,null);
                    s.onActivityResult(INSTALL,RESULT_CANCELED,null);
                    check(s.pendingRequest==INSTALL && s.returnedResult==RESULT_OK && s.launches==0,"early delivery lost");
                    s.model.entry=new Entry(); s.render();
                    check(s.launches==0,"record without URI");
                    s.model.uri="apk"; s.model.archive="backup"; s.render();
                    s.onActivityResult(INSTALL,RESULT_OK,null); s.render();
                    check(s.launches==1 && s.finishes==1,"duplicate/lost capsule launch");
                    Screen rejected=new Screen(INSTALL);
                    rejected.model.uri="apk"; rejected.model.entry=new Entry(); rejected.trusted=false;
                    rejected.onActivityResult(INSTALL,RESULT_OK,null);
                    check(rejected.model.error instanceof SecurityException && rejected.launches==0 && rejected.finishes==0,"untrusted capsule");
                    Screen missing=new Screen(INSTALL); missing.model.error=new IOException();
                    missing.onActivityResult(INSTALL,RESULT_OK,null); missing.cleared();
                    check(missing.finishes==0 && missing.launches==0,"restore failure");
                    for(boolean allowed:new boolean[]{true,false}) {
                        Screen perm=new Screen(INSTALL_PERMISSION); perm.allowed=allowed;
                        perm.onActivityResult(INSTALL_PERMISSION,RESULT_CANCELED,null);
                        perm.model.entry=new Entry(); perm.model.uri="apk"; perm.render(); perm.render();
                        check(perm.installs==(allowed?1:0),"permission result"); perm.cleared();
                    }
                    for(boolean installed:new boolean[]{true,false}) {
                        Screen rm=new Screen(REMOVE); rm.installed=installed;
                        rm.onActivityResult(REMOVE,RESULT_CANCELED,null);
                        rm.model.entry=new Entry(); rm.render(); rm.render();
                        check(rm.removals==(installed?0:1),"uninstall independent of APK URI"); rm.cleared();
                    }
                    Screen shortcut=new Screen(INSTALL);
                    shortcut.model.capsule=false; shortcut.model.entry=new Entry(); shortcut.model.uri="apk";
                    shortcut.onActivityResult(INSTALL,RESULT_OK,null);
                    check(shortcut.finishes==1 && shortcut.launches==0,"shortcut must not start capsule");
                }
                """);
    }

    @Test public void cancelledExportsReleaseBothCompletedAndInFlightArtifacts() throws Exception {
        String methods=RuntimeSourceFixture.methods("LauncherExportActivity", "prepared", "close", "requestArtwork");
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class Bitmap {}
                static class DesktopApplicationShortcut {}
                static class Target { String termuxPackage() { return ""; } }
                static class ApplicationIcons {
                    static boolean cached; static int releases; static java.util.function.Consumer<Bitmap> callback;
                    static ApplicationIcons get(Object context) { return new ApplicationIcons(); }
                    static String key(DesktopApplicationShortcut s,String p) { return "icon"; }
                    Runnable request(String key,java.util.function.Consumer<Bitmap> cb) {
                        callback=cb; if(cached) cb.accept(new Bitmap());
                        return () -> { releases++; callback=null; };
                    }
                }
                record Entry(String id) {}
                record Content(String uri) {}
                static class LauncherExports {
                    static final Executor IO=Runnable::run;
                    static class Prepared {
                        int discarded; void discardAsync() { discarded++; }
                        Entry entry() { return new Entry("id"); } Content apk() { return new Content("apk"); }
                        Content archive() { return new Content("archive"); }
                    }
                }
                final OperationResources resources=new OperationResources(); final Object context=new Object();
                final Target target=new Target(); LauncherExports.Prepared unclaimed; Entry entry; String id,uri,archive;
                final ArrayDeque<Runnable> queue=new ArrayDeque<>();
                class Main { void post(Runnable r) { queue.add(r); } } final Main main=new Main();
                int renders,packages;
                void notifyChanged() { renders++; }
                void failed(Throwable t) { throw new AssertionError(t); }
                void packageApk(DesktopApplicationShortcut s, Bitmap b) { packages++; }
                """ + methods + """
                public static void verify() {
                    for (int mode=0;mode<3;mode++) {
                        Fixture f=new Fixture(); var value=new LauncherExports.Prepared(); f.prepared(value);
                        if(mode==0) f.close();
                        f.queue.remove().run();
                        if(mode==2) f.unclaimed=null;
                        f.close(); f.close();
                        check(value.discarded==(mode==2?0:1) && f.renders==(mode==0?0:1),"release relative to handoff "+mode);
                    }
                    for(boolean cached:new boolean[]{false,true}) {
                        ApplicationIcons.cached=cached; ApplicationIcons.releases=0;
                        Fixture f=new Fixture(); f.requestArtwork(new DesktopApplicationShortcut()); f.close();
                        check(ApplicationIcons.callback==null && ApplicationIcons.releases==1,"icon release");
                        check(f.packages==(cached?1:0),"orphaned package");
                    }
                }
                """, "OperationResources", "ResourceCleanup");
    }
}
