package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.nio.file.Path;

import javax.xml.parsers.DocumentBuilderFactory;

public final class PhoneDesktopModeTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    private static final String ENTRY_FAKES = """
            static int runtimeStarts, catalogReads, audits, presents, setups, panels, finishes, diagnostics;
            static boolean available = true, active, shellReady = true, authorized = true, setupComplete = true,
                    selfTest, transition, catalogFails, phoneHosts = true;
            static List<String> toasts = new ArrayList<>();
            static List<Runnable> main = new ArrayList<>();
            static List<Runnable> queue = new ArrayList<>();
            static List<Integer> started = new ArrayList<>();
            static Runnable delayed;
            static long delay;
            static ShellAccess.StateListener listener;
            static TaskRepository.ActionResult nextResult = new TaskRepository.ActionResult(true, "Desktop opened");
            static final String ACTION_ENTER = "enter";
            static final String TAG = "test";
            static final long SHELL_READY_TIMEOUT_MILLIS = 10_000L;
            static class R { static class string {
                static final int capability_android_15_required = 1, phone_desktop_entering = 2,
                        phone_desktop_failed = 3;
            } }
            static class Bundle { }
            static class Log { static void i(String tag, String message) { } static void w(String t, String m, Throwable e) { } }
            static class Display { static final int DEFAULT_DISPLAY = 0; }
            static class Toast {
                static final int LENGTH_SHORT = 0;
                final String text;
                Toast(String text) { this.text = text; }
                static Toast makeText(Context context, String text, int length) { return new Toast(text); }
                void show() { toasts.add(text); }
            }
            static class Looper { static Looper getMainLooper() { return null; } }
            static class Handler {
                Handler(Looper looper) { }
                boolean post(Runnable work) { main.add(work); return true; }
                boolean postDelayed(Runnable work, long millis) {
                    check(delayed == null, "a second shell timeout was armed"); delayed = work; delay = millis; return true;
                }
                void removeCallbacks(Runnable work) { if (delayed == work) delayed = null; }
            }
            static class Context {
                Context getApplicationContext() { return this; }
                String getString(int id, Object... args) {
                    return id == R.string.phone_desktop_failed ? "failed: " + args[0]
                            : id == R.string.phone_desktop_entering ? "entering" : "android 15";
                }
            }
            static class Intent {
                final String action;
                Intent(String action) { this.action = action; }
                String getAction() { return action; }
            }
            static class ShellAccess {
                interface StateListener { void onShellStateChanged(Object snapshot); }
                static boolean isReady() { return shellReady; }
                static void addStateListener(StateListener added) {
                    check(listener == null, "listener added twice"); listener = added; added.onShellStateChanged(null);
                }
                static void removeStateListener(StateListener removed) { if (listener == removed) listener = null; }
                static String usefulMessage(Throwable error) { return error.getMessage(); }
            }
            static class MagicDeskRuntime { static void startTools(Object activity) { runtimeStarts++; } }
            static class DesktopDisplayTarget { static final DesktopDisplayTarget PHONE = new DesktopDisplayTarget(); }
            static class PhoneDesktopMode {
                static boolean available() { return available; }
                static boolean active() { return active; }
                static DesktopDisplayTarget target() { return DesktopDisplayTarget.PHONE; }
            }
            static class DesktopDisplayInfo {
                final int id; final boolean canHostDesktop;
                DesktopDisplayInfo(int id, boolean canHostDesktop) { this.id = id; this.canHostDesktop = canHostDesktop; }
            }
            static class DesktopDisplayCatalog {
                static DesktopDisplayInfo require(int id, String uniqueId) throws IOException {
                    catalogReads++;
                    check(id == 0 && uniqueId == null, "entry read another display");
                    if (catalogFails) throw new IOException("shell restarted");
                    return new DesktopDisplayInfo(id, phoneHosts);
                }
            }
            static class TaskRepository {
                interface ActionCallback { void onComplete(ActionResult result); }
                static class ActionResult {
                    final boolean success; final String message;
                    ActionResult(boolean success, String message) { this.success = success; this.message = message; }
                }
            }
            static class DesktopOperations {
                static boolean isSessionTransitionInProgress() { return transition; }
                static boolean presentDesktopWorkspace(DesktopDisplayTarget target, Object callback) {
                    check(target == DesktopDisplayTarget.PHONE, "presented another workspace"); presents++; return true;
                }
                static boolean showDesktop(DesktopDisplayInfo display, TaskRepository.ActionCallback callback) {
                    started.add(display.id); callback.onComplete(nextResult); return true;
                }
            }
            static class DesktopSelfTestRunState { static boolean isActive() { return selfTest; } }
            static class DeviceSetupManager {
                static class Audit { boolean canEnterMagicDesk() { return setupComplete; } }
                static boolean isRuntimeAuthorized() { return authorized; }
                static Audit audit(Context context) { audits++; return new Audit(); }
                static void authorizeRuntime(Context context) { authorized = true; }
            }
            static class DeviceSetupActivity { static Intent createLaunchIntent(Object context) { return new Intent("setup"); } }
            static class ControlActivity { static Intent createLaunchIntent(Object context) { return new Intent("panel"); } }
            static class CompatibilityDiagnostics {
                static void record(String code, String message, String detail) {
                    check(code.equals("PHONE-DESKTOP-001"), "diagnostic code"); diagnostics++;
                }
            }
            static class TaskCommandQueue { static void execute(Runnable work) { queue.add(work); } }

            // Activity surface used by the entry.
            Intent mIntent = new Intent(ACTION_ENTER);
            boolean mFinishing, mDestroyed;
            Intent getIntent() { return mIntent; }
            Context getApplicationContext() { return new Context(); }
            String getString(int id, Object... args) { return new Context().getString(id, args); }
            void finish() { if (!mFinishing) finishes++; mFinishing = true; }
            boolean isFinishing() { return mFinishing; }
            boolean isDestroyed() { return mDestroyed; }
            void runOnUiThread(Runnable work) { main.add(work); }
            void startActivity(Intent intent) {
                if (intent.action.equals("setup")) setups++;
                if (intent.action.equals("panel")) panels++;
            }
            void destroy() { mDestroyed = true; onDestroy(); }

            final Handler mMain = new Handler(Looper.getMainLooper());
            final Runnable mShellTimeout = this::openControlPanel;
            final ShellAccess.StateListener mShellListener = snapshot -> mMain.post(this::onShellStateChanged);
            boolean mWaiting;
            volatile boolean mCancelled;
            volatile boolean mRequested;

            static void drain() {
                while (!main.isEmpty() || !queue.isEmpty()) {
                    List<Runnable> work = new ArrayList<>(main);
                    work.addAll(queue);
                    main.clear(); queue.clear();
                    work.forEach(Runnable::run);
                }
            }
            static void reset() {
                runtimeStarts = catalogReads = audits = presents = setups = panels = finishes = diagnostics = 0;
                available = shellReady = authorized = setupComplete = phoneHosts = true;
                active = selfTest = transition = catalogFails = false;
                toasts.clear(); main.clear(); queue.clear(); started.clear();
                delayed = null; delay = 0; listener = null;
                nextResult = new TaskRepository.ActionResult(true, "Desktop opened");
            }
            """;

    private static String entry() throws Exception {
        return (RuntimeSourceFixture.methods("PhoneDesktopEntryActivity", "onCreate", "onDestroy",
                        "onShellStateChanged", "stopWaiting", "admit", "finishWith", "openDeviceSetup",
                        "openControlPanel", "toast")
                + ExternalDisplayDesktopAutoStartTest.admission())
                .replace("super.onCreate(state);", "")
                .replace("super.onDestroy();", "")
                .replace("protected void", "void")
                // The fixture is not a Context; the entry's own toasts use the application.
                .replace("toast(this, ", "toast(getApplicationContext(), ");
    }

    @Test
    public void entryStartsThePhoneDesktopOnlyAfterTheSameAdmissionAsTheControlPanel() throws Exception {
        RuntimeSourceFixture.verify(ENTRY_FAKES + """
                public static void verify() {
                    reset();
                    Fixture f = new Fixture();
                    f.onCreate(null); drain();
                    check(runtimeStarts == 1 && started.equals(List.of(0)) && f.mFinishing && audits == 0,
                            "ready entry did not start display 0");
                    check(toasts.equals(List.of("entering")) && listener == null && delayed == null,
                            "entry kept waiting after the request");

                    reset(); available = false;
                    f = new Fixture(); f.onCreate(null); drain();
                    check(runtimeStarts == 0 && started.isEmpty() && listener == null && f.mFinishing
                            && toasts.equals(List.of("android 15")), "API 34 prepared the runtime");

                    reset(); active = true;
                    f = new Fixture(); f.onCreate(null); drain();
                    check(presents == 1 && started.isEmpty() && runtimeStarts == 0 && f.mFinishing,
                            "a running phone Desktop was started again");

                    reset();
                    f = new Fixture(); f.onCreate(new Bundle()); drain();
                    check(runtimeStarts == 0 && started.isEmpty() && f.mFinishing, "recreation replayed the entry");

                    reset();
                    f = new Fixture(); f.mIntent = new Intent("other"); f.onCreate(null); drain();
                    check(runtimeStarts == 0 && started.isEmpty() && f.mFinishing, "a foreign action entered Desktop");

                    reset(); selfTest = true;
                    f = new Fixture(); f.onCreate(null); drain();
                    check(started.isEmpty() && f.mFinishing && toasts.get(1).equals("failed: a self-test is running"),
                            "entered during a self-test");

                    reset(); transition = true;
                    f = new Fixture(); f.onCreate(null); drain();
                    check(started.isEmpty() && toasts.get(1).contains("transition"), "interrupted a transition");

                    reset(); authorized = false;
                    f = new Fixture(); f.onCreate(null); drain();
                    check(audits == 1 && authorized && started.equals(List.of(0)), "passing audit did not authorize");

                    reset(); authorized = false; setupComplete = false;
                    f = new Fixture(); f.onCreate(null); drain();
                    check(setups == 1 && started.isEmpty() && f.mFinishing, "incomplete setup did not open Device setup");

                    reset(); catalogFails = true;
                    f = new Fixture(); f.onCreate(null); drain();
                    check(started.isEmpty() && f.mFinishing && toasts.get(1).equals("failed: shell restarted"),
                            "catalog failure hidden");

                    reset(); phoneHosts = false;
                    f = new Fixture(); f.onCreate(null); drain();
                    check(started.isEmpty() && toasts.get(1).startsWith("failed: "), "started on an unusable display");

                    reset(); nextResult = new TaskRepository.ActionResult(false, "HOME unavailable");
                    f = new Fixture(); f.onCreate(null); drain();
                    check(started.size() == 1 && diagnostics == 1 && toasts.get(1).equals("failed: HOME unavailable"),
                            "failed start was not reported");
                }
                """ + entry());
    }

    @Test
    public void entryWaitsForThePrivilegedServiceAndHonoursBack() throws Exception {
        RuntimeSourceFixture.verify(ENTRY_FAKES + """
                public static void verify() {
                    reset(); shellReady = false;
                    Fixture f = new Fixture(); f.onCreate(null); drain();
                    check(runtimeStarts == 1 && started.isEmpty() && listener != null && delayed != null
                            && delay == SHELL_READY_TIMEOUT_MILLIS && !f.mFinishing, "entry did not wait for the service");
                    shellReady = true; listener.onShellStateChanged(null); drain();
                    check(started.equals(List.of(0)) && listener == null && delayed == null && f.mFinishing,
                            "service readiness did not resume the entry");

                    reset(); shellReady = false;
                    f = new Fixture(); f.onCreate(null); drain();
                    Runnable timeout = delayed;
                    timeout.run(); drain();
                    check(panels == 1 && started.isEmpty() && listener == null && f.mFinishing,
                            "an unavailable service did not hand over to the Control Panel");
                    shellReady = true; f.onShellStateChanged(); drain();
                    check(started.isEmpty(), "a late service started Desktop after the hand-over");

                    reset(); shellReady = false;
                    f = new Fixture(); f.onCreate(null); drain();
                    f.destroy();
                    check(listener == null && delayed == null, "Back kept the service wait");

                    reset();
                    f = new Fixture(); f.onCreate(null);
                    // Back after the service became ready, before the queued admission ran.
                    List<Runnable> pending = new ArrayList<>(main); main.clear();
                    pending.forEach(Runnable::run);
                    f.destroy();
                    drain();
                    check(started.isEmpty(), "Back did not cancel an unadmitted entry");
                }
                """ + entry());
    }

    @Test
    public void tileReflectsThePhoneDesktopAndSendsTheMatchingRequest() throws Exception {
        RuntimeSourceFixture.verify("""
                static boolean available = true, active, transition;
                static List<Object> launched = new ArrayList<>();
                static final Object ENTER = "enter", RETURN = "return";
                static class R { static class string { static final int capability_android_15_required = 1; } }
                static class Tile {
                    static final int STATE_UNAVAILABLE = 0, STATE_INACTIVE = 1, STATE_ACTIVE = 2;
                    int state = -1, updates; CharSequence subtitle = "stale";
                    void setState(int value) { state = value; }
                    void setSubtitle(CharSequence value) { subtitle = value; }
                    void updateTile() { updates++; }
                }
                static class PhoneDesktopMode {
                    static boolean available() { return available; }
                    static boolean active() { return active; }
                    static Object tileClick(Object context) { return active ? RETURN : ENTER; }
                }
                static class DesktopOperations { static boolean isSessionTransitionInProgress() { return transition; } }
                Tile tile = new Tile();
                Tile getQsTile() { return tile; }
                String getString(int id) { return "android 15"; }
                void startActivityAndCollapse(Object intent) { launched.add(intent); }
                public static void verify() {
                    Fixture f = new Fixture();
                    f.onStartListening();
                    check(f.tile.state == Tile.STATE_INACTIVE && f.tile.subtitle == null && f.tile.updates == 1,
                            "inactive tile");
                    f.onClick();
                    check(launched.equals(List.of(ENTER)), "inactive tile did not enter");
                    active = true; f.onTileAdded();
                    check(f.tile.state == Tile.STATE_ACTIVE, "running phone Desktop shown inactive");
                    f.onClick();
                    check(launched.equals(List.of(ENTER, RETURN)), "active tile did not return to Android");
                    transition = true; launched.clear(); f.onClick();
                    check(launched.isEmpty(), "a click interrupted a transition");
                    transition = false; available = false; f.onClick(); f.onStartListening();
                    check(launched.isEmpty() && f.tile.state == Tile.STATE_UNAVAILABLE
                            && "android 15".equals(f.tile.subtitle), "API 34 tile offered Desktop");
                    f.tile = null; f.onStartListening();
                }
                """ + RuntimeSourceFixture.methods("PhoneDesktopTileService",
                        "onTileAdded", "onStartListening", "onClick", "update"));
    }

    @Test
    public void tileClickReturnsThroughThePhoneHostAndEntersThroughTheEntry() throws Exception {
        RuntimeSourceFixture.verify("""
                static boolean active;
                static DesktopDisplayTarget live;
                static class Display { static final int DEFAULT_DISPLAY = 0; }
                static class DesktopDisplayTarget {
                    final String name;
                    DesktopDisplayTarget(String name) { this.name = name; }
                    static DesktopDisplayTarget phone() { return new DesktopDisplayTarget("phone"); }
                }
                static class DesktopRuntimeBridge {
                    static boolean isLocalDesktopActiveOrStarting() { return active; }
                    static DesktopDisplayTarget getDesktopTarget(int id) { check(id == 0, "other display"); return live; }
                }
                static class Context { }
                static class Intent {
                    static final int FLAG_ACTIVITY_NEW_TASK = 0x10000000;
                    final String component; String action; int flags; DesktopDisplayTarget target;
                    Intent(Object context, Class<?> type) { component = type.getSimpleName(); }
                    Intent(String component) { this.component = component; }
                    Intent setAction(String value) { action = value; return this; }
                    Intent addFlags(int value) { flags |= value; return this; }
                }
                static class PhoneDesktopEntryActivity { static final String ACTION_ENTER = "enter"; }
                static class DesktopShellActivity {
                    static Intent createReturnToAndroidIntent(Context context, DesktopDisplayTarget target) {
                        Intent intent = new Intent("host"); intent.target = target; return intent;
                    }
                }
                static class ActivityOptions {
                    int display = -1;
                    static ActivityOptions makeBasic() { return new ActivityOptions(); }
                    void setLaunchDisplayId(int value) { display = value; }
                    ActivityOptions toBundle() { return this; }
                }
                static class PendingIntent {
                    static final int FLAG_IMMUTABLE = 1, FLAG_UPDATE_CURRENT = 2;
                    final int code; final Intent intent; final int flags; final ActivityOptions options;
                    PendingIntent(int code, Intent intent, int flags, ActivityOptions options) {
                        this.code = code; this.intent = intent; this.flags = flags; this.options = options;
                    }
                    static PendingIntent getActivity(Context c, int code, Intent intent, int flags, ActivityOptions o) {
                        return new PendingIntent(code, intent, flags, o);
                    }
                }
                static final int ENTER_REQUEST = 1, RETURN_REQUEST = 2;
                public static void verify() {
                    Context context = new Context();
                    PendingIntent enter = tileClick(context);
                    check(enter.intent.component.equals("PhoneDesktopEntryActivity") && enter.intent.action.equals("enter")
                            && (enter.intent.flags & Intent.FLAG_ACTIVITY_NEW_TASK) != 0, "entry intent");
                    check(enter.options.display == 0 && enter.flags == 3 && enter.code == ENTER_REQUEST, "entry launch");
                    active = true; live = new DesktopDisplayTarget("live");
                    PendingIntent back = tileClick(context);
                    check(back.intent.component.equals("host") && back.intent.target == live
                            && back.options.display == 0 && back.code == RETURN_REQUEST,
                            "return did not address the running phone host");
                    live = null;
                    check(tileClick(context).intent.target.name.equals("phone"), "return without a live binding");
                }
                """ + RuntimeSourceFixture.methods("PhoneDesktopMode", "active", "target", "enterIntent", "tileClick"));
    }

    @Test
    public void returnToAndroidClosesOnlyThePhoneDesktopToHome() throws Exception {
        RuntimeSourceFixture.verify("""
                static List<String> closes = new ArrayList<>();
                static class R { static class string {
                    static final int status_desktop_closing = 1, status_close_desktop_failed = 2;
                } }
                static class Log { static void i(String tag, String message) { } }
                static final String TAG = "test";
                enum DesktopCloseMode { CONTROL_PANEL, HOME, EXIT }
                static class DesktopDisplayTarget { static final DesktopDisplayTarget PHONE = new DesktopDisplayTarget(); }
                static class PhoneDesktopMode { static DesktopDisplayTarget target() { return DesktopDisplayTarget.PHONE; } }
                interface ResultCallback { void onComplete(boolean success); }
                static class DesktopOperations {
                    static void closeDesktop(DesktopDisplayTarget target, DesktopCloseMode mode, ResultCallback callback) {
                        closes.add((target == DesktopDisplayTarget.PHONE ? "phone " : "other ") + mode);
                        callback.onComplete(true);
                    }
                }
                static class Host { void showSessionStatus(String status) { } }
                static class Activity { String getString(int id) { return "status"; } }
                final Host mHost = new Host();
                final Activity mActivity = new Activity();
                volatile boolean mOperationInProgress;
                int finished;
                void finishCloseDesktop(boolean success, String code, int message) { finished++; }
                String closeFailureCode(DesktopDisplayTarget target) { return "DISPLAY-CLOSE-001"; }
                public static void verify() {
                    Fixture f = new Fixture();
                    f.returnToAndroid();
                    check(closes.equals(List.of("phone HOME")) && f.finished == 1 && !f.mOperationInProgress,
                            "return did not close to Android's HOME");
                    f.closeDesktop(new DesktopDisplayTarget());
                    check(closes.get(1).equals("other CONTROL_PANEL"), "Close desktop changed destination");
                }
                """ + RuntimeSourceFixture.methods("MagicDeskSessionController", "returnToAndroid", "closeDesktop")
                // Leave the overloads under test: the Activity's own and the exit coordinator's go.
                .replaceAll("(?s)void closeDesktop\\(\\) \\{.*?\\n    }\\n", "")
                .replaceAll("(?s)public void closeDesktop\\(\\s*final MagicDeskExitCoordinator.*?\\n {20}}\\n", ""));
    }

    @Test
    public void entryPointsAreDeclaredForSystemUiAndTheLauncherOnly() throws Exception {
        final var document = DocumentBuilderFactory.newDefaultNSInstance().newDocumentBuilder()
                .parse(Path.of("src/main/AndroidManifest.xml").toFile());
        final Element tile = component(document.getElementsByTagName("service"), ".PhoneDesktopTileService");
        assertEquals("true", tile.getAttributeNS(ANDROID, "exported"));
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", tile.getAttributeNS(ANDROID, "permission"));
        assertEquals("@string/phone_desktop_label", tile.getAttributeNS(ANDROID, "label"));
        final Element action = (Element) tile.getElementsByTagName("action").item(0);
        assertEquals("android.service.quicksettings.action.QS_TILE", action.getAttributeNS(ANDROID, "name"));
        assertEquals("true", metaData(tile, "android.service.quicksettings.ACTIVE_TILE"));
        assertEquals("true", metaData(tile, "android.service.quicksettings.TOGGLEABLE_TILE"));

        final Element entry = component(document.getElementsByTagName("activity"), ".PhoneDesktopEntryActivity");
        assertEquals("false", entry.getAttributeNS(ANDROID, "exported"));
        assertEquals("true", entry.getAttributeNS(ANDROID, "excludeFromRecents"));
        assertEquals("true", entry.getAttributeNS(ANDROID, "noHistory"));
        assertEquals("", entry.getAttributeNS(ANDROID, "taskAffinity"));
        assertTrue(entry.hasAttributeNS(ANDROID, "taskAffinity"));
        assertEquals(0, entry.getElementsByTagName("intent-filter").getLength());
    }

    @Test
    public void desktopChromeAndSettingsOfferTheSwitchOnlyWhereItApplies() throws Exception {
        final String footer = RuntimeSourceFixture.methods("ControlCenterController", "renderMain");
        final int gate = footer.indexOf("if (mActivity.hostsPhoneDesktop()) {");
        assertTrue("Control Center must gate Return to Android on the phone workspace", gate >= 0);
        assertTrue(footer.indexOf("mActivity.returnToAndroid()", gate) > gate);
        final String host = RuntimeSourceFixture.methods("DesktopShellActivity", "hostsPhoneDesktop");
        assertTrue(host.contains("mDisplayTarget != null && mDisplayTarget.isDefaultWorkspace()"));
        final String render = RuntimeSourceFixture.methods("SettingsView", "render");
        assertTrue(render.contains("mPhoneDesktopShortcut.setEnabled(mDesktopSettingsAvailable);"));
        assertTrue(render.contains("mPhoneDesktopTile.setEnabled(mDesktopSettingsAvailable);"));
        for (final String method : new String[] {"onCreate", "refreshDesktopTasks", "desktopTransitionFinished"}) {
            assertTrue(method + " must refresh the tile", RuntimeSourceFixture.methods("MagicDeskRuntimeService", method)
                    .contains("PhoneDesktopMode.refreshTile(this);"));
        }
        assertTrue("the Control Panel publishes the launcher entry while in front",
                RuntimeSourceFixture.methods("ControlActivity", "onCreate")
                        .contains("PhoneDesktopMode.publishShortcut(this);"));
    }

    private static Element component(final NodeList nodes, final String name) {
        for (int i = 0; i < nodes.getLength(); i++) {
            final Element element = (Element) nodes.item(i);
            if (name.equals(element.getAttributeNS(ANDROID, "name"))) return element;
        }
        throw new AssertionError("missing " + name);
    }

    private static String metaData(final Element parent, final String name) {
        final NodeList nodes = parent.getElementsByTagName("meta-data");
        for (int i = 0; i < nodes.getLength(); i++) {
            final Element element = (Element) nodes.item(i);
            if (name.equals(element.getAttributeNS(ANDROID, "name"))) return element.getAttributeNS(ANDROID, "value");
        }
        throw new AssertionError("missing meta-data " + name);
    }
}
