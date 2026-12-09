package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class DesktopLaunchModeTest {
    @Test
    public void mapsNativeFreeformToWindowedAutomationMode() {
        assertEquals("windowed",
                DesktopLaunchMode.semanticWindowingMode("freeform"));
        assertEquals("fullscreen",
                DesktopLaunchMode.semanticWindowingMode("fullscreen"));

        assertTrue(DesktopLaunchMode.matchesWindowingMode(
                "windowed", "freeform"));
        assertTrue(DesktopLaunchMode.matchesWindowingMode(
                "freeform", "freeform"));
        assertFalse(DesktopLaunchMode.matchesWindowingMode(
                "fullscreen", "freeform"));
    }

    @Test
    public void captionlessMaximizedWindowIsWindowedForAutomation() {
        final TaskRepository.TaskEntry captionless = task(7, 7);
        assertEquals("windowed", DesktopLaunchMode.semanticWindowingMode(captionless));
        assertTrue(DesktopLaunchMode.matchesWindowingMode("windowed", captionless));
        assertTrue(DesktopLaunchMode.matchesWindowingMode("multi-window", captionless));
        assertFalse(DesktopLaunchMode.matchesWindowingMode("fullscreen", captionless));
        // A multi-window task inside another root, such as a split screen, is no Desktop window.
        final TaskRepository.TaskEntry nested = task(3, 7);
        assertEquals("multi-window", DesktopLaunchMode.semanticWindowingMode(nested));
        assertFalse(DesktopLaunchMode.matchesWindowingMode("windowed", nested));
    }

    private static TaskRepository.TaskEntry task(final int rootTaskId, final int taskId) {
        return new TaskRepository.TaskEntry(rootTaskId, taskId, 0, "example.app",
                "example.app/.Main", "example.app/.Main", "multi-window",
                new android.graphics.Rect(0, 105, 3392, 2273),
                FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD, 240, false, true, true, 0, 1);
    }
}
