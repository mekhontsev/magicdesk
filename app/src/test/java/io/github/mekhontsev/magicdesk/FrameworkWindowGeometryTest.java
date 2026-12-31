package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import java.nio.file.Files;
import java.nio.file.Path;

public final class FrameworkWindowGeometryTest {
    @Test public void unitPlacementPreservesExactRollbackAndAvoidsScaleOnlyCommit() throws Exception {
        verify("""
                driver.unit = true;
                Task task = new Task(); task.scale = .5687943f;
                task.bounds = new Rect(353,153,2233,1563);
                var saved = FrameworkWindowGeometry.capture(task);
                check(saved.displayBounds().right == 1422 && saved.displayBounds().bottom == 955,
                        "wrong footprint");
                var plan = FrameworkWindowGeometry.plan(task, new Rect(640,400,1920,1200));
                check(plan.scale == 1 && plan.logicalBounds.right == 1920, "contents should fit");
                check(saved.scale == task.scale && saved.logicalBounds.right == 2233, "rollback rescaled");
                var same = FrameworkWindowGeometry.plan(task, task.bounds);
                check(same.scale == task.scale && same.logicalBounds.right != 2233, "scale-only commit");
                """);
    }

    @Test public void readableScaleWithoutGeometryWriterUsesAndroidBoundsThroughout() throws Exception {
        verify("""
                Task task = new Task(); task.scale = .5f;
                task.bounds = new Rect(10,20,810,620);
                driver.scaled = false; // No complete WCT writer; TaskInfo still exposes .5.
                var observedPlan = FrameworkWindowGeometry.capture(task);
                check(observedPlan.scale == 1 && observedPlan.displayBounds().right == 810,
                        "read-only firmware changed observed coordinates");
                var plan = FrameworkWindowGeometry.plan(task, task.bounds, .75f);
                plan.apply(new FrameworkWindowingApi(), new Object(), new Object());
                FrameworkWindowGeometry.finishPlacement(new Object(), 7, 42, task.bounds);
                check(plan.scale == 1 && applied.right == 810 && applied.bottom == 620
                        && writes == 1 && driver.transaction == null, "ordinary placement changed");
                check(barriers == 0 && samples == 0 && checks == 0 && resizes == 0, "extra placement work");
                """);
    }
    @Test public void repeatedScaleConversionRetainsFootprintAndOriginalContentScale() throws Exception {
        verify("""
                Task task = new Task(); task.scale = .5f;
                task.bounds = new Rect(100,120,1100,920);
                float retained = FrameworkWindowGeometry.capture(task).scale;
                task.scale = .75f;
                Rect footprint = FrameworkWindowGeometry.capture(task).displayBounds();
                var first = FrameworkWindowGeometry.plan(task, footprint, retained);
                first.apply(new FrameworkWindowingApi(),new Object(),new Object());
                check(first.scale == .5f && applied.left == 100 && applied.top == 120
                        && applied.right == 1600 && applied.bottom == 1320,
                        "scale conversion changed origin or failed to resize logical content");
                check(first.displayBounds().right == footprint.right
                        && first.displayBounds().bottom == footprint.bottom,
                        "scale conversion changed the chosen footprint");
                task.bounds = first.logicalBounds; task.scale = .4f;
                footprint = FrameworkWindowGeometry.capture(task).displayBounds();
                var second = FrameworkWindowGeometry.plan(task, footprint, retained);
                second.apply(new FrameworkWindowingApi(),new Object(),new Object());
                check(second.scale == .5f && applied.left == 100 && applied.top == 120
                        && applied.right == 1300 && applied.bottom == 1080,
                        "next gesture reused the previous scaled size or forced identity scale");
                check(second.displayBounds().right == footprint.right
                        && second.displayBounds().bottom == footprint.bottom && writes == 2,
                        "repeated conversion requires another geometry correction");
                """);
    }

    @Test public void fullscreenRestoreUsesRetainedScaleInItsFirstTransaction() throws Exception {
        verify("""
                Task task = new Task(); task.mode = 1; task.scale = 1;
                Rect bounds = new Rect(1280, 677, 2560, 1355);
                var plan = FrameworkWindowGeometry.plan(task, bounds, .5576389f);
                plan.apply(new FrameworkWindowingApi(), new Object(), new Object());
                check(plan.scale == .5576389f && applied.right == 3576 && applied.bottom == 1893,
                        "restore used fullscreen scale instead of retained freeform geometry");
                observed = new FrameworkTaskSnapshot(); observed.windowScale = plan.scale;
                observed.bounds = plan.displayBounds();
                FrameworkWindowGeometry.finishPlacement(new Object(), 7, 42, bounds);
                check(resizes == 0, "known restore geometry required another visible resize");
                check(FrameworkWindowGeometry.capture(task).scale == 1, "fullscreen observation was scaled");
                """);
    }

    @Test public void retainedScaleCannotOverrideDisabledOrStandardGeometry() throws Exception {
        verify("""
                Task task = new Task(); task.mode = 1;
                Rect bounds = new Rect(10, 20, 810, 620);
                driver.scaled = false;
                check(FrameworkWindowGeometry.plan(task, bounds, .5f).scale == 1,
                        "standard path used retained vendor scale");
                driver.scaled = true; FrameworkWindowGeometry.initialize(false);
                check(FrameworkWindowGeometry.plan(task, bounds, .5f).scale == 1,
                        "disabled geometry used retained vendor scale");
                FrameworkWindowGeometry.initialize(true);
                try { FrameworkWindowGeometry.plan(task, bounds, Float.NaN);
                    throw new AssertionError("invalid retained scale accepted"); }
                catch (IllegalStateException expected) { }
                """);
    }

    @Test public void explicitPlacementAndRollbackShareOneCoordinateBoundary() throws Exception {
        verify("""
                Task task = new Task(); task.scale = .5f;
                task.bounds = new Rect(30, 40, 1230, 840);
                FrameworkWindowGeometry.Plan saved = FrameworkWindowGeometry.capture(task);
                check(saved.scale == .5f && saved.displayBounds().right == 630, "capture lost scale");
                FrameworkWindowGeometry.Plan plan = FrameworkWindowGeometry.plan(task, new Rect(10, 20, 810, 620));
                check(plan.logicalBounds.right == 1610 && plan.logicalBounds.bottom == 1220,
                        "requested display geometry not converted");
                Object transaction = new Object(), token = new Object();
                plan.apply(new FrameworkWindowingApi(), transaction, token);
                check(driver.transaction == transaction && driver.token == token && driver.scale == .5f,
                        "scale is not in bounds transaction");
                check(applied.right == 1610 && writes == 1, "logical bounds not published");
                task.scale = .8f;
                saved.apply(new FrameworkWindowingApi(), transaction, token);
                check(applied.right == 1230 && driver.scale == .5f, "rollback used destination scale");
                task.mode = 1;
                check(FrameworkWindowGeometry.capture(task).scale == 1, "fullscreen was scaled");
                task.mode = 5; task.scale = Float.NaN;
                try { FrameworkWindowGeometry.plan(task, new Rect(1,2,3,4)); throw new AssertionError("unknown scale accepted"); }
                catch (IllegalStateException expected) { }
                """);
    }

    @Test public void finalizesAtMostOnceAndPreservesExplicitFailure() throws Exception {
        verify("""
                observed = new FrameworkTaskSnapshot(); observed.windowScale = .5f;
                observed.bounds = new Rect(0,0,400,300);
                Rect requested = new Rect(0,0,800,600);
                FrameworkWindowGeometry.finishPlacement(new Object(), 7, 42, requested);
                check(barriers == 1 && samples == 1 && resizes == 1 && checks == 1, "unexpected placement loop");
                observed.bounds = requested;
                FrameworkWindowGeometry.finishPlacement(new Object(), 7, 42, requested);
                check(samples == 2 && resizes == 1 && checks == 1, "matching geometry was queried again");
                observed.windowScale = Float.NaN;
                try { FrameworkWindowGeometry.finishPlacement(new Object(),7,42,requested);
                    throw new AssertionError("unknown geometry accepted"); }
                catch (IllegalStateException expected) { }
                check(resizes == 1 && checks == 1, "unknown geometry submitted");
                observed.windowScale = .5f; observed.bounds = new Rect(0,0,400,300); reject = true;
                try { FrameworkWindowGeometry.finishPlacement(new Object(),7,42,requested);
                    throw new AssertionError("failed resize acknowledged"); }
                catch (IllegalStateException expected) { }
                check(resizes == 2 && checks == 1, "failed resize replayed");
                """);
    }

    @Test public void verificationUsesCommittedBoundsUnlessAChangeIsPending() throws Exception {
        verify("""
                Rect requested = new Rect(0,0,800,600);
                observed = new FrameworkTaskSnapshot(); observed.windowScale = 1f;
                observed.bounds = new Rect(0,0,850,650);
                FrameworkWindowGeometry.finishPlacement(new Object(),7,42,requested);
                check(samples == 1 && checks == 0 && resizes == 0, "system minimum queried twice");
                observed.bounds = new Rect(0,0,799,600);
                FrameworkWindowGeometry.finishPlacement(new Object(),7,42,requested);
                check(samples == 2 && checks == 1 && resizes == 0, "premature unit-scale success");
                observed.bounds = new Rect(0,0,850,650);
                driver.unit = true; observed.windowScale = .5f;
                FrameworkWindowGeometry.finishPlacement(new Object(),7,42,requested);
                check(samples == 3 && checks == 2 && resizes == 1, "missed reflow or post-resize check");
                """);
    }

    @Test public void standardAndDisabledPathsDoNotAddQueriesOrTransactions() throws Exception {
        verify("""
                driver.scaled = false;
                FrameworkWindowGeometry.finishPlacement(new Object(),7,42,new Rect(0,0,800,600));
                check(barriers == 0 && samples == 0 && resizes == 0 && checks == 0, "identity path changed");
                driver.scaled = true; FrameworkWindowGeometry.initialize(false);
                FrameworkWindowGeometry.finishPlacement(new Object(),7,42,new Rect(0,0,800,600));
                Task task = new Task(); task.scale = .5f;
                var plan = FrameworkWindowGeometry.plan(task, new Rect(10,20,810,620));
                plan.apply(new FrameworkWindowingApi(),new Object(),new Object());
                check(plan.scale == 1 && applied.right == 810 && driver.transaction == null,
                        "disabled adapter changed native coordinates");
                check(barriers == 0 && samples == 0 && resizes == 0 && checks == 0, "disabled path queried");
                """);
    }

    private static void verify(String scenario) throws Exception {
        String source = Files.readString(Path.of(RuntimeSourceFixture.MAIN + "FrameworkWindowGeometry.java"));
        RuntimeSourceFixture.verify("""
                static class Rect {
                    int left, top, right, bottom;
                    Rect() { }
                    Rect(int l,int t,int r,int b) { left=l; top=t; right=r; bottom=b; }
                    public boolean equals(Object other) {
                        return other instanceof Rect r && left==r.left && top==r.top && right==r.right && bottom==r.bottom;
                    }
                    public int hashCode(){return java.util.Objects.hash(left,top,right,bottom);}
                }
                static class Task { int mode=5; float scale=1; Rect bounds=new Rect(); }
                static class HiddenTaskApi {
                    static int getTaskWindowingMode(Object task) { return ((Task)task).mode; }
                    static Rect readBounds(Object task) { return ((Task)task).bounds; }
                }
                static class Driver {
                    boolean scaled=true, unit; Object transaction, token; float scale;
                    boolean prefersUnitScale(){return unit;}
                    boolean hasScaledWindows() { return scaled; }
                    float taskScale(Object task) { return ((Task)task).scale; }
                    void prepareTaskGeometry(Object tx,Object target,float value) {
                        transaction=tx; token=target; scale=value;
                    }
                    String geometryDiagnostic() { return "fixture"; }
                }
                static final Driver driver = new Driver();
                static class PlatformDrivers {
                    static PlatformDrivers current() { return new PlatformDrivers(); }
                    Driver windowing() { return driver; }
                }
                static int writes, barriers, samples, resizes, checks;
                static Rect applied;
                static boolean reject;
                static class FrameworkWindowingApi {
                    Class<?> tokenClass() { return Object.class; }
                    void setBounds(Object tx,Object token,Rect bounds) { writes++; applied=bounds; }
                }
                static class FrameworkWindowCommitBarrier {
                    static void awaitSystemTransitions() { barriers++; }
                }
                static class FrameworkTaskSnapshot {
                    static final int WINDOWING_MODE_FREEFORM=5;
                    int windowingMode=5; float windowScale; Rect bounds;
                }
                static FrameworkTaskSnapshot observed;
                static class FrameworkTaskSnapshotSource {
                    static FrameworkTaskSnapshot findTask(Object service,int display,int task) { samples++; return observed; }
                }
                static class TaskDisplayAreaLaunchCommand {
                """ + RuntimeSourceFixture.methods("TaskDisplayAreaLaunchCommand", "satisfiesRequestedBounds") + """
                    static void waitForTaskFreeformBounds(Object service,int display,int task,Rect bounds) { checks++; }
                }
                static class TaskWindowingCommand {
                    static void resizeBounds(Object service,int display,int[] tasks,Rect[] bounds) {
                        resizes++; if (reject) throw new IllegalStateException("firmware rejected geometry");
                        check(display==7 && tasks.length==1 && tasks[0]==42 && bounds.length==1, "target changed");
                    }
                }
                static class TaskWindowGeometry {
                """ + RuntimeSourceFixture.methods("TaskWindowGeometry", "validScale", "displayBounds",
                        "logicalBounds", "scaledSize", "edge") + "}\n"
                + source.substring(source.indexOf("final class FrameworkWindowGeometry"))
                        .replaceFirst("final class FrameworkWindowGeometry", "static final class FrameworkWindowGeometry")
                + "public static void verify() throws Exception { " + scenario + " }");
    }
}
