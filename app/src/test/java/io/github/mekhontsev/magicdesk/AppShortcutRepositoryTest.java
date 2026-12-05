package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class AppShortcutRepositoryTest {
    @Test public void artworkIsOptionalAndBoundedBySelectedPublishedActions() throws Exception {
        String repository = RuntimeSourceFixture.nestedClass("AppShortcutRepository", "AppShortcutRepository")
                .replaceFirst("final class", "static final class");
        RuntimeSourceFixture.verify(repository + """
            static final class Log {
                static void w(String tag,String msg,Throwable ex) { }
                static void i(String tag,String msg,Throwable ex) { }
            }
            record ComponentName(String getPackageName,String getClassName) { }
            static final class Drawable { }
            static final class Intent {
                Intent() { } Intent(Intent other) { }
                ComponentName getComponent(){ return new ComponentName("app","Main"); }
                String getAction(){ return "view"; }
                Intent setPackage(String p){ return this; }
            }
            static final class FrameworkUserApi { static int userId(Integer handle){ return handle; } }
            static final class AppProfile {
                static AppProfile current(Context c){ return new AppProfile(); }
                boolean owns(int id){ return id==7; }
            }
            static final class AppIdentity {
                String packageName = "app"; void requireProfile(AppProfile profile){ }
            }
            static final class AppLaunchTarget {
                String packageName = "app"; boolean missing;
                Intent resolve(PackageManager pm){
                    pm.resolves++; if(missing) throw new SecurityException(); return new Intent();
                }
            }
            static final class AppItem {
                AppIdentity identity = new AppIdentity(); AppLaunchTarget launchTarget = new AppLaunchTarget();
            }
            record ShortcutInfo(String getId, String getShortLabel, String getPackage, Integer getUserHandle) {
                boolean isEnabled(){ return true; } Intent getIntent(){ return null; }
                Intent[] getIntents(){ return null; } ComponentName getActivity(){ return null; }
                boolean isDynamic(){ return true; } boolean isDeclaredInManifest(){ return false; }
                boolean isPinned(){ return false; } boolean isCached(){ return false; }
            }
            record AppShortcutAction(String id,String label,Drawable icon,String pkg,Integer user,
                                     ComponentName component,String action,String source) { }
            static final class ShellAccess {
                static ShortcutInfo[] published;
                static ShortcutInfo[] queryAppShortcuts(String p) throws IOException { return published; }
            }
            static final class Context {
                final PackageManager pm=new PackageManager(); final Resources res=new Resources();
                PackageManager getPackageManager(){ return pm; } Resources getResources(){ return res; }
            }
            static final class Resources {
                static class NotFoundException extends RuntimeException { }
                int densityDpi=250; Resources getDisplayMetrics(){ return this; }
                CharSequence getText(int id){ throw new NotFoundException(); }
                final List<Integer> decoded = new ArrayList<>();
                Drawable getDrawableForDensity(int id,int density,Object theme){ decoded.add(id); return new Drawable(); }
            }
            static final class PackageManager {
                static final int GET_META_DATA=1,MATCH_DEFAULT_ONLY=2;
                static class NameNotFoundException extends Exception { }
                final Resources publisher=new Resources(); int resolves;
                ActivityInfo getActivityInfo(ComponentName c,int flags) throws NameNotFoundException { return new ActivityInfo(); }
                Resources getResourcesForApplication(Object app){ return publisher; }
                ResolveInfo resolveActivity(Intent i,int f){ return null; }
            }
            static final class ResolveInfo { ActivityInfo activityInfo; }
            static final class ActivityInfo {
                Object applicationInfo; String packageName="app",name="Main";
                XmlResourceParser loadXmlMetaData(PackageManager pm,String key){ return new XmlResourceParser(); }
            }
            static final class XmlPullParserException extends Exception { }
            interface XmlPullParser { int START_TAG=2,END_TAG=3,END_DOCUMENT=1; }
            static final class XmlResourceParser implements XmlPullParser,AutoCloseable {
                final List<String> ids=List.of("unpublished","a","b","b","c","d","e");
                int index=-1;
                int next() throws IOException,XmlPullParserException {
                    index++; return index>=2*ids.size()?END_DOCUMENT:index%2==0?START_TAG:END_TAG;
                }
                String getName(){ return "shortcut"; } int getDepth(){ return 2; }
                String getAttributeValue(String ns,String key){ return ids.get(index/2); }
                boolean getAttributeBooleanValue(String ns,String key,boolean def){ return index/2!=2; }
                int getAttributeResourceValue(String ns,String key,int def){ return key.equals("icon")?index/2+1:0; }
                public void close(){ }
            }
            public static void verify(){
                var ctx=new Context(); var app=new AppItem(); var repo=new AppShortcutRepository(ctx);
                ShellAccess.published=new ShortcutInfo[0];
                check(repo.load(app).isEmpty() && ctx.pm.resolves==0,"empty publication opened manifest");
                var rows=new ArrayList<ShortcutInfo>();
                rows.add(new ShortcutInfo("x","foreign","other",7));
                rows.add(new ShortcutInfo("z","other profile","app",8));
                rows.add(new ShortcutInfo("a","","app",7));
                for(var id:List.of("a","b","c","d","e")) rows.add(new ShortcutInfo(id,id,"app",7));
                ShellAccess.published=rows.toArray(ShortcutInfo[]::new);
                var all=repo.loadAll(app.identity,app.launchTarget);
                check(all.stream().map(AppShortcutAction::id).toList().equals(List.of("a","b","c","d","e")),
                        "unusable publication concealed valid action or added foreign one");
                check(ctx.pm.resolves==0 && ctx.pm.publisher.decoded.isEmpty(),"metadata request read artwork");
                var shown=repo.load(app);
                check(shown.stream().map(AppShortcutAction::id).toList().equals(List.of("a","b","c","d")),
                        "menu differs from bounded published selection");
                check(shown.stream().allMatch(a->a.icon()!=null),"missing selected icon");
                check(ctx.pm.publisher.decoded.equals(List.of(2,4,5,6)),"decoded unused/disabled/unpublished icons");
                app.launchTarget.missing=true;
                check(repo.load(app).size()==4,"optional launcher lookup masked published actions");
            }
            """);
    }
}
