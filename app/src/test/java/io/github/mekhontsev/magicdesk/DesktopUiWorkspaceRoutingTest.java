package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopUiWorkspaceRoutingTest {
    @Test public void fileShortcutsUseTheSelectedHostWithoutRequiringSystemDesktop() throws Exception {
        RuntimeSourceFixture.verify("""
                static class DesktopApplicationShortcut { }
                static class DesktopLaunchArguments { }
                static class DesktopWebShortcut { }
                static class DesktopShellActivity {
                    int launches;
                    int getCurrentDisplayId() { return 7; }
                    Object panels() { return null; }
                    boolean launchDesktopShortcut(DesktopApplicationShortcut app, DesktopLaunchArguments args, String path) {
                        check("example.desktop".equals(path), "lost entry identity");
                        launches++; return true;
                    }
                    boolean launchDesktopWebShortcut(DesktopWebShortcut shortcut) { launches++; return true; }
                }
                static class BuiltInWindowRegistry {
                    static DesktopShellActivity host = new DesktopShellActivity();
                    static DesktopShellActivity composed(int id, String key) { return id == 7 ? host : null; }
                }
                DesktopShellActivity usableDesktop(int display, boolean panels) { return null; }
                public static void verify() {
                    var gateway = new Fixture();
                    check(gateway.launchDesktopShortcut(new DesktopApplicationShortcut(), new DesktopLaunchArguments(),
                            "example.desktop", 7), "local desktop entry dropped");
                    check(gateway.launchDesktopWebShortcut(new DesktopWebShortcut(), 7), "local web shortcut dropped");
                    check(!gateway.launchDesktopWebShortcut(new DesktopWebShortcut(), 6), "wrong display borrowed");
                    check(BuiltInWindowRegistry.host.launches == 2, "wrong launch count");
                }
                """ + RuntimeSourceFixture.methods("DesktopUiGateway",
                        "windowHost", "launchDesktopShortcut", "launchDesktopWebShortcut"));
    }

    @Test
    public void queuedActionDoesNotFollowReplacedHostOrClosedWorkspace() throws Exception {
        RuntimeSourceFixture.verify("""
                static class DesktopShellActivity {
                    int displayId = 7;
                    boolean finishing, destroyed, local;
                    Object composedWindows() { return local ? this : null; }
                    Runnable queued;
                    int getCurrentDisplayId() { return displayId; }
                    boolean isFinishing() { return finishing; }
                    boolean isDestroyed() { return destroyed; }
                    void runOnUiThread(Runnable action) { queued = action; }
                }
                static class BuiltInWindowRegistry {
                    static DesktopShellActivity host;
                    static DesktopShellActivity composed(int id, String unique) { return host; }
                }
                static class DesktopWorkspaceRuntime {
                    DesktopShellActivity host;
                    DesktopShellActivity host() { return host; }
                }
                static class Registry {
                    DesktopWorkspaceRuntime current;
                    DesktopWorkspaceRuntime workspace(int displayId) {
                        return current != null && current.host.displayId == displayId
                                ? current : null;
                    }
                }
                static class Gateway {
                    final Object mHostLock = new Object();
                    final Registry mSession = new Registry();
                """ + RuntimeSourceFixture.methods("DesktopUiGateway",
                        "postToHost", "isCurrentHost", "isUsable") + "}\n" + """
                public static void verify() {
                    Gateway gateway = new Gateway();
                    DesktopShellActivity first = new DesktopShellActivity();
                    DesktopWorkspaceRuntime workspace = new DesktopWorkspaceRuntime();
                    workspace.host = first;
                    gateway.mSession.current = workspace;
                    int[] calls = {0};
                    gateway.postToHost(first, () -> calls[0]++);
                    first.queued.run();
                    check(calls[0] == 1, "current host lost its UI action");

                    gateway.postToHost(first, () -> calls[0]++);
                    workspace.host = new DesktopShellActivity();
                    first.queued.run();
                    check(calls[0] == 1, "old host callback survived recreation");

                    DesktopShellActivity replacement = workspace.host;
                    gateway.postToHost(replacement, () -> calls[0]++);
                    gateway.mSession.current = null;
                    replacement.queued.run();
                    check(calls[0] == 1, "closed workspace ran a UI action");

                    DesktopShellActivity local = new DesktopShellActivity();
                    local.local = true;
                    BuiltInWindowRegistry.host = local;
                    gateway.postToHost(local, () -> calls[0]++);
                    local.queued.run();
                    check(calls[0] == 2, "composed workspace rejected its host");
                    gateway.postToHost(local, () -> calls[0]++);
                    BuiltInWindowRegistry.host = new DesktopShellActivity();
                    local.queued.run();
                    check(calls[0] == 2, "composed action followed replacement");

                    workspace.host = first;
                    gateway.mSession.current = workspace;
                    first.finishing = true;
                    check(!gateway.isCurrentHost(first), "finishing host accepted");
                    first.finishing = false;
                    first.destroyed = true;
                    check(!gateway.isCurrentHost(first), "destroyed host accepted");
                }
                """);
    }
}
