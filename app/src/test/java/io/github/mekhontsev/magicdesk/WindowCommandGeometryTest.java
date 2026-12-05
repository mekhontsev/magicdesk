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
        RuntimeSourceFixture.verify(STUBS + """
                static void applyFreeformLayout(int displayId, int[] ids, Rect[] bounds, boolean reorder) {
                    check(displayId == 2 && ids.length == 1 && ids[0] == 17 && reorder, "wrong restore target");
                    checkBounds(bounds[0]);
                }
                public static void verify() throws Exception {
                    restoreLayout(2, new String[]{"restore-layout", "2", "17", "-75", "-40", "400", "320"});
                }
                """ + arguments() + RuntimeSourceFixture.methods("TaskWindowingCommand", "restoreLayout"));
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
