package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import android.graphics.Rect;
import org.junit.Test;

public final class TaskRepositoryFocusTest {
    private static FrameworkTaskSnapshot task(int id, int display, String component, int type,
            boolean visible, boolean focused) {
        String pkg = component.substring(0, component.indexOf('/'));
        return new FrameworkTaskSnapshot(null, id, id, display, 1,
                FrameworkTaskSnapshot.WINDOWING_MODE_FULLSCREEN, type, null, null,
                component, component, pkg, pkg, 10000, pkg, new Rect(), visible, focused, null);
    }

    @Test public void focusedOwnerIsIndependentOfOrderAndComponent() {
        for (String owner : new String[]{".DesktopActivity", ".IndependentDesktopActivity",
                ".DesktopChromeActivity", ".TaskAreaBackstopActivity", ".Editor"}) {
            int type = owner.equals(".DesktopActivity") ? FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME : 1;
            var covered = task(10, 23, "com.example/.Background", 1, true, false);
            var focused = task(11, 23, BuildConfig.APPLICATION_ID + "/" + owner, type, true, true);
            for (var order : new FrameworkTaskSnapshot[][]{{covered, focused}, {focused, covered}}) {
                var tasks = TaskRepository.parseTasks(order, 23);
                assertEquals(2, tasks.size());
                assertEquals(order[0].taskId, tasks.get(0).taskId);
                for (var task : tasks) assertEquals(owner, task.taskId == 11, task.active);
            }
        }
    }

    @Test public void displayWithoutFocusedVisibleTaskDoesNotInventOne() {
        var snapshot = new FrameworkTaskSnapshot[]{
                task(1, 0, "phone.app/.Main", 1, true, true),
                task(2, 23, "guest.app/.Main", 1, true, false),
                task(3, 23, "guest.app/.Hidden", 1, false, true)};
        var all = TaskRepository.parseTasks(snapshot, -1);
        assertTrue(all.get(0).active);
        assertFalse(all.get(1).active);
        assertFalse(all.get(2).active);
        var output = TaskRepository.parseTasks(snapshot, 23);
        assertEquals(2, output.size());
        assertFalse(output.stream().anyMatch(task -> task.active));
    }
}
