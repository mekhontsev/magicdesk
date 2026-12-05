package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopShortcutRoutingTest {
    @Test public void routedKeyboardsUseCommittedInventoryNotTheOtherProcessesCache() throws Exception {
        RuntimeSourceFixture.verify("""
                public static class InputDevice {
                    static final int KEYBOARD_TYPE_ALPHABETIC = 2;
                    int display; boolean virtual, external = true; int type = 2;
                    InputDevice(int target) { display = target; }
                    boolean isVirtual() { return virtual; }
                    boolean isExternal() { return external; }
                    int getKeyboardType() { return type; }
                    public int getAssociatedDisplayId() { return display; }
                    static int[] getDeviceIds() { throw new AssertionError("stale process cache"); }
                    static InputDevice getDevice(int id) { throw new AssertionError("stale process cache"); }
                }
                public static class InputManager {
                    Map<Integer, InputDevice> devices = new LinkedHashMap<>();
                    public int[] getInputDeviceIds() {
                        return devices.keySet().stream().mapToInt(Integer::intValue).toArray();
                    }
                    public InputDevice getInputDevice(int id) { return devices.get(id); }
                }
                final InputManager mInputManager = new InputManager();
                final java.lang.reflect.Method mGetInputDeviceIds = method("getInputDeviceIds");
                final java.lang.reflect.Method mGetInputDevice = method("getInputDevice", int.class);
                static java.lang.reflect.Method method(String name, Class<?>... args) {
                    try { return InputManager.class.getMethod(name, args); }
                    catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                }
                """ + RuntimeSourceFixture.methods("FrameworkInputRoutingApi", "keyboardDeviceIds") + """
                public static void verify() throws Exception {
                    Fixture api = new Fixture();
                    InputDevice keyboard = new InputDevice(41);
                    api.mInputManager.devices.put(57, keyboard);
                    api.mInputManager.devices.put(58, new InputDevice(0));
                    InputDevice virtual = new InputDevice(41); virtual.virtual = true;
                    api.mInputManager.devices.put(59, virtual);
                    InputDevice internal = new InputDevice(41); internal.external = false;
                    api.mInputManager.devices.put(60, internal);
                    InputDevice buttons = new InputDevice(41); buttons.type = 1;
                    api.mInputManager.devices.put(61, buttons);
                    api.mInputManager.devices.put(62, null);
                    check(Arrays.equals(api.keyboardDeviceIds(41), new int[] {57}),
                            "committed keyboard route lost or foreign device admitted");
                    keyboard.display = 0;
                    check(api.keyboardDeviceIds(41).length == 0, "old route retained");
                    check(Arrays.equals(api.keyboardDeviceIds(0), new int[] {57, 58}),
                            "new route not observed without local cache invalidation");
                    api.mInputManager.devices.clear();
                    check(api.keyboardDeviceIds(0).length == 0, "disconnected keyboard retained");
                }
                """);
    }

    @Test public void callbacksRearmGenerationObservationAndDiscardStaleReplies() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class InputDevice {
                    static boolean materialized;
                    static boolean fail;
                    static int[] getDeviceIds() {
                        if (fail) throw new IllegalStateException("inventory unavailable");
                        return new int[] {57};
                    }
                    static InputDevice getDevice(int id) { materialized = true; return new InputDevice(); }
                }
                static class DesktopOperations {
                    static List<Runnable> work = new ArrayList<>();
                    static void executeSerialized(Runnable r) { work.add(r); }
                }
                static class Handler {
                    List<Runnable> replies = new ArrayList<>();
                    void post(Runnable r) { replies.add(r); }
                }
                static class ShellAccess {
                    static int[] ids = {57};
                    static int[] routedKeyboardDeviceIds(int display) throws IOException { return ids; }
                }
                static class CompatibilityDiagnostics {
                    static int failures;
                    static void record(String a, String b, String c, Exception d) { failures++; }
                }
                static final Handler MAIN = new Handler();
                """ + RuntimeSourceFixture.nestedClass("DesktopShortcutService","Target")
                + RuntimeSourceFixture.nestedClass("DesktopShortcutService","Route") + """
                static Target sTarget = new Target(41, true);
                static DesktopShortcutService sInstance;
                static class HostedKeyboardShortcuts { int releases; void cancel() { releases++; } }
                static class KeyboardShortcutStateMachine { boolean cancelSelection() { return true; } }
                static int selections;
                static void cancelSelections(){selections++;}
                static class DesktopShortcutService {
                    int mDeviceGeneration;
                    Route mRoute = new Route(sTarget,Set.of());
                    Map<Integer, KeyboardShortcutStateMachine> mKeyboards = new HashMap<>();
                    Map<Integer, HostedKeyboardShortcuts> mHostedKeyboards = new HashMap<>();
                """ + RuntimeSourceFixture.methods("DesktopShortcutService", "refreshRouting", "observeRoute",
                        "confirmed", "publish", "revokeDevice", "onInputDeviceChanged", "onInputDeviceRemoved") + """
                }
                public static void verify() {
                    DesktopShortcutService service = sInstance = new DesktopShortcutService();
                    service.refreshRouting();
                    check(InputDevice.materialized, "route commit callback would be suppressed");
                    DesktopOperations.work.remove(0).run();
                    MAIN.replies.remove(0).run();
                    check(service.confirmed(sTarget).equals(Set.of(57)), "original route not published");
                    var hosted = new HostedKeyboardShortcuts();
                    service.mHostedKeyboards.put(57, hosted);
                    service.mKeyboards.put(57, new KeyboardShortcutStateMachine());
                    service.refreshRouting();
                    DesktopOperations.work.remove(0).run();
                    InputDevice.materialized = false;
                    sTarget = new Target(42,true);
                    check(service.confirmed(sTarget).isEmpty(), "route admitted before main callback");
                    service.refreshRouting();
                    check(InputDevice.materialized, "next generation was not rearmed");
                    check(service.confirmed(sTarget).isEmpty(), "old keyboard admitted on unconfirmed target");
                    check(hosted.releases==1 && selections==1, "route loss retained commands");
                    sTarget = new Target(41,true);
                    service.refreshRouting();
                    MAIN.replies.remove(0).run();
                    check(service.confirmed(sTarget).isEmpty(), "old-target reply published after reselection");
                    DesktopOperations.work.remove(0).run();
                    MAIN.replies.remove(0).run();
                    check(service.confirmed(sTarget).isEmpty(), "superseded reply published");
                    ShellAccess.ids = new int[] {58};
                    DesktopOperations.work.remove(0).run();
                    MAIN.replies.remove(0).run();
                    check(service.confirmed(sTarget).equals(Set.of(58)), "current route not published");
                    InputDevice.fail = true;
                    service.onInputDeviceRemoved(58);
                    check(CompatibilityDiagnostics.failures==1, "inventory failure missing from diagnostics");
                    check(service.confirmed(sTarget).isEmpty(), "removed device survived failed refresh");
                    InputDevice.fail = false;
                    service.refreshRouting();
                    DesktopOperations.work.remove(0).run();
                    MAIN.replies.remove(0).run();
                    service.onInputDeviceChanged(58);
                    check(service.confirmed(sTarget).isEmpty(), "unconfirmed changed device admitted");
                    DesktopOperations.work.remove(0).run();
                    service.onInputDeviceRemoved(58);
                    MAIN.replies.remove(0).run();
                    check(service.confirmed(sTarget).isEmpty(), "removed device resurrected by outstanding reply");
                    ShellAccess.ids = new int[]{};
                    DesktopOperations.work.remove(0).run();
                    MAIN.replies.remove(0).run();
                    sTarget = new Target(-1,false);
                    service.refreshRouting();
                    check(service.confirmed(sTarget).isEmpty(), "release retained shortcut eligibility");
                    check(DesktopOperations.work.isEmpty(), "inactive target queried shell");
                }
                ""","ResourceCleanup");
    }
}
