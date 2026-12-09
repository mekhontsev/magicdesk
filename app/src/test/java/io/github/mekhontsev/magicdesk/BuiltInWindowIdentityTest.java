package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class BuiltInWindowIdentityTest {
    @Test public void liveIdentityRequiresMatchingTaskPackageProfileAndHost() throws Exception {
        RuntimeSourceFixture.verify("""
            record AppIdentity(String packageName) { }
            static class AppReference {
                AppIdentity application = new AppIdentity("host");
                Object builtIn = "x11";
                String recipe;
                AppReference(String recipe) { this.recipe = recipe; }
                AppReference windowStateKey() { return recipe == null ? null : this; }
            }
            interface ApplicationSource { AppReference windowApplication(); }
            static class Activity {
                boolean destroyed;
                int getTaskId() { return 17; }
                String getPackageName() { return "host"; }
                boolean isDestroyed() { return destroyed; }
            }
            static class WindowActivity extends Activity implements ApplicationSource {
                AppReference identity = new AppReference("calc");
                public AppReference windowApplication() { return identity; }
            }
            static class AppProfile {
                static AppProfile current(Activity ignored) { return new AppProfile(); }
                boolean owns(int user) { return user == 2; }
            }
            static List<java.lang.ref.WeakReference<Activity>> WINDOWS = new ArrayList<>();
            """ + RuntimeSourceFixture.methods("BuiltInWindowRegistry", "resolveWindowApplication")
                    .replace("WeakReference<", "java.lang.ref.WeakReference<") + """
            public static void verify() {
                var host = new AppReference(null);
                var activity = new WindowActivity();
                WINDOWS.add(new java.lang.ref.WeakReference<>(activity));
                check(resolveWindowApplication(17, 2, host) == activity.identity, "exact host recipe");
                check(resolveWindowApplication(18, 2, host) == null, "not another task");
                check(resolveWindowApplication(17, 3, host) == null, "not another profile");
                activity.identity.builtIn = "terminal";
                check(resolveWindowApplication(17, 2, host) == null, "not another built-in");
                activity.identity.builtIn = "x11";
                activity.destroyed = true;
                check(resolveWindowApplication(17, 2, host) == null, "not a destroyed host");
                WINDOWS.clear();
                var ordinary = new AppReference("ordinary");
                check(resolveWindowApplication(19, 2, ordinary) == ordinary, "ordinary fallback");
                check(resolveWindowApplication(17, 2, null) == null, "unknown profile stays unknown");
            }
            """);
    }

    @Test public void hostedIdentityAndRecipeComeOnlyFromTheLiveWindowPresentingThem() throws Exception {
        RuntimeSourceFixture.verify("""
            static class AppReference {
                final String hostedRecipe;
                AppReference(String recipe) { hostedRecipe = recipe; }
            }
            static class RecentApplicationStore { record Entry(String key) { } }
            static class TaskRepository { record TaskEntry(int taskId, int userId) { } }
            interface ApplicationSource {
                AppReference windowApplication();
                RecentApplicationStore.Entry windowRecipe();
            }
            static class Activity {
                boolean destroyed;
                int getTaskId() { return 17; }
                boolean isDestroyed() { return destroyed; }
            }
            static class WindowActivity extends Activity implements ApplicationSource {
                AppReference identity = new AppReference("calc");
                RecentApplicationStore.Entry recipe = new RecentApplicationStore.Entry("calc");
                public AppReference windowApplication() { return identity; }
                public RecentApplicationStore.Entry windowRecipe() { return recipe; }
            }
            static class AppProfile {
                static AppProfile current(Activity ignored) { return new AppProfile(); }
                boolean owns(int user) { return user == 2; }
            }
            static List<java.lang.ref.WeakReference<Activity>> WINDOWS = new ArrayList<>();
            """ + RuntimeSourceFixture.methods("BuiltInWindowRegistry",
                    "windowApplication", "applicationSource", "windowRecipe")
                    .replace("WeakReference<", "java.lang.ref.WeakReference<") + """
            public static void verify() {
                var task = new TaskRepository.TaskEntry(17, 2);
                check(windowApplication(17, 2) == null, "no window, no identity");
                var activity = new WindowActivity();
                WINDOWS.add(new java.lang.ref.WeakReference<>(activity));
                check(windowApplication(17, 2) == activity.identity, "live host identity");
                check(windowApplication(18, 2) == null, "not another task");
                check(windowApplication(17, 3) == null, "not another profile");
                check(windowRecipe(task, activity.identity) == activity.recipe, "live recipe");
                check(windowRecipe(task, new AppReference("calc")) == null, "not another application's recipe");
                check(windowRecipe(task, new AppReference("")) == null, "a host identity has no recipe");
                check(windowRecipe(task, null) == null, "an unknown identity has no recipe");
                activity.destroyed = true;
                check(windowApplication(17, 2) == null, "not a destroyed host");
                check(windowRecipe(task, activity.identity) == null, "no recipe from a destroyed host");
            }
            """);
    }

    @Test public void aHostedApplicationOwnsOnlyTheWindowsPresentingIt() throws Exception {
        RuntimeSourceFixture.verify("""
            static class AppReference {
                final String hostedRecipe;
                AppReference(String recipe) { hostedRecipe = recipe; }
            }
            static class TaskRepository {
                record TaskEntry(int taskId, int userId, boolean host) { }
            }
            static class AppProfile { boolean owns(int user) { return user == 2; } }
            static class AppLaunchTarget {
                boolean matchesTask(TaskRepository.TaskEntry task) { return task.host; }
            }
            static class BuiltInWindowRegistry {
                static Map<Integer, AppReference> windows = new HashMap<>();
                static AppReference windowApplication(int taskId, int userId) { return windows.get(taskId); }
            }
            final AppProfile profile = new AppProfile();
            final AppLaunchTarget launchTarget = new AppLaunchTarget();
            AppReference reference;
            """ + RuntimeSourceFixture.methods("AppItem", "hosted", "matchesTask") + """
            public static void verify() {
                var calc = new AppReference("calc");
                BuiltInWindowRegistry.windows.put(5, calc);
                BuiltInWindowRegistry.windows.put(6, new AppReference("editor"));
                var item = new Fixture();
                item.reference = calc;
                check(item.matchesTask(new TaskRepository.TaskEntry(5, 2, true)), "its own window");
                check(!item.matchesTask(new TaskRepository.TaskEntry(6, 2, true)), "not another application's window");
                check(!item.matchesTask(new TaskRepository.TaskEntry(7, 2, true)), "not an unidentified host window");
                check(!item.matchesTask(new TaskRepository.TaskEntry(5, 3, true)), "not another profile");
                check(!item.matchesTask(null), "no task");
                var host = new Fixture();
                host.reference = new AppReference("");
                check(host.matchesTask(new TaskRepository.TaskEntry(6, 2, true)), "a host matches its Activity");
                check(!host.matchesTask(new TaskRepository.TaskEntry(6, 2, false)), "not another Activity");
                host.reference = null;
                check(host.matchesTask(new TaskRepository.TaskEntry(7, 2, true)), "an unidentified item matches its Activity");
            }
            """);
    }
}
