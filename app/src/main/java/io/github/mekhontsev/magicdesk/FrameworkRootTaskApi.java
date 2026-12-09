package io.github.mekhontsev.magicdesk;

import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;

import java.util.ArrayList;
import java.util.List;

/**
 * Root Tasks created through a TaskOrganizer that never registers, so WMShell keeps organizing
 * every task surface: empty fullscreen separators, and multi-window roots that hold a window.
 * Android keeps such a root when the process that created it ends; another process can take it
 * on by its task. A root that a transaction nests in another one, such as the content root of a
 * window root, is found there; Android deletes only an empty root, so it goes before its parent.
 */
final class FrameworkRootTaskApi {
    private FrameworkRootTaskApi() { }

    static final class Root {
        final int taskId;
        final Object token;
        private final Object organizer;
        /** The launch cookie a root created here carries, or null for a root taken on by its task. */
        private final IBinder cookie;
        /** The root this one is nested in, or null for a root of its task area. */
        private final Root parent;

        private Root(Object organizer, IBinder cookie, Object task, Root parent)
                throws ReflectiveOperationException {
            this(organizer, cookie, HiddenTaskApi.getTaskId(task), HiddenTaskApi.getTaskToken(task),
                    parent);
        }

        private Root(Object organizer, IBinder cookie, int taskId, Object token, Root parent) {
            this.organizer = organizer;
            this.cookie = cookie;
            this.taskId = taskId;
            this.token = token;
            this.parent = parent;
        }

        /**
         * This root as nested in {@code parent} by a transaction that reparents it there. It is
         * found in its parent, or in its task area should Android move it out again.
         */
        Root nestedIn(final Root parent) {
            return new Root(organizer, cookie, taskId, token, parent);
        }

        boolean isPresent(final Object service) throws ReflectiveOperationException {
            if (nested() != null) return true;
            for (Object root : HiddenTaskApi.getRootTaskInfos(service, -1)) {
                if (HiddenTaskApi.getTaskId(root) == taskId
                        || cookie != null && HiddenTaskApi.hasTaskLaunchCookie(root, cookie)) return true;
                for (int child : HiddenTaskApi.getRootTaskChildTaskIds(root)) {
                    if (child == taskId) return true;
                }
            }
            return false;
        }

        private void requireEmpty(final Object task) throws ReflectiveOperationException {
            if (HiddenTaskApi.getTaskId(task) != taskId
                    || !HiddenTaskApi.isEmptyTask(task)) {
                throw new IllegalStateException("structural root has unexpected children: " + taskId);
            }
            final List<?> children = childTasks();
            if (children == null || !children.isEmpty()) {
                throw new IllegalStateException("structural root is not empty: " + taskId);
            }
        }

        /**
         * Leaf tasks under this root, bottom first, or null when the root no longer exists. An
         * empty root is a leaf of its own; a nested root's leaves are the tasks in it.
         */
        int[] leafTaskIds(final Object service) throws ReflectiveOperationException {
            if (nested() != null) {
                final int[] children = childTaskIds();
                if (children.length == 0) return new int[] {taskId};
                final int[] leaves = new int[children.length];
                for (int i = 0; i < children.length; i++) {
                    leaves[i] = children[children.length - 1 - i];
                }
                return leaves;
            }
            final Object task = self(service, -1);
            return task == null ? null : HiddenTaskApi.getRootTaskChildTaskIds(task);
        }

        /** Tasks directly in this root, top first; none when it holds none or no longer exists. */
        int[] childTaskIds() throws ReflectiveOperationException {
            final List<?> children = childTasks();
            if (children == null) return new int[0];
            final int[] ids = new int[children.size()];
            for (int i = 0; i < ids.length; i++) ids[i] = HiddenTaskApi.getTaskId(children.get(i));
            return ids;
        }

        /**
         * The roots that an organizer created directly in this one, such as a window root's
         * content root: tasks without an intent of their own, as Android creates them for an
         * organizer. Each can be read and deleted as a nested root.
         */
        List<Root> nestedRoots() throws ReflectiveOperationException {
            final List<Root> roots = new ArrayList<>();
            final List<?> children = childTasks();
            if (children == null) return roots;
            for (final Object child : children) {
                final Intent intent = HiddenTaskApi.getTaskBaseIntent(child);
                if (intent != null && intent.getComponent() != null) continue;
                roots.add(new Root(newOrganizer(), null, child, this));
            }
            return roots;
        }

        /** Whether this root holds no task any more, or no longer exists. */
        boolean isEmpty(final Object service) throws ReflectiveOperationException {
            final Object task = self(service, -1);
            if (task == null) return true;
            final List<?> children = childTasks();
            return HiddenTaskApi.isEmptyTask(task) && children != null && children.isEmpty();
        }

        boolean isOwnedEmptyRootOn(final Object service, int displayId) throws ReflectiveOperationException {
            final Object task = self(service, displayId);
            if (task == null) return false;
            requireEmpty(task);
            return true;
        }

        boolean close(final Object service) throws ReflectiveOperationException {
            final Object task = self(service, -1);
            if (task == null) return true;
            requireEmpty(task);
            return (Boolean) organizer.getClass().getMethod("deleteRootTask",
                    FrameworkRuntime.current().windowing().tokenClass()).invoke(organizer, token);
        }

        private Object self(final Object service, final int displayId)
                throws ReflectiveOperationException {
            final Object nested = nested();
            if (nested != null) return nested;
            return cookie != null ? find(service, displayId, cookie) : findTask(service, displayId, taskId);
        }

        /** This root in its parent, or null when it is no nested root or left its parent. */
        private Object nested() throws ReflectiveOperationException {
            if (parent == null) return null;
            final List<?> siblings = parent.childTasks();
            if (siblings == null) return null;
            for (final Object sibling : siblings) {
                if (HiddenTaskApi.getTaskId(sibling) == taskId) return sibling;
            }
            return null;
        }

        /**
         * The tasks directly in this root, top first, or null where Android lists none: for a
         * task that no organizer created. A root that no longer exists holds none.
         */
        private List<?> childTasks() throws ReflectiveOperationException {
            final Object children = organizer.getClass().getMethod("getChildTasks",
                    FrameworkRuntime.current().windowing().tokenClass(), int[].class)
                    .invoke(organizer, token, null);
            return children instanceof List<?> list ? list : null;
        }
    }

    static Root create(final Object service, final int displayId, final int windowingMode)
            throws ReflectiveOperationException {
        final Object organizer = newOrganizer();
        final IBinder cookie = new Binder();
        // Do not registerOrganizer(): the system continues to own all task surfaces.
        organizer.getClass().getMethod("createRootTask", int.class, int.class, IBinder.class)
                .invoke(organizer, displayId, windowingMode, cookie);
        // The Binder call commits creation synchronously; no settling wait is needed.
        final Object task = find(service, displayId, cookie);
        if (task == null) { throw new IllegalStateException("structural root was not created"); }
        return new Root(organizer, cookie, task, null);
    }

    /**
     * A root of a display that an organizer created and that this process takes on by its task,
     * such as one whose creator ended, or null when the display has no such root. Android lets
     * any organizer read and delete a root that an organizer created.
     */
    static Root existing(final Object service, final int displayId, final int rootTaskId)
            throws ReflectiveOperationException {
        final Object task = findTask(service, displayId, rootTaskId);
        if (task == null) return null;
        return new Root(newOrganizer(), null, task, null);
    }

    private static Object newOrganizer() throws ReflectiveOperationException {
        return Class.forName("android.window.TaskOrganizer").getConstructor().newInstance();
    }

    private static Object find(Object service, int displayId, IBinder cookie)
            throws ReflectiveOperationException {
        return HiddenTaskApi.findByLaunchCookie(HiddenTaskApi.getRootTaskInfos(service, displayId), cookie);
    }

    private static Object findTask(Object service, int displayId, int taskId)
            throws ReflectiveOperationException {
        for (final Object task : HiddenTaskApi.getRootTaskInfos(service, displayId)) {
            if (HiddenTaskApi.getTaskId(task) == taskId) { return task; }
        }
        return null;
    }
}
