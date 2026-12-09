package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class ExternalDisplayDesktopAutoStartTest {
    private static final String FAKES = """
            static int settingsReads, catalogReads, registrations, unregistrations, diagnostics, audits;
            static boolean setupComplete = true;
            static boolean allowed = true, shellReady = true, enabled = true, authorized = true,
                    selfTest, transition, locked, catalogFails;
            static List<DesktopDisplayInfo> catalog = new ArrayList<>();
            static List<Runnable> queue = new ArrayList<>();
            static List<Runnable> posted = new ArrayList<>();
            static List<DesktopDisplayInfo> started = new ArrayList<>();
            static List<String> journal = new ArrayList<>();
            static TaskRepository.ActionResult nextResult = new TaskRepository.ActionResult(true, "Desktop opened");
            static class Build { static class VERSION { static int SDK_INT = 36; } }
            static class Display { static final int DEFAULT_DISPLAY = 0; }
            static class Log {
                static void i(String tag, String message) { }
                static void w(String tag, String message, Throwable error) { }
            }
            static class JSONObject { JSONObject put(String key, Object value) { return this; } }
            static class JSONException extends RuntimeException { }
            static class DesktopDisplayInfo {
                final int id; final String source; final boolean owned, canHostDesktop;
                DesktopDisplayInfo(int id, String source, boolean owned, boolean canHostDesktop) {
                    this.id = id; this.source = source; this.owned = owned; this.canHostDesktop = canHostDesktop;
                }
                boolean isDefaultDisplay() { return id == 0; }
            }
            static class TaskRepository {
                interface ActionCallback { void onComplete(ActionResult result); }
                static class ActionResult {
                    final boolean success; final String message;
                    ActionResult(boolean success, String message) { this.success = success; this.message = message; }
                }
            }
            static class RuntimeCapabilities { static boolean allowsDesktop(int sdk) { return allowed && sdk >= 35; } }
            static class ShellAccess {
                static boolean isReady() { return shellReady; }
                static String usefulMessage(Throwable error) { return error.getMessage(); }
            }
            static class MagicDeskSettings {
                static class Values { boolean startDesktopOnExternalDisplay; }
                static Values load() {
                    settingsReads++;
                    Values values = new Values();
                    values.startDesktopOnExternalDisplay = enabled;
                    return values;
                }
            }
            static class DesktopDisplayCatalog {
                static DesktopDisplayInfo[] read() throws IOException {
                    catalogReads++;
                    if (catalogFails) throw new IOException("shell restarted");
                    return catalog.toArray(new DesktopDisplayInfo[0]);
                }
            }
            static class DeviceSetupManager {
                static class Audit { boolean canEnterMagicDesk() { return setupComplete; } }
                static boolean isRuntimeAuthorized() { return authorized; }
                static Runnable onAudit;
                static Audit audit(Context context) {
                    check(context != null, "audit context");
                    audits++;
                    if (onAudit != null) onAudit.run();
                    return new Audit();
                }
                static void authorizeRuntime(Context context) { authorized = true; }
            }
            static class DesktopSelfTestRunState { static boolean isActive() { return selfTest; } }
            static class DesktopOperations {
                static boolean isSessionTransitionInProgress() { return transition; }
                static boolean showDesktop(DesktopDisplayInfo display, TaskRepository.ActionCallback callback) {
                    started.add(display);
                    callback.onComplete(nextResult);
                    return true;
                }
            }
            static class CompatibilityDiagnostics {
                static void record(String code, String message, String detail) {
                    check(code.equals("DISPLAY-AUTOSTART-001"), "diagnostic code");
                    diagnostics++;
                }
            }
            static class DesktopAutomationEventJournal {
                static void record(String type, String operation, boolean success, String detail, JSONObject data) {
                    check(type.equals("display") && operation.equals("autoStart"), "journal identity");
                    journal.add(detail);
                }
                static void record(String type, String operation, boolean success, String detail) {
                    journal.add(detail);
                }
            }
            static class TaskCommandQueue { static void execute(Runnable operation) { queue.add(operation); } }
            static class Intent { static final String ACTION_USER_PRESENT = "android.intent.action.USER_PRESENT"; }
            static class IntentFilter { final String action; IntentFilter(String action) { this.action = action; } }
            static abstract class BroadcastReceiver { abstract void onReceive(Context context, Intent intent); }
            static class KeyguardManager { boolean isKeyguardLocked() { return locked; } }
            static class Handler { boolean post(Runnable runnable) { posted.add(runnable); return true; } }
            static class Context {
                BroadcastReceiver receiver;
                <T> T getSystemService(Class<T> type) { return type.cast(new KeyguardManager()); }
                void registerReceiver(BroadcastReceiver receiver, IntentFilter filter, String permission, Handler handler) {
                    check(filter.action.equals(Intent.ACTION_USER_PRESENT) && permission == null && handler != null,
                            "unlock receiver registration");
                    check(this.receiver == null, "unlock receiver registered twice");
                    this.receiver = receiver;
                    registrations++;
                }
                void unregisterReceiver(BroadcastReceiver receiver) {
                    check(this.receiver == receiver, "unknown receiver unregistered");
                    this.receiver = null;
                    unregistrations++;
                }
            }
            static final String TAG = "test";
            final Context mContext = new Context();
            final Handler mHandler = new Handler();
            final Set<Integer> mAwaitingUnlock = new LinkedHashSet<>();
            BroadcastReceiver mUnlockReceiver;
            volatile boolean mDestroyed;
            static void runQueue() {
                List<Runnable> work = new ArrayList<>(queue);
                queue.clear();
                work.forEach(Runnable::run);
            }
            static void drain() {
                while (!queue.isEmpty() || !posted.isEmpty()) {
                    List<Runnable> work = new ArrayList<>(queue);
                    work.addAll(posted);
                    queue.clear();
                    posted.clear();
                    work.forEach(Runnable::run);
                }
            }
            static void reset() {
                Build.VERSION.SDK_INT = 36;
                settingsReads = catalogReads = registrations = unregistrations = diagnostics = audits = 0;
                setupComplete = true;
                allowed = shellReady = enabled = authorized = true;
                selfTest = transition = locked = catalogFails = false;
                catalog.clear(); queue.clear(); posted.clear(); started.clear(); journal.clear();
                nextResult = new TaskRepository.ActionResult(true, "Desktop opened");
            }
            """;

    private static String autoStart() throws Exception {
        return (RuntimeSourceFixture.methods("ExternalDisplayDesktopAutoStart", "onDisplayAdded",
                        "onDisplayRemoved", "destroy", "qualifies", "evaluate", "find",
                        "awaitUnlock", "resumeAfterUnlock", "unregisterUnlockReceiver", "report")
                + admission()).replace("org.json.", "");
    }

    /** The shared admission, run against this fixture's setup, self-test and transition state. */
    static String admission() throws Exception {
        return "static class DesktopStartAdmission {\n"
                + RuntimeSourceFixture.methods("DesktopStartAdmission", "blocked", "authorize") + "}\n";
    }

    @Test public void onlyAttachedOutputsQualify() throws Exception {
        RuntimeSourceFixture.verify(FAKES + """
                public static void verify() {
                    for (String source : List.of("wired", "wireless", "overlay")) {
                        check(qualifies(new DesktopDisplayInfo(5, source, false, true)), source + " rejected");
                    }
                    check(!qualifies(new DesktopDisplayInfo(5, "overlay", true, true)),
                            "MagicDesk's own simulated display started a second Desktop");
                    check(!qualifies(new DesktopDisplayInfo(5, "virtual", false, true)),
                            "another application's virtual display started Desktop");
                    check(!qualifies(new DesktopDisplayInfo(5, "virtual", true, true)),
                            "a MagicDesk virtual display started Desktop");
                    check(!qualifies(new DesktopDisplayInfo(5, "wired", false, false)),
                            "a display that needs the portable path started without an Activity");
                    check(!qualifies(new DesktopDisplayInfo(0, "phone", false, true)), "phone display qualified");
                    check(!qualifies(new DesktopDisplayInfo(2, "internal", false, true)), "built-in panel qualified");
                    check(!qualifies(new DesktopDisplayInfo(5, "unknown", false, true)), "unknown source qualified");
                    check(!qualifies(null), "missing display qualified");
                }
                """ + autoStart());
    }

    @Test public void arrivalStartsDesktopOnlyWhenEnabledAndUncontended() throws Exception {
        RuntimeSourceFixture.verify(FAKES + """
                public static void verify() {
                    Fixture f = new Fixture();
                    DesktopDisplayInfo wired = new DesktopDisplayInfo(7, "wired", false, true);

                    reset(); catalog.add(wired); enabled = false;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && catalogReads == 0 && journal.isEmpty(), "disabled setting started Desktop");

                    reset(); catalog.add(wired); Build.VERSION.SDK_INT = 34;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && settingsReads == 0 && catalogReads == 0,
                            "API 34 read Desktop state before rejecting");

                    reset(); catalog.add(wired); shellReady = false;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && settingsReads == 0, "started without the shell");

                    reset(); catalog.add(wired);
                    f.onDisplayAdded(0); drain();
                    check(queue.isEmpty() && started.isEmpty() && catalogReads == 0, "default display arrival evaluated");

                    reset(); catalog.add(wired);
                    f.onDisplayAdded(7); drain();
                    check(started.size() == 1 && started.get(0) == wired, "connected wired display did not start Desktop");
                    check(journal.contains("display=7 desktop started") && diagnostics == 0, "start not reported");

                    reset(); catalog.add(new DesktopDisplayInfo(8, "overlay", true, true));
                    f.onDisplayAdded(8); drain();
                    check(started.isEmpty() && journal.isEmpty(), "owned simulated display started Desktop");

                    reset();
                    f.onDisplayAdded(9); drain();
                    check(started.isEmpty() && journal.isEmpty(), "a display that left before evaluation started Desktop");

                    reset(); catalog.add(wired); catalogFails = true;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && journal.size() == 1
                            && journal.get(0).contains("display catalog unavailable"), "catalog failure hidden");

                    reset(); catalog.add(wired); selfTest = true;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && journal.equals(List.of("display=7 a self-test is running")),
                            "started during a self-test");

                    reset(); catalog.add(wired); transition = true;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && journal.get(0).contains("transition"), "interrupted a transition");

                    reset(); catalog.add(wired);
                    f.onDisplayAdded(7); drain();
                    check(started.size() == 1 && audits == 0, "an authorized runtime repeated the startup audit");

                    reset(); catalog.add(wired); authorized = false;
                    f.onDisplayAdded(7); drain();
                    check(started.size() == 1 && audits == 1 && authorized,
                            "a passing startup audit did not authorize the start");

                    reset(); catalog.add(wired); authorized = false; setupComplete = false;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && !authorized && journal.get(0).contains("device setup is incomplete"),
                            "started with incomplete device setup");

                    reset(); catalog.add(wired); authorized = false; locked = true;
                    f.onDisplayAdded(7); drain();
                    check(audits == 0, "audited behind the keyguard");
                    f.onDisplayRemoved(7);

                    reset(); catalog.add(wired);
                    nextResult = new TaskRepository.ActionResult(false, "HOME unavailable");
                    f.onDisplayAdded(7); drain();
                    check(started.size() == 1 && diagnostics == 1 && journal.contains("display=7 HOME unavailable"),
                            "failed start was not diagnosed");
                }
                """ + autoStart());
    }

    @Test public void lockedPhoneDefersEveryArrivalUntilUnlock() throws Exception {
        RuntimeSourceFixture.verify(FAKES + """
                public static void verify() {
                    Fixture f = new Fixture();
                    reset();
                    catalog.add(new DesktopDisplayInfo(7, "wired", false, true));
                    catalog.add(new DesktopDisplayInfo(8, "wireless", false, true));
                    locked = true;
                    f.onDisplayAdded(7); f.onDisplayAdded(8); drain();
                    check(started.isEmpty(), "started behind the keyguard");
                    check(registrations == 1 && f.mContext.receiver != null, "one unlock receiver expected");

                    locked = false;
                    f.mContext.receiver.onReceive(f.mContext, new Intent()); drain();
                    check(started.size() == 2 && started.get(0).id == 7 && started.get(1).id == 8,
                            "unlock did not start the waiting displays");
                    check(unregistrations == 1 && f.mContext.receiver == null && f.mAwaitingUnlock.isEmpty(),
                            "unlock receiver retained");

                    reset();
                    catalog.add(new DesktopDisplayInfo(7, "wired", false, true));
                    locked = true;
                    f.onDisplayAdded(7); runQueue();
                    locked = false;
                    drain();
                    check(started.size() == 1 && f.mContext.receiver == null && registrations == 1
                            && unregistrations == 1, "an unlock before the receiver was registered was lost");

                    reset();
                    catalog.add(new DesktopDisplayInfo(7, "wired", false, true));
                    locked = true;
                    f.onDisplayAdded(7); drain();
                    f.onDisplayRemoved(7);
                    check(unregistrations == 1 && f.mContext.receiver == null,
                            "a disconnected display kept waiting for unlock");

                    reset();
                    catalog.add(new DesktopDisplayInfo(7, "wired", false, true));
                    locked = true;
                    f.onDisplayAdded(7); drain();
                    enabled = false; locked = false;
                    f.mContext.receiver.onReceive(f.mContext, new Intent()); drain();
                    check(started.isEmpty(), "unlock ignored a setting turned off meanwhile");

                    reset();
                    catalog.add(new DesktopDisplayInfo(7, "wired", false, true));
                    locked = true;
                    f.onDisplayAdded(7); drain();
                    f.destroy();
                    check(f.mContext.receiver == null && f.mAwaitingUnlock.isEmpty(), "destroy retained the receiver");
                    f.onDisplayAdded(7); drain();
                    check(queue.isEmpty() && started.isEmpty() && catalogReads == 1, "destroyed runtime evaluated");

                    reset();
                    Fixture stopping = new Fixture();
                    catalog.add(new DesktopDisplayInfo(7, "wired", false, true));
                    authorized = false;
                    stopping.onDisplayAdded(7);
                    // The runtime stops while the queued evaluation runs its startup audit.
                    DeviceSetupManager.onAudit = () -> stopping.mDestroyed = true;
                    drain();
                    DeviceSetupManager.onAudit = null;
                    check(started.isEmpty(), "a stopped runtime started Desktop");
                }
                """ + autoStart());
    }

    @Test public void onlyArrivalReachesTheAutoStart() throws Exception {
        RuntimeSourceFixture.verify("""
                static class RuntimeDisplayCoordinator { enum Change { ADDED, CHANGED, REMOVED } }
                static List<String> calls = new ArrayList<>();
                static class AutoStart {
                    void onDisplayAdded(int id) { calls.add("added " + id); }
                    void onDisplayRemoved(int id) { calls.add("removed " + id); }
                }
                static class Session {
                    void handleDisplayStateChanged(int id, boolean removed) { calls.add("session " + id + " " + removed); }
                }
                static class Input {
                    void releaseForSessionClose(int id, java.util.function.Consumer<Boolean> done) { calls.add("release " + id); }
                    void reconcileSoftwareKeyboardPolicy() { }
                }
                final AutoStart mDisplayAutoStart = new AutoStart();
                Session mDesktopSession = new Session();
                Input mDisplayInput = new Input();
                public static void verify() {
                    Fixture f = new Fixture();
                    f.handleDisplayStateChanged(4, RuntimeDisplayCoordinator.Change.CHANGED);
                    check(calls.equals(List.of("session 4 false")), "a changed display reached the auto-start: " + calls);
                    calls.clear();
                    f.handleDisplayStateChanged(4, RuntimeDisplayCoordinator.Change.ADDED);
                    check(calls.equals(List.of("added 4", "session 4 false")), "arrival: " + calls);
                    calls.clear();
                    f.handleDisplayStateChanged(4, RuntimeDisplayCoordinator.Change.REMOVED);
                    check(calls.equals(List.of("removed 4", "session 4 true", "release 4")), "removal: " + calls);
                }
                """ + RuntimeSourceFixture.methods("MagicDeskRuntimeService", "handleDisplayStateChanged"));
        RuntimeSourceFixture.verify("""
                static class SecondaryDisplayWindowing {
                    static void recoverPending() { }
                    static void onDisplayRemoved(int id) { }
                }
                interface Listener { void onDisplayStateChanged(int displayId, Change change); }
                enum Change { ADDED, CHANGED, REMOVED }
                static List<String> calls = new ArrayList<>();
                final Listener mListener = (id, change) -> calls.add(change + " " + id);
                boolean mStarted;
                static void record(String operation, int displayId) { }
                public static void verify() {
                    Fixture f = new Fixture();
                    f.onDisplayAdded(3); f.onDisplayChanged(3); f.onDisplayRemoved(3);
                    check(calls.isEmpty(), "a stopped coordinator published: " + calls);
                    f.mStarted = true;
                    f.onDisplayAdded(3); f.onDisplayChanged(3); f.onDisplayRemoved(3);
                    check(calls.equals(List.of("ADDED 3", "CHANGED 3", "REMOVED 3")), "display events: " + calls);
                }
                """ + RuntimeSourceFixture.methods("RuntimeDisplayCoordinator", "onDisplayAdded",
                        "onDisplayChanged", "onDisplayRemoved").replace("@Override", ""));
    }

    @Test public void settingDefaultsOffPersistsAndFollowsDesktopAvailability() throws Exception {
        final MagicDeskSettings.Values defaults = MagicDeskSettings.Values.defaults();
        assertFalse(defaults.startDesktopOnExternalDisplay);
        assertFalse(MagicDeskSettings.Values.fromJson(new org.json.JSONObject()).startDesktopOnExternalDisplay);
        defaults.startDesktopOnExternalDisplay = true;
        assertTrue(defaults.copy().startDesktopOnExternalDisplay);
        assertTrue(MagicDeskSettings.Values.fromJson(defaults.toJson()).startDesktopOnExternalDisplay);
        final String render = RuntimeSourceFixture.methods("SettingsView", "render");
        assertTrue("the switch must follow Desktop availability",
                render.contains("new Switch[] {mTaskbarAutoHide, mStartDesktopOnExternalDisplay,"));
        assertTrue(render.contains("mStartDesktopOnExternalDisplay.setChecked(settings.startDesktopOnExternalDisplay)"));
    }
}
