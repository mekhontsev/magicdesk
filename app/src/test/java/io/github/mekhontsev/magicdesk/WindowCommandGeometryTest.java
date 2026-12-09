package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class WindowCommandGeometryTest {
    private static final String STUBS = """
            static class Rect {
                final int left, top, right, bottom;
                Rect(int l, int t, int r, int b) { left=l; top=t; right=r; bottom=b; }
            }
            static void checkBounds(Rect r) {
                check(r.left == -75 && r.top == -40 && r.right == 400 && r.bottom == 320, "lost window origin");
            }
            """;

    @Test public void savedLayoutCanRestoreAPartlyOffscreenWindow() throws Exception {
        // A saved layout reaches the restore as typed window bounds; a window partly off the
        // display keeps its origin, and only an empty window is rejected.
        RuntimeSourceFixture.verify(STUBS + """
                public static void verify() {
                    Rect window = new Rect(-75, -40, 400, 320);
                    validateGeometry(2, new int[]{17}, new Rect[]{window});
                    checkBounds(window);
                    try {
                        validateGeometry(2, new int[]{17}, new Rect[]{new Rect(400, -40, -75, 320)});
                        throw new AssertionError("empty window");
                    } catch (IllegalArgumentException expected) { }
                }
                """ + RuntimeSourceFixture.methods("TaskWindowingCommand", "validateGeometry"));
    }

    @Test public void moveAcceptsTheSameGeometryAsTheWindowSnapshot() throws Exception {
        RuntimeSourceFixture.verify(STUBS + """
                static class AppProcessCommand { static String run(String name, String args) { return args; } }
                static class TaskDisplayAreaLaunchCommand {}
                static class DesktopTaskDensity { static final int UNCHANGED = -1; }
                static class DesktopTransitionSurfaceProbe {
                    static class Reference { String commandArguments() { return ""; } }
                }
                public static void verify() {
                    String[] args = createMoveCommand(17, 0, 2, new Rect(-75, -40, 400, 320), 160).split(" ");
                    check(args.length == 9 && args[0].equals("move") && args[8].equals("160"), "wrong move shape");
                    checkBounds(TaskWindowArguments.bounds(args, 4));
                    try { TaskWindowArguments.id("-1", "display id"); throw new AssertionError("negative ID"); }
                    catch (IllegalArgumentException expected) { }
                    for (String invalid : List.of("0 0 0 1", "2 1 1 4", "0 2 4 1", "x 1 4 4")) {
                        try { TaskWindowArguments.bounds(invalid.split(" "), 0); throw new AssertionError(invalid); }
                        catch (IllegalArgumentException expected) { }
                    }
                }
                """ + arguments() + RuntimeSourceFixture.methods("TaskDisplayAreaLaunchCommand", "createMoveCommand", "hasExplicitBounds"));
    }

    private static String arguments() throws Exception {
        return "static " + RuntimeSourceFixture.nestedClass("TaskWindowArguments", "TaskWindowArguments");
    }
}
