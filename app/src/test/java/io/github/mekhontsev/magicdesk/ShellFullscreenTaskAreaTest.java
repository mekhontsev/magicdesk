package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class ShellFullscreenTaskAreaTest {
    @Test
    public void activationRetainsFullscreenBackgroundThroughOwnershipAdapter()
            throws ReflectiveOperationException {
        final DesktopWorkspaceCommand command = DesktopWorkspaceCommand.create(
                DesktopWorkspaceCommand.ACTIVATE, 4, 21, new int[]{21});
        final int[] taskIds = topology().desktopFocusTasks(
                new HiddenTaskApi.DisplayTasks(new TaskService(), 4), command.backToFrontTaskIds);
        assertArrayEquals(new int[]{21}, taskIds);
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        21, 10, taskIds, Collections.singleton(30),
                        Collections.emptyList(), 30, true);
        assertEquals(30, order.fullscreenTaskId);
        assertArrayEquals(new int[]{21}, order.freeformTaskIds);
    }

    @Test
    public void preservesExplicitWorkspaceWithoutAddingHome()
            throws ReflectiveOperationException {
        assertArrayEquals(
                new int[]{21, 22},
                topology().desktopFocusTasks(
                        new HiddenTaskApi.DisplayTasks(new TaskService(), 4), new int[]{21, 22}));
    }

    @Test
    public void preservesExplicitConcealedAndVisiblePartition()
            throws ReflectiveOperationException {
        final TaskService service = new TaskService();
        final var tasks = new HiddenTaskApi.DisplayTasks(service, 4);
        assertArrayEquals(new int[]{21, 10, 22},
                topology().desktopFocusTasks(tasks, new int[]{21, 10, 22}));
        assertEquals(1, service.reads);
    }

    @Test public void planUsesOneSnapshotAndNextPhaseSeesTaskRemoval() throws Exception {
        final TaskService service = new TaskService();
        final var first = new HiddenTaskApi.DisplayTasks(service, 4);
        assertEquals(0, service.reads);
        Object old = first.require(22);
        service.tasks = List.of(new Task(21), new Task(10));
        assertSame(old, first.require(22));
        assertNull(first.find(99));
        assertEquals(1, service.reads);
        final var next = new HiddenTaskApi.DisplayTasks(service, 4);
        assertThrows(IllegalStateException.class, () -> next.require(22));
        assertEquals(2, service.reads);
    }

    private static ShellFullscreenTaskArea topology() {
        final ShellDesktopTaskOwnership ownership = new ShellDesktopTaskOwnership();
        ownership.configure(4);
        ownership.markDesktopHost(10);
        ownership.markDesktop(21);
        ownership.markDesktop(22);
        return new ShellFullscreenTaskArea(ownership, new ShellDesktopSurfaceOrder(),
                (displayId, taskId, window) -> false);
    }

    public static final class TaskService {
        List<Task> tasks = Arrays.asList(new Task(21), new Task(22), new Task(10));
        int reads;

        public List<Task> getTasks(final int limit, final boolean filtered,
                final boolean keepExtras, final int displayId) {
            assertEquals(4, displayId);
            reads++;
            return tasks;
        }
    }

    public static final class Task {
        public final int taskId;
        public final int displayId = 4;
        public final Configuration configuration = new Configuration();

        Task(final int taskId) {
            this.taskId = taskId;
        }
    }

    public static final class Configuration {
        public final WindowConfiguration windowConfiguration = new WindowConfiguration();
    }

    public static final class WindowConfiguration {
        public int getActivityType() {
            return FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD;
        }
    }
}
