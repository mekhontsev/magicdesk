package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class AppPresentationActivityCompletionTest {
    @Test public void recreationPreservesSelectionAndItsBackDestination() throws Exception {
        RuntimeSourceFixture.verify("""
                record AppIdentity(String persistentKey) {
                    static AppIdentity fromPersistentKey(String key) { return new AppIdentity(key); }
                }
                static class Bundle extends HashMap<String,String> {
                    String getString(String key) { return get(key); }
                    void putString(String key, String value) { put(key, value); }
                }
                record Intent(String selection) { String getStringExtra(String key) { return selection; } }
                static class AppProfile { static void requireCurrent(Object c, AppIdentity a) {} }
                static class AppPresentationProfileManager { static void requireUserApplication(AppIdentity a) {} }
                static class DesktopTaskDescription { static void apply(Object c, int title, int icon) {} }
                static class R { static class string { static int app_presentation_profiles_title; } static class mipmap { static int ic_launcher; } }
                static class BuiltInWindowRegistry { static void register(Object activity) {} }
                static class OnBackInvokedDispatcher {
                    static int PRIORITY_DEFAULT; void registerOnBackInvokedCallback(int p, Object cb) {}
                }
                static class Toast { static final int LENGTH_LONG = 1; static Toast makeText(Object c, String m, int d) { return new Toast(); } void show() {} }
                static class Base {
                    protected void onCreate(Bundle state) {} protected void onSaveInstanceState(Bundle state) {}
                    protected void onNewIntent(Intent intent) {}
                }
                static class Screen extends Base {
                    static final String EXTRA_APPLICATION = "application", STATE_LIST_SELECTION = "listSelection";
                    AppIdentity mApplication; boolean mApplying, mReturnToList, finished;
                    Object mBackCallback; Intent intent;
                    Intent getIntent() { return intent; } void setIntent(Intent value) { intent = value; }
                    OnBackInvokedDispatcher getOnBackInvokedDispatcher() { return new OnBackInvokedDispatcher(); }
                    void finish() { finished = true; }
                    void renderList() { mApplication = null; mReturnToList = false; }
                    void renderPackage(AppIdentity a) { mApplication = a; }
                """ + RuntimeSourceFixture.methods("AppPresentationSettingsActivity",
                "onCreate", "onNewIntent", "onSaveInstanceState", "renderIntent", "openProfile", "handleBack") + """
                }
                static Screen recreate(Screen first) {
                    Bundle state = new Bundle(); first.onSaveInstanceState(state);
                    Screen next = new Screen(); next.intent = first.intent; next.onCreate(state); return next;
                }
                public static void verify() {
                    AppIdentity a = new AppIdentity("example.app");
                    Screen first = new Screen(); first.intent = new Intent(null); first.onCreate(null);
                    first.openProfile(a); Screen next = recreate(first);
                    check(a.equals(next.mApplication), "selected profile lost on recreation");
                    next.handleBack(); check(!next.finished && next.mApplication == null, "Back must return to list");
                    first.onNewIntent(new Intent(a.persistentKey())); next = recreate(first);
                    check(a.equals(next.mApplication), "external profile lost on recreation");
                    next.handleBack(); check(next.finished, "external profile must not introduce a list");
                }
                """);
    }

    @Test public void newIntentPackageSurvivesOlderMutationCompletion() throws Exception { verify("example.newapp"); }
    @Test public void newIntentListSurvivesOlderMutationCompletion() throws Exception { verify(null); }
    @Test public void samePackageRefreshesAfterMutation() throws Exception { verify("example.oldapp"); }

    private static void verify(final String current) throws Exception {
        RuntimeSourceFixture.verify("""
                record AppIdentity(long serial, String name) {
                    static AppIdentity fromPersistentKey(String key) { return new AppIdentity(0, key); }
                }
                static class AppProfile { static void requireCurrent(Object c, AppIdentity a) {} }
                static class AppPresentationProfileManager { static void requireUserApplication(AppIdentity a) {} }
                void finish() {}
                static class Intent { String value; Intent(String value) { this.value = value; } String getStringExtra(String key) { return value; } }
                static class Bundle { String getString(String key) { return null; } }
                static class PackageNameValidator { static boolean isSafe(String name) { return name != null; } }
                static class BuildConfig { static final String APPLICATION_ID = "io.github.mekhontsev.magicdesk"; }
                static class TaskRepository { record ActionResult(boolean success, String message) {} }
                static class Toast { static final int LENGTH_LONG = 1; static Toast makeText(Object c, String m, int d) { return new Toast(); } void show() {} }
                static class AppPresentationSettingsView {
                    boolean enabled = true;
                    AppPresentationSettingsView(Object activity, Object actions) {}
                    Object createList() { return null; } Object createDetail(AppIdentity application) { return null; }
                    void setEnabled(boolean value) { enabled = value; }
                }
                AppIdentity mApplication; boolean mApplying = true, mReturnToList;
                AppPresentationSettingsView mView;
                static final String EXTRA_APPLICATION = "application", STATE_LIST_SELECTION = "listSelection";
                boolean isFinishing() { return false; } boolean isDestroyed() { return false; }
                void setContentView(Object view) {}
                public static void verify() {
                    Fixture f = new Fixture(); String current =
                """ + (current == null ? "null;" : "\"" + current + "\";") + """
                    f.renderIntent(new Intent(current), null);
                    f.finishMutation(AppIdentity.fromPersistentKey("example.oldapp"), new TaskRepository.ActionResult(true, "saved"));
                    check(Objects.equals(current == null ? null : AppIdentity.fromPersistentKey(current), f.mApplication), "old mutation replaced current package/list");
                    check(f.mView.enabled && !f.mApplying, "current view remained disabled");
                }
                """ + RuntimeSourceFixture.methods("AppPresentationSettingsActivity", "finishMutation",
                "renderIntent", "renderList", "renderPackage"));
    }
}
