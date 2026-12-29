package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.os.Bundle;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class WindowReturnTest {
    @Test public void intentCanBringBorrowedTaskBackDuringItsReturn() throws Exception {
        RuntimeSourceFixture.verify("""
                static final Object service = new Object(), identity = new Object();
                static final int window = 90;
                static class Display { static final int DEFAULT_DISPLAY = 0; }
                static class Rect {}
                static class DesktopDisplayInfo { int id; String uniqueId; }
                static class FrameworkTaskSnapshot {
                    static final int ACTIVITY_TYPE_STANDARD = 1, WINDOWING_MODE_FREEFORM = 5;
                    int userId = 10, taskId = 83, displayId = 0, activityType = 1, windowingMode = 1;
                    String packageName = "app";
                    Rect bounds;
                }
                static final FrameworkTaskSnapshot origin = new FrameworkTaskSnapshot();
                static final String originDisplay = "phone";
                static Object resident = identity, redirect = identity;
                static int moves, commits;
                static boolean persistent;
                static class HiddenTaskApi {
                    static Object findTask(Object s, int display, int task) {
                        check(display == window && task == 83, "looked up an unrelated task");
                        return resident;
                    }
                    static Object getTaskToken(Object t) { return t; }
                    static String getTaskPackage(Object t) { return "app"; }
                    static int getTaskActivityType(Object t) { return 1; }
                    static int getTaskUserId(Object t) { return 10; }
                }
                static class FrameworkActivityLaunchApi {
                    static class Options { Object toBundle() { return this; } }
                    static Options options(int dest, boolean full, Rect bounds) {
                        check(dest == 0 && full, "lost origin");
                        return new Options();
                    }
                    static void startExisting(Object s, int id, Options options) { throw new AssertionError(); }
                }
                static class Placement {
                    boolean canStartTask() { return true; }
                    Object tokenIdentity(Object token) { return token; }
                    Object newTransaction() { return new Object(); }
                    Class<?> transactionClass() { return Object.class; }
                }
                static final Placement placement = new Placement();
                static void configureReturn(Placement api, Object tx, Object token, int id, Object options, Rect bounds) {
                    check(token == identity && resident == identity && id == 83, "moved a replacement");
                }
                static class ShellWindowTransitionExecutor {
                    static void applyHierarchy(Object s, Class<?> type, Object tx) {
                        moves++;
                        resident = null;
                    }
                }
                static class FrameworkWindowCommitBarrier {
                    static void awaitSystemTransitions() {
                        if (++commits == 1 || persistent) resident = redirect;
                    }
                }
                """ + RuntimeSourceFixture.methods("WindowTaskLease", "returnTask", "borrowedToken", "moveBack") + """
                public static void verify() throws Exception {
                    for (Object target : new Object[]{identity, null, new Object()}) {
                        moves = commits = 0;
                        resident = identity;
                        redirect = target;
                        new Fixture().returnTask(new DesktopDisplayInfo[0]);
                        check(moves == (target == identity ? 2 : 1) && commits == moves,
                                "return did not converge or replayed a completed move");
                    }
                    for (Object target : new Object[]{identity, null, new Object()}) {
                        moves = commits = 0;
                        resident = null;
                        redirect = target;
                        new Fixture().returnTask(new DesktopDisplayInfo[0]);
                        check(moves == (target == identity ? 1 : 0) && commits == moves + 1,
                                "trusted a transient absence or moved a replacement task");
                    }
                    persistent = true;
                    moves = commits = 0;
                    resident = redirect = identity;
                    try {
                        new Fixture().returnTask(new DesktopDisplayInfo[0]);
                        throw new AssertionError("released a display still holding the original task");
                    } catch (IllegalStateException expected) {
                        check(moves == 2 && commits == 2, "unbounded task return");
                    }
                }
                """);
    }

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
