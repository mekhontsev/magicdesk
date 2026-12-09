package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class FrameworkRootTaskApiTest {
    @Test
    public void deletesOnlyTheRetainedEmptyRoot() throws Exception {
        verify("""
                check(root.close(service), "empty root deletion failed");
                check(organizer.deleted == task.token, "wrong token deleted");
                organizer.deleted = null;
                service.tasks.clear();
                check(root.close(service), "already removed root must be complete");
                check(!root.isPresent(service), "absent root still present");
                Task parent = new Task();
                parent.id++;
                parent.children = new int[]{root.taskId};
                service.tasks.add(parent);
                check(root.isPresent(service), "nested task mistaken for a deleted separator");
                check(organizer.deleted == null, "deleted an absent root");
                """);
    }

    @Test
    public void refusesApplicationOrEvenEmptyChildTasks() throws Exception {
        verify("""
                task.empty = false;
                try { root.close(service); throw new AssertionError("application task deleted"); }
                catch (IllegalStateException expected) { }
                task.empty = true;
                organizer.children = List.of(new Object());
                try { root.close(service); throw new AssertionError("child task deleted"); }
                catch (IllegalStateException expected) { }
                check(organizer.deleted == null, "unsafe delete reached organizer");
                """);
    }

    @Test
    public void ownershipRequiresCookieAndTaskIdentity() throws Exception {
        verify("""
                task.cookie = new IBinder();
                check(root.close(service), "unowned replacement must not be touched");
                check(organizer.deleted == null, "deleted another owner's task");
                task.cookie = cookie;
                task.id++;
                try { root.close(service); throw new AssertionError("task identity changed"); }
                catch (IllegalStateException expected) { }
                check(organizer.deleted == null, "deleted wrong identity");
                """);
    }

    @Test
    public void aRootTakenOnByItsTaskIsFoundAndDeletedByItsTask() throws Exception {
        verify("""
                // A root whose creator ended carries a cookie that this process never had.
                Root adopted = new Root(organizer, null, task, null);
                Task other = new Task();
                other.id = 7;
                service.tasks.add(0, other);
                check(adopted.leafTaskIds(service) == task.children, "the root was not found by its task");
                check(adopted.isPresent(service), "a root taken on by its task was absent");
                check(adopted.close(service) && organizer.deleted == task.token,
                        "a root taken on by its task was not deleted");
                organizer.deleted = null;
                service.tasks.remove(task);
                check(adopted.close(service) && organizer.deleted == null,
                        "a root that went was deleted again");
                check(adopted.leafTaskIds(service) == null && adopted.isEmpty(service),
                        "a root that went still had leaves");
                check(!adopted.isPresent(service), "a root without a cookie matched another task");
                """);
    }

    @Test
    public void aContentRootIsReadInItsWindowRootAndGoesBeforeIt() throws Exception {
        verify("""
                // A window root holds its frame and, above it, the content root that an
                // organizer created at the task area and a transaction then nested in it.
                Task frame = new Task();
                frame.id = 50;
                frame.intent = new Intent("frame");
                Task content = new Task();
                content.id = 51;
                content.cookie = new IBinder();
                Task app = new Task();
                app.id = 52;
                app.intent = new Intent("app");
                organizer.nested.put(task.token, List.of(content, frame));
                organizer.nested.put(content.token, List.of(app));
                List<Root> nested = root.nestedRoots();
                check(nested.size() == 1 && nested.get(0).taskId == 51,
                        "the content root was not the window root's only nested root");
                Root contentRoot = new Root(organizer, content.cookie, content, null).nestedIn(root);
                check(contentRoot.isPresent(service), "a content root outside the task area was absent");
                check(Arrays.equals(contentRoot.leafTaskIds(service), new int[] {52}),
                        "the content root's leaf was not its application");
                check(!contentRoot.isEmpty(service), "a content root with its application was empty");
                try { contentRoot.close(service); throw new AssertionError("application deleted"); }
                catch (IllegalStateException expected) { }
                check(organizer.deleted == null, "a content root with its application reached deletion");
                try { root.close(service); throw new AssertionError("window root deleted"); }
                catch (IllegalStateException expected) { }
                check(organizer.deleted == null, "a window root with its content reached deletion");

                organizer.nested.put(content.token, List.of());
                check(Arrays.equals(contentRoot.leafTaskIds(service), new int[] {51}),
                        "an empty content root was not its own leaf");
                check(contentRoot.isEmpty(service), "an empty content root held a task");
                check(contentRoot.close(service) && organizer.deleted == content.token,
                        "the empty content root was not deleted");
                organizer.deleted = null;
                organizer.nested.put(task.token, List.of(frame));
                check(!contentRoot.isPresent(service) && contentRoot.close(service)
                        && organizer.deleted == null, "a deleted content root was deleted again");
                organizer.nested.put(task.token, List.of());
                check(root.close(service) && organizer.deleted == task.token,
                        "the emptied window root was not deleted");
                """);
    }

    @Test
    public void aContentRootThatLeftItsWindowRootIsFoundInItsTaskArea() throws Exception {
        verify("""
                Task content = new Task();
                content.id = 51;
                content.cookie = new IBinder();
                Root contentRoot = new Root(organizer, content.cookie, content, null).nestedIn(root);
                organizer.nested.put(task.token, List.of());
                check(!contentRoot.isPresent(service), "a content root nowhere was present");
                service.tasks.add(content);
                check(contentRoot.isPresent(service), "a content root back in its task area was absent");
                check(contentRoot.close(service) && organizer.deleted == content.token,
                        "a content root back in its task area was not deleted");
                """);
    }

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("""
                static class IBinder { }
                static class Intent {
                    final String component;
                    Intent(String component) { this.component = component; }
                    String getComponent() { return component; }
                }
                static class Task {
                    int id = 42;
                    Object token = new Object();
                    IBinder cookie;
                    Intent intent;
                    boolean empty = true;
                    int[] children = {};
                }
                static class Service { List<Task> tasks = new ArrayList<>(); }
                public static class Organizer {
                    Object deleted;
                    List<?> children = List.of();
                    /** The tasks in the roots that an organizer created, by token. */
                    Map<Object, List<?>> nested = new HashMap<>();
                    public List<?> getChildTasks(Object token, int[] types) {
                        return nested.getOrDefault(token, children);
                    }
                    public boolean deleteRootTask(Object token) { deleted = token; return true; }
                }
                static Organizer sOrganizer;
                static Object newOrganizer() { return sOrganizer; }
                static class HiddenTaskApi {
                    static Intent getTaskBaseIntent(Object task) { return ((Task)task).intent; }
                    static int getTaskId(Object task) { return ((Task)task).id; }
                    static int[] getRootTaskChildTaskIds(Object task) { return ((Task)task).children; }
                    static Object getTaskToken(Object task) { return ((Task)task).token; }
                    static boolean isEmptyTask(Object task) { return ((Task)task).empty; }
                    static Object findByLaunchCookie(List<?> tasks, IBinder cookie) {
                        return tasks.stream().filter(t -> hasTaskLaunchCookie(t, cookie)).findFirst().orElse(null);
                    }
                    static boolean hasTaskLaunchCookie(Object task, IBinder cookie) {
                        return ((Task)task).cookie == cookie;
                    }
                    static List<?> getRootTaskInfos(Object service, int display) {
                        return ((Service)service).tasks;
                    }
                }
                static class FrameworkRuntime {
                    static FrameworkRuntime current() { return new FrameworkRuntime(); }
                    FrameworkRuntime windowing() { return this; }
                    Class<?> tokenClass() { return Object.class; }
                }
                """ + RuntimeSourceFixture.nestedClass("FrameworkRootTaskApi", "Root")
                + RuntimeSourceFixture.methods("FrameworkRootTaskApi", "find", "findTask") + """
                public static void verify() throws Exception {
                    Service service = new Service();
                    Organizer organizer = new Organizer();
                    sOrganizer = organizer;
                    IBinder cookie = new IBinder();
                    Task task = new Task();
                    task.cookie = cookie;
                    service.tasks.add(task);
                    Root root = new Root(organizer, cookie, task, null);
                """ + scenario + "}\n");
    }
}
