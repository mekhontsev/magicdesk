package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.os.Bundle;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class WindowReturnTest {
    public static class Ordering {
        final List<String> operations = new ArrayList<>();
        public void setBounds(Object task, Rect bounds) { operations.add("bounds"); }
        public void setWindowingMode(Object task, int mode) { operations.add("mode " + mode); }
        public void reorder(Object task, boolean front) { operations.add(front ? "front" : "back"); }
    }

    public static class Placement extends Ordering {
        public void startTask(int taskId, Bundle options) { operations.add("move " + taskId); }
    }

    @Test public void movingBackMustNotLeaveTheApplicationOverLinux() throws Exception {
        var api = FrameworkWindowingApi.inspect(Object.class, Placement.class, false);
        assertTrue(api.canStartTask());
        assertFalse(FrameworkWindowingApi.inspect(Object.class, Placement.class).available());
        var transaction = new Placement();
        WindowTaskLease.configureReturn(api, transaction, this, 83, new Bundle(), null);
        assertEquals(List.of("move 83", "back"), transaction.operations);
        transaction = new Placement();
        WindowTaskLease.configureReturn(api, transaction, this, 83, new Bundle(), new Rect());
        assertEquals(List.of("mode 5", "bounds", "move 83", "back"), transaction.operations);
    }

    @Test public void earlierOrganizerCanReorderWithoutResubmittingTheMove() throws Exception {
        var api = FrameworkWindowingApi.inspect(Object.class, Ordering.class, false);
        assertTrue(api.available());
        assertFalse(api.canStartTask());
        var transaction = new Ordering();
        WindowTaskLease.configureReturn(api, transaction, this, 24, new Bundle(), null);
        assertEquals(List.of("back"), transaction.operations);
    }
}
