package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public final class DesktopSelfTestManifestTest {

    @Test
    public void windowFixtureRetainsOrdinaryTaskLifetime() throws Exception {
        verifyFixture(".DesktopSelfTestActivity");
    }

    @Test
    public void browserFixtureRetainsOrdinaryTaskLifetime() throws Exception {
        verifyFixture(".DesktopSelfTestBrowserActivity");
    }

    @Test public void commandsAddressTheInstalledPackageAndTheExactFixture() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", RuntimeSourceFixture.methods(
                "DesktopSelfTestActivity", "command", "requestRecreation", "requestImmersive", "requestChild") + """
                static final String ACTION_RECREATE="recreate", ACTION_SET_IMMERSIVE="immersive",
                        ACTION_LAUNCH_CHILD="child", EXTRA_TARGET_TOKEN="target", EXTRA_IMMERSIVE="enabled",
                        EXTRA_CHILD_TOKEN="next";
                static class Context {
                    Intent last;
                    String getPackageName() { return "test.variant"; }
                    void sendBroadcast(Intent intent) { last = intent; }
                }
                static class Intent {
                    String pkg, action;
                    Map<String,Object> extras = new HashMap<>();
                    Intent(String action) { this.action = action; }
                    Intent setPackage(String pkg) { this.pkg = pkg; return this; }
                    Intent putExtra(String name, Object value) { extras.put(name, value); return this; }
                }
                static void expect(Context c, String action, Map<String,Object> extras) {
                    check(c.getPackageName().equals(c.last.pkg) && action.equals(c.last.action)
                            && extras.equals(c.last.extras), "incorrect command " + action);
                }
                public static void verify() {
                    Context c = new Context();
                    requestRecreation(c, "first");
                    expect(c, "recreate", Map.of("target", "first"));
                    requestImmersive(c, "second", false);
                    expect(c, "immersive", Map.of("target", "second", "enabled", false));
                    requestChild(c, "parent", "child-2");
                    expect(c, "child", Map.of("target", "parent", "next", "child-2"));
                }
                """);
    }

    private static void verifyFixture(final String name) throws Exception {
        var activity = TestManifest.component("activity", name);
        // Android can trim an excluded task launched behind HOME before reveal.
        assertFalse(name, Boolean.parseBoolean(TestManifest.attribute(activity, "excludeFromRecents")));
        assertFalse(name, Boolean.parseBoolean(TestManifest.attribute(activity, "noHistory")));
        TestManifest.assertAttribute(activity, "permission", "android.permission.MANAGE_ACTIVITY_TASKS");
        TestManifest.assertAttribute(activity, "resizeableActivity", "true");
        // A focused hardware-input target must not trigger tablet IME avoidance.
        assertTrue(name, java.util.Arrays.asList(
                TestManifest.attribute(activity, "windowSoftInputMode").split("[|]"))
                .contains("stateAlwaysHidden"));
    }
}
