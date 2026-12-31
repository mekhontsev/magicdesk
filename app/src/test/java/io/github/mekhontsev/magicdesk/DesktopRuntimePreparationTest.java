package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.Assert.assertTrue;

public final class DesktopRuntimePreparationTest {
    @Test public void coldStartNeedsReadyCallbackAndEachStartGetsItsOwnAcknowledgement() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() throws Exception {
                    prepareDesktop(new Context(), 7);
                    check(starts == 1 && DESKTOP_PREPARATIONS.isEmpty(), "cold start not acknowledged");
                    acknowledge = false;
                    try { prepareDesktop(new Context(), 7); throw new AssertionError("previous acknowledgement reused"); }
                    catch (IOException expected) { check(expected.getCause() instanceof TimeoutException, "wrong failure"); }
                    check(DESKTOP_PREPARATIONS.isEmpty(), "failed preparation retained callback");
                    var stale=last;check(claimPreparation(preparationId(stale))==null,"late service intent restarted timed-out preparation");
                    acknowledge = true;
                    prepareDesktop(new Context(), 7);
                    check(starts == 3, "retry did not start service");
                }
                """);
    }

    @Test public void overlappingRequestsOnOneDisplayKeepTheirOwnTerminalResults() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify()throws Exception{
                    var denied=new IllegalStateException("start rejected");
                    try {
                        prepareDesktop(new Context(){
                            @Override void startForegroundService(Intent intent){
                                var first=claimPreparation(preparationId(intent));
                                check(first.displayId()==7 && claimPreparation(preparationId(intent))==null,"request claimed twice");
                                try {prepareDesktop(new Context(),7);}
                                catch(IOException e){throw new AssertionError(e);}
                                check(!first.ready().isDone(),"second start completed first");
                                first.ready().completeExceptionally(denied);
                            }
                        },7);
                        throw new AssertionError("failure not delivered");
                    } catch(IOException e){check(e.getCause()==denied,"lost startup error: "+e);}
                    check(DESKTOP_PREPARATIONS.isEmpty(),"leaked registration");
                }
                """);
    }

    @Test public void preparationPrecedesHomeLease() throws Exception {
        final String source = Files.readString(Path.of(RuntimeSourceFixture.MAIN + "DesktopSessionController.java"));
        RuntimeSourceFixture.assertOrder(source, "MagicDeskRuntime.prepareDesktop(", "DesktopHomeRoleLease.prepare(");
        RuntimeSourceFixture.assertOrder(source, "RuntimeCapabilities.requireDesktop();", "DisplayProfileController.prepareTarget(");
        RuntimeSourceFixture.assertOrder(source, "DesktopRuntimeBridge.noteDesktopTarget(", "DesktopSystemTheme.prepare();");
        RuntimeSourceFixture.assertOrder(source, "DesktopSystemTheme.prepare();", "DesktopHomeRoleLease.activate(");
        RuntimeSourceFixture.assertOrder(source, "DesktopRuntimeBridge.noteDesktopTarget(",
                "LocalDesktopSessionState.markCleanupPending(", "DesktopHomeRoleLease.activate(");
    }

    @Test public void selfTestSelectsDisplayBeforeRecordedDesktopStartup() throws Exception {
        RuntimeSourceFixture.verify("""
                enum DesktopSelfTestTarget { PHONE, SIMULATED, EXTERNAL }
                static class DesktopDisplayTarget {
                    static final DesktopDisplayTarget PHONE = new DesktopDisplayTarget();
                    static DesktopDisplayTarget phone() { return PHONE; }
                }
                enum DesktopEngine { SYSTEM, MAGICDESK;
                    static boolean active;
                    static boolean hasAny() { return active; }
                }
                static class DesktopSelfTestRunState {
                    static final DesktopSelfTestRunState state = new DesktopSelfTestRunState();
                    DesktopEngine engine = DesktopEngine.SYSTEM;
                    static DesktopSelfTestRunState snapshot() { return state; }
                }
                static class AutomationDeviceState {
                    static AutomationDeviceState capture(Object c) { return new AutomationDeviceState(); }
                    String selfTestUnavailableReason(DesktopEngine engine) {
                        check(engine == DesktopSelfTestRunState.state.engine, "checked wrong engine");
                        return null;
                    }
                }
                static class DesktopSelfTestHostObserver { static int starts; static void begin(long id) { starts++; } }
                Object mContext;
                long mRunId = 1;
                DesktopSelfTestTarget mTarget = DesktopSelfTestTarget.PHONE;
                boolean preparing() { return true; }
                void finishPreparation(boolean cancel,String reason) { throw new AssertionError(reason); }
                String rejection;
                void completePreparation(boolean cancel,String reason) { rejection = reason; }
                int runs, externalProbes;
                DesktopDisplayTarget selectedDisplay;
                void run(DesktopDisplayTarget target) {
                    runs++;
                    selectedDisplay = target;
                }
                void probeExternal() { externalProbes++; }
                public static void verify() {
                    Fixture phone = new Fixture();
                    phone.prepare();
                    check(phone.runs == 1 && phone.selectedDisplay == DesktopDisplayTarget.PHONE,
                            "phone target did not reach the recorded test");
                    check(phone.externalProbes == 0, "phone requested external display discovery");

                    Fixture simulated = new Fixture();
                    simulated.mTarget = DesktopSelfTestTarget.SIMULATED;
                    simulated.prepare();
                    check(simulated.runs == 1 && simulated.selectedDisplay == null,
                            "simulated display must be created inside the recorded test");
                    check(simulated.externalProbes == 0, "simulated target requested external display discovery");

                    Fixture external = new Fixture();
                    external.mTarget = DesktopSelfTestTarget.EXTERNAL;
                    external.prepare();
                    check(external.externalProbes == 1 && external.runs == 0,
                            "external test started without selecting its display");
                    check(DesktopSelfTestHostObserver.starts == 3, "missing system observer");
                    DesktopSelfTestRunState.state.engine = DesktopEngine.MAGICDESK;
                    Fixture windowed = new Fixture();
                    windowed.prepare();
                    check(windowed.runs == 1 && DesktopSelfTestHostObserver.starts == 3, "Windowed started a system observer");
                    DesktopEngine.active = true;
                    Fixture busy = new Fixture();
                    busy.prepare();
                    check(busy.runs == 0 && busy.rejection != null && DesktopSelfTestHostObserver.starts == 3,
                            "existing desktop was not protected");
                }
                """ + RuntimeSourceFixture.methods("DesktopSelfTestLauncher", "prepare"));
    }

    private static String fixture() throws Exception {
        return """
                static class Context {
                    void startForegroundService(Intent intent) { starts++;last=intent;
                        if (acknowledge) claimPreparation(preparationId(intent)).ready().complete(null); }
                }
                static class Intent {
                    long requestId;
                    Intent(Context context, Class<?> service) {}
                    Intent putExtra(String key, long id) { requestId = id; return this; }
                    long getLongExtra(String key,long fallback){return requestId;}
                }
                static final String EXTRA_PREPARATION = "ticket";
                static long sNextPreparation;
                static Intent last;
                static class MagicDeskRuntimeService {}
                static class Looper { static Object myLooper() { return null; }
                    static Object getMainLooper() { return new Object(); } }
                static class ExternalDisplayController { static final long START_TIMEOUT_MS = 5L; }
                static class MagicDeskRuntime {}
                static class RuntimeCapabilities { static void requireDesktop() {} }
                static Map<Long, DesktopPreparation> DESKTOP_PREPARATIONS = new HashMap<>();
                static boolean acknowledge = true;
                static int starts;

                """ + RuntimeSourceFixture.nestedClass("MagicDeskRuntime","DesktopPreparation")
                + RuntimeSourceFixture.methods("MagicDeskRuntime", "prepareDesktop", "claimPreparation","preparationId")
                        .replace("android.os.Looper", "Looper");
    }
}
