package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopCloseFailureTest {
    @Test
    public void closeContinuesAfterEachCleanupFailureWithoutReopening() throws Exception {
        RuntimeSourceFixture.verify("""
                static final String TAG = "test";
                static final List<String> events = new ArrayList<>();
                static String failure;
                static int active, completions;
                static boolean selectedRecovery, expectedRecovery;
                static void step(String name) {
                    events.add(name);
                    if (name.equals(failure)) throw new IllegalStateException(name);
                }
                static class Display { static final int DEFAULT_DISPLAY = 0, INVALID_DISPLAY = -1; }
                interface CompletionCallback { void onComplete(boolean success); }
                static class DesktopDisplayOutput {
                    enum Kind { WIRED, SIMULATED }
                    Kind kind = Kind.WIRED;
                }
                static class DesktopDisplayTarget {
                    int workspaceDisplayId = 7;
                    boolean defaultWorkspace;
                    DesktopDisplayOutput output = new DesktopDisplayOutput();
                    boolean isDefaultWorkspace() { return defaultWorkspace; }
                }
                enum DesktopCloseMode { CONTROL_PANEL, HOME, EXIT }
                static class DesktopSessionEndPlan {
                    DesktopDisplayTarget workspace;
                    DesktopCloseMode destination;
                    boolean recoverPhoneTasks;
                    enum Tasks { RETURN_TO_DEFAULT_AND_REMEMBER, RETURN_TO_DEFAULT }
                    Tasks tasks = Tasks.RETURN_TO_DEFAULT_AND_REMEMBER;
                    static DesktopSessionEndPlan create(Object current, DesktopDisplayTarget target,
                            DesktopCloseMode mode, boolean recovery) {
                        DesktopSessionEndPlan plan = new DesktopSessionEndPlan();
                        plan.workspace = target; plan.destination = mode; plan.recoverPhoneTasks = recovery;
                        return plan;
                    }
                    boolean returnsTasks() { return destination != DesktopCloseMode.EXIT; }
                    boolean needsPhoneRecovery() { return returnsTasks() && workspace.workspaceDisplayId != 0; }
                }
                static class Log { static void i(String a, String b) {} static void w(String a, String b) {}
                    static void w(String a, String b, Throwable e) {} }
                static class CompatibilityDiagnostics { static void record(Object... args) {} }
                static class DesktopTransitionGate {
                    enum Operation { CLOSE }
                    boolean finish(Operation operation) { events.add("finished"); return true; }
                }
                final DesktopTransitionGate mGate = new DesktopTransitionGate();
                static class Queue { void execute(Runnable r) { r.run(); } }
                final Queue mOperations = new Queue();
                static class PhoneUi {
                    boolean restorePhoneScreenForDisplay(int displayId) {
                        check(displayId == 7, "not an owner-scoped phone restore");
                        if (failure.equals("screen-unowned")) return true;
                        step("phone");
                        return !failure.equals("phone-result");
                    }
                }
                final PhoneUi mPhoneUi = new PhoneUi();
                static class DesktopHomeRoleLease {
                    static class RestoredHomePresentation {}
                    static void releaseForSessionClose(DesktopDisplayTarget target)
                            throws IOException {
                        selectedRecovery = !expectedRecovery;
                        step("home");
                    }
                    static RestoredHomePresentation finishSessionClose(DesktopDisplayTarget target)
                            throws IOException { step("surfaces"); return new RestoredHomePresentation(); }
                    static void presentRestoredHome(RestoredHomePresentation p) throws IOException {
                        step("present");
                    }
                    static void releaseAfterSessionLoss(int display) throws IOException { step("release-lost"); }
                }
                static class DesktopAutomationEventJournal {
                    static void record(String type, String operation, boolean success, String detail) {}
                }
                static class MagicDeskRuntime {
                    static void releaseDisplayInput(int id, java.util.function.Consumer<Boolean> completion) {
                        step("input"); completion.accept(!failure.equals("input-result"));
                    }
                    static void desktopTransitionFinished() {}
                    static boolean disableExternalTaskMigrationProtection(int id) {
                        step("protection"); return !failure.equals("protection-result");
                    }
                    interface Preparation { void prepare() throws IOException; }
                    static void parkDesktopTasks(DesktopDisplayTarget t, boolean remember, Preparation p, CompletionCallback c) {
                        step("park");
                        try { events.add("captured"); p.prepare(); events.add("released"); c.onComplete(true); }
                        catch (IOException | RuntimeException e) { c.onComplete(false); }
                    }
                }
                static class DesktopRuntimeBridge {
                    static DesktopRuntimeBridge getSessionSnapshot(int displayId) { return new DesktopRuntimeBridge(); }
                    Object workspace() { return null; }
                    static boolean hasWorkspaces() { return active >= 0; }
                    static Set<Integer> workspaceDisplayIds() { return active >= 0 ? Set.of(active) : Set.of(); }
                    static boolean isLocalDesktopActiveOrStarting() { return false; }
                }
                static class ExternalDisplayController {
                    static boolean displayExists(int id) throws IOException {
                        check(expectedRecovery, "unused recovery still probed the display");
                        if (failure.equals("unknown-display")) throw new IOException("catalog lost");
                        return !failure.equals("removed-display");
                    }
                }
                static class PhoneDesktopTaskRecovery {
                    static class Result { boolean success = true, cancelled; String message = ""; }
                    static Result recoverBlocking(boolean required, int removedDisplayId,
                            java.util.function.BooleanSupplier inactive) {
                        check(required == expectedRecovery, "close reread next-session recovery setting");
                        check(removedDisplayId == (failure.equals("removed-display") ? 7 : -1),
                                "Close omitted removed-display recovery or recovered a connected display");
                        step("recover");
                        Result result = new Result();
                        result.success = !failure.equals("recovery-result");
                        return result;
                    }
                }
                static class DesktopCompatibilityPolicy {
                    enum Option { PHONE_TASK_RECOVERY }
                    boolean enabled(Option option) { return selectedRecovery; }
                }
                static class DesktopCompatibilitySettings {
                    static DesktopCompatibilityPolicy current() { return new DesktopCompatibilityPolicy(); }
                }
                static class ControlActivity { static boolean isControlPanelVisible() { return false; } }
                static class SecondaryDisplayWindowing {
                    static void release(int displayId) throws IOException {
                        step("display-mode");
                        if (failure.equals("display-mode-io")) throw new IOException("restore failed");
                    }
                }
                static class DesktopDisplayDensity {
                    static void synchronize() throws IOException {
                        step("density");
                        if (failure.equals("density-io")) throw new IOException("density restore failed");
                    }
                }
                static class PhoneControlPanelLauncher {
                    static void openOnPhoneWithShell() { step("panel"); }
                }
                static boolean removeSimulatedDesktop(int display) { step("remove"); return false; }
                static boolean closeDesktopSessionAndWait(int display) {
                    active = -1; step("close"); return true;
                }
                boolean synchronizeProjectionState() {
                    step("projection"); return !failure.equals("projection-result");
                }
                public static void verify() {
                    for (String fail : List.of("none", "home", "phone", "phone-result", "input", "input-result",
                            "protection-result",
                            "screen-unowned", "protection", "park", "close",
                            "recover", "projection", "projection-result", "display-mode", "display-mode-io",
                            "surfaces", "present", "panel", "remove", "removed-display", "unknown-display", "recovery-result",
                            "density", "density-io", "density-ok")) {
                        failure = fail; active = 7; completions = 0; events.clear();
                        selectedRecovery = expectedRecovery = true;
                        Fixture f = new Fixture();
                        DesktopDisplayTarget target = new DesktopDisplayTarget();
                        if (fail.equals("remove")) target.output.kind = DesktopDisplayOutput.Kind.SIMULATED;
                        // The phone Desktop's density belongs to the built-in screen only.
                        target.defaultWorkspace = fail.startsWith("density");
                        boolean[] succeeded = {false};
                        f.beginDesktopClose(target, DesktopCloseMode.CONTROL_PANEL, ok -> {
                            completions++; succeeded[0] = ok;
                        });
                        check(completions == 1, "close did not complete once after " + fail);
                        boolean expectedSuccess = Set.of("none", "screen-unowned", "remove", "removed-display", "density-ok")
                                .contains(fail);
                        check(succeeded[0] == expectedSuccess, "incorrect close result after " + fail);
                        check(active == -1, "session retained after " + fail);
                        check(events.containsAll(List.of("home", "input", "close", "display-mode")),
                                "missing teardown stage: " + events);
                        check(events.indexOf("home") < events.indexOf("input"), "HOME was not first");
                        if (fail.equals("screen-unowned")) {
                            check(!events.contains("phone"), "changed unowned phone power");
                        } else {
                            check(events.indexOf("home") < events.indexOf("phone")
                                    && events.indexOf("phone") < events.indexOf("input"),
                                    "phone restore outside HOME/input boundary: " + events);
                        }
                        if (fail.equals("phone") || fail.equals("phone-result")) {
                            check(!succeeded[0], "lost phone restore failure");
                        }
                        check(events.indexOf("input") < events.indexOf("park"), "input survived into parking");
                        check(events.indexOf("close") < events.indexOf("surfaces"),
                                "HOME surfaces disabled before host close: " + events);
                        check(events.indexOf("close") < events.indexOf("projection")
                                        && events.indexOf("projection") < events.indexOf("finished"),
                                "projection restore skipped or not acknowledged: " + events);
                        if (fail.startsWith("projection")) {
                            check(!succeeded[0], "lost projection restoration failure");
                        }
                        check(events.indexOf("display-mode") < events.indexOf("surfaces"),
                                "display default survived teardown: " + events);
                        if (events.contains("released")) {
                            check(events.contains("captured"), "handoff without snapshot: " + events);
                            check(events.indexOf("captured") < events.indexOf("display-mode")
                                    && events.indexOf("display-mode") < events.indexOf("released"),
                                    "display default must change between snapshot and task handoff: " + events);
                        }
                        if (fail.startsWith("display-mode")) {
                            check(!succeeded[0], "lost display default restoration failure");
                        }
                        if (fail.equals("recovery-result")) {
                            check(!succeeded[0], "lost terminal recovery failure");
                        }
                        check(events.contains("density") == target.defaultWorkspace,
                                "density restored outside the built-in workspace: " + events);
                        if (target.defaultWorkspace) {
                            check(events.indexOf("display-mode") < events.indexOf("density")
                                    && events.indexOf("density") < events.indexOf("surfaces"),
                                    "HOME returned before the phone density: " + events);
                        }
                        if (fail.equals("density") || fail.equals("density-io")) {
                            check(!succeeded[0], "lost density restoration failure");
                        }
                        if (fail.equals("density-ok")) check(succeeded[0], "density restore failed the close");
                        check(!events.contains("remove"), "closing a desktop removed its display");
                        check(events.contains("recover") && events.contains("panel")
                                && events.contains("finished"), "cleanup stopped after " + fail + ": " + events);
                    }
                    failure = "none"; active = 7; events.clear();
                    selectedRecovery = expectedRecovery = false;
                    new Fixture().beginDesktopClose(new DesktopDisplayTarget(), DesktopCloseMode.CONTROL_PANEL, ok -> {
                        check(ok, "disabled recovery prevented normal close");
                    });
                    check(events.contains("park") && events.contains("close") && events.contains("finished"),
                            "disabling optional recovery bypassed owned cleanup");
                }
                """ + RuntimeSourceFixture.methods("DesktopSessionTransitionCoordinator",
                        "beginDesktopClose", "parkAndClose", "finishDesktopSessionClose",
                        "finishDesktopClose", "finishOperation", "recordCloseFailure", "shouldOpenPhonePanel", "complete"));
    }
}
