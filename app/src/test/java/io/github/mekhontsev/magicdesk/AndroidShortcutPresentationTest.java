package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.json.JSONObject;
import org.junit.Test;

public final class AndroidShortcutPresentationTest {
    @Test public void shellListsAndOpensShortcutsInItsClientsProfile() throws Exception {
        String methods = RuntimeSourceFixture.methods("ShellCommandService", "queryAppShortcuts", "getShortcutLaunchIntent")
                .replace("android.app.PendingIntent", "PendingIntent")
                .replace("android.os.Process", "Process");
        RuntimeSourceFixture.verify("""
                record UserHandle(int id) {
                    static UserHandle getUserHandleForUid(int uid) { return new UserHandle(uid / 100000); }
                }
                record Context() { Context getApplicationInfo() { return this; } static int uid = 1010042; }
                static class Process { static UserHandle myUserHandle() { return new UserHandle(0); } }
                record ShortcutInfo(UserHandle getUserHandle) {
                    String getPackage() { return "notes"; }
                    String getId() { return "compose"; }
                    boolean isEnabled() { return true; }
                }
                record PendingIntent(UserHandle user) {}
                static class LauncherApps {
                    static class ShortcutQuery {
                        ShortcutQuery setQueryFlags(int flags) { return this; }
                        ShortcutQuery setPackage(String pkg) { return this; }
                        ShortcutQuery setShortcutIds(List<String> ids) { return this; }
                    }
                    List<ShortcutInfo> getShortcuts(ShortcutQuery q, UserHandle u) {
                        return List.of(new ShortcutInfo(u));
                    }
                    PendingIntent getShortcutIntent(String p, String id, Object b, UserHandle u) {
                        return new PendingIntent(u);
                    }
                }
                static class AndroidShortcutSpec { static void requireId(String id) {} }
                static class FrameworkUserApi {
                """ + RuntimeSourceFixture.methods("FrameworkUserApi", "clientUserHandle")
                        .replace("android.content.Context", "Context") + """
                }
                static class ShellShortcutGateway {
                    static final int QUERY_FLAGS = 1;
                    static LauncherApps launcherApps(Context c) { return new LauncherApps(); }
                """ + RuntimeSourceFixture.methods("ShellShortcutGateway", "query", "require", "launchIntent") + """
                }
                static final Context mContext = new Context();
                """ + methods + """
                public static void verify() {
                    var adapter = new Fixture();
                    var client = new UserHandle(10);
                    check(adapter.queryAppShortcuts("notes")[0].getUserHandle().equals(client), "listed shell profile");
                    check(adapter.getShortcutLaunchIntent("notes", "compose").user().equals(client), "opened shell profile");
                }
                """);
    }
    @Test
    public void existingModeOnlyPresentationsRemainSupported() {
        for (final DesktopLaunchMode mode : DesktopLaunchMode.values()) {
            AndroidIntegrationGateway.requireShortcutPresentation(
                    DesktopLaunchPresentation.forMode(mode));
        }
    }

    @Test
    public void unsupportedTaskInstanceAndGeometryRequestsFailBeforeDispatch() throws Exception {
        for (final JSONObject args : new JSONObject[] {
                new JSONObject().put("instance", "new"),
                new JSONObject().put("mode", "windowed").put("bounds",
                        new JSONObject().put("x", 100).put("y", 100)
                                .put("width", 5000).put("height", 5000)),
                new JSONObject().put("mode", "fullscreen").put("preferredTaskId", 42)}) {
            final var presentation = AndroidIntegrationRequest.parsePresentation(
                    args, DesktopTaskInstancePolicy.REUSE_EXISTING);
            assertThrows(IllegalArgumentException.class,
                    () -> AndroidIntegrationGateway.requireShortcutPresentation(presentation));
        }
    }

    @Test
    public void gatewayValidatesBeforeCallingTheShortcutBridge() throws Exception {
        final String source = Files.readString(Path.of(
                "src/main/java/io/github/mekhontsev/magicdesk/AndroidIntegrationGateway.java"));
        final String execute = source.substring(source.indexOf(
                "private DesktopAutomationResult executeShortcut("), source.indexOf(
                "static void requireShortcutPresentation("));
        final int validate = execute.indexOf("requireShortcutPresentation(action.presentation)");
        assertTrue(validate >= 0);
        assertTrue(validate < execute.indexOf("ShellAccess.getShortcutLaunchIntent("));
        assertTrue(validate < execute.indexOf("DesktopRuntimeBridge.invokeAppActionObserved("));
        final String invoke = source.substring(source.indexOf(
                "DesktopAutomationResult invokeAppAction("), source.indexOf(
                "DesktopAutomationResult listNotifications("));
        assertTrue(invoke.contains("AndroidIntegrationRequest.parsePresentation("));
        assertTrue(invoke.contains("launchTarget(args)"));
    }
}
