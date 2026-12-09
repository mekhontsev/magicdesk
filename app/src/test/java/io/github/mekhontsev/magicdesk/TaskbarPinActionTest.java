package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class TaskbarPinActionTest {
    @Test public void menuIntentUsesProfileIdentityAndOnlyReportsFailedPins() throws Exception {
        RuntimeSourceFixture.verify("""
                record AppReference(int profile, String pkg, String hostedRecipe) {
                    AppReference(int profile, String pkg) { this(profile, pkg, ""); }
                    String launchTarget(){return pkg;}
                }
                static class RecentApplicationStore { record Entry(String key) { } }
                static class AppItem {
                    String packageName="app.example", label="Example", launchTarget="launch";
                    AppReference reference;
                    RecentApplicationStore.Entry recipe;
                    AppItem(int profile) { reference=new AppReference(profile,packageName); }
                }
                static class R { static class string {
                    static final int action_pin=1, action_unpin=2, settings_save_failed=5;
                } }
                static class UiColor { static final int SURFACE=0; }
                static class BuiltInDesktopAppCatalog { static boolean isPinnable(String s){return true;} }
                static class DesktopStateStore {
                    final List<AppReference> taskbarApps=new ArrayList<>();
                    final Map<String, RecentApplicationStore.Entry> taskbarRecipes=new LinkedHashMap<>();
                    static final DesktopStateStore state=new DesktopStateStore();
                    static boolean fail;
                    static List<AppReference> pins(){return new ArrayList<>(state.taskbarApps);}
                    static boolean isPinned(AppReference app){return state.taskbarApps.contains(app);}
                    static <T> T read(java.util.function.Function<DesktopStateStore, T> reader, T fallback){
                        return reader.apply(state);
                    }
                    static boolean update(java.util.function.Consumer<DesktopStateStore> edit){
                        if(fail)return false; edit.accept(state);return true;
                    }
                }
                class Activity {
                    int status, redraws;
                    void setPinned(AppItem app,boolean pinned){Fixture.this.setPinned(app.reference,app.recipe,pinned);}
                    void renderStartMenuContent(){redraws++;}
                    Object getLauncherApps(){return null;}
                    void setFailureStatus(int key){status=key;}
                }
                Activity mActivity=new Activity(); int label;
                java.util.function.Consumer<Object> action;
                void addAction(int id,int color,boolean enabled,java.util.function.Consumer<Object> click){label=id;action=click;}
                void renderPins(Object apps){mActivity.redraws++;}
                public static void verify(){
                    var f=new Fixture(); var home=new AppItem(0); var work=new AppItem(10);
                    var pins=DesktopStateStore.state.taskbarApps;
                    pins.add(home.reference);
                    f.addPinAction(home); int labelForPinned=f.label;
                    f.addPinAction(work); check(f.label==R.string.action_pin,"different profile incorrectly pinned");
                    DesktopStateStore.fail=true; f.action.accept(null);
                    int failure=f.mActivity.status, redraws=f.mActivity.redraws;
                    f.mActivity.status=0;
                    DesktopStateStore.fail=false; f.action.accept(null); f.action.accept(null);
                    check(labelForPinned==R.string.action_unpin && failure==R.string.settings_save_failed
                            && redraws==0 && f.mActivity.status==0
                            && pins.equals(List.of(home.reference,work.reference)),
                            "pinned menu="+labelForPinned+" failed write status="+failure+" redraws="+redraws
                            +" status after Pin="+f.mActivity.status+" after repeated Pin="+pins);
                    f.addPinAction(work); f.action.accept(null); f.action.accept(null);
                    check(f.label==R.string.action_unpin && f.mActivity.status==0
                            && pins.equals(List.of(home.reference)), "Unpin reversed or affected another profile");
                }
                """ + RuntimeSourceFixture.nestedClass("DesktopPreferences", "DesktopPreferences")
                                .replace("final class DesktopPreferences", "static final class DesktopPreferences")
                        + RuntimeSourceFixture.methods("DesktopContextMenuController", "addPinAction")
                        + RuntimeSourceFixture.methods("TaskbarController", "setPinned"));
    }
}
