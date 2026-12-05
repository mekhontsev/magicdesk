package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public final class DebugSelfTestActivityTest {
    @Test
    public void rejectedDesktopDoesNotStartDebugSetupOrDiagnostics() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Bundle {}
                static class Activity { protected void onCreate(Bundle state) {} }
                static class Log { static void e(String tag,String message) {} }
                enum LaunchTarget { PHONE }
                static class RuntimeCapabilities {
                    static RuntimeException denial;
                    static void requireDesktop() { if (denial != null) throw denial; }
                }
                static class Debug extends Activity {
                    String TAG="";
                    boolean ready;
                    int setups, launches, finishes, readinessChecks;
                    Object getIntent() {return null;}
                    LaunchTarget readTarget(Object intent) {return LaunchTarget.PHONE;}
                    boolean runtimeReady(){readinessChecks++; return ready;}
                    void launchDiagnostics(LaunchTarget target){launches++;}
                    void prepareRuntime(LaunchTarget target){setups++;}
                    void finish(){finishes++;}
                """ + RuntimeSourceFixture.methods(
                        java.nio.file.Path.of("src/debug/java/io/github/mekhontsev/magicdesk/DebugSelfTestActivity.java")
                                .toAbsolutePath().toString(), "onCreate") + """
                }
                public static void verify() {
                    var d = new Debug();
                    for (var e : new RuntimeException[]{new UnsupportedOperationException(),new IllegalStateException()}) {
                        RuntimeCapabilities.denial=e; d.onCreate(null);
                    }
                    check(d.finishes==2 && d.readinessChecks==0 && d.setups==0 && d.launches==0,
                            "unavailable Desktop touched debug setup");
                    RuntimeCapabilities.denial=null; d.onCreate(null);
                    d.ready=true; d.onCreate(null);
                    check(d.setups==1 && d.launches==1, "available debug launch lost");
                }
                """);
    }

    @Test
    public void acceptsOnlyExplicitDebugTargets() {
        assertEquals(DebugSelfTestActivity.LaunchTarget.PHONE,
                DebugSelfTestActivity.LaunchTarget.parse("phone"));
        assertEquals(DebugSelfTestActivity.LaunchTarget.SIMULATED,
                DebugSelfTestActivity.LaunchTarget.parse("SIMULATED"));
        assertEquals(DebugSelfTestActivity.LaunchTarget.WIRED,
                DebugSelfTestActivity.LaunchTarget.parse("wired"));
        assertEquals(DebugSelfTestActivity.LaunchTarget.WIRELESS,
                DebugSelfTestActivity.LaunchTarget.parse("WIRELESS"));
    }

    @Test
    public void invalidDebugTargetDoesNotFallBackToSimulated() {
        assertNull(DebugSelfTestActivity.LaunchTarget.parse(null));
        assertNull(DebugSelfTestActivity.LaunchTarget.parse(""));
        assertNull(DebugSelfTestActivity.LaunchTarget.parse("EXTERNAL"));
        assertNull(DebugSelfTestActivity.LaunchTarget.parse("typo"));
    }
}
