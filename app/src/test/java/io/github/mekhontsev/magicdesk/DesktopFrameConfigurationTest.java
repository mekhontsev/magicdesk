package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Desktop decides whether it frames windows from its setup audit, which starts over when the
 * privileged service restarts: the observer is configured with an undecided framing until the
 * audit returns, and then again with its decision, so new windows are framed and the windows a
 * service that ended left are taken on, or return to freeform when Desktop frames none.
 */
public final class DesktopFrameConfigurationTest {
    @Test public void theObserverTakesTheFramingOnceTheAuditDecidesIt() throws Exception {
        verify("""
                Fixture controller = new Fixture();
                final WindowFraming framed = WindowFraming.framed(new WindowFrameGeometry(72, 16));
                // The watcher reconnects to a restarted service before the audit returns.
                controller.configureTaskWatcher();
                check(controller.configured.equals(List.of(WindowFraming.UNDECIDED)),
                        "configured: " + controller.configured);
                controller.onWindowFramingChanged();
                check(controller.configured.size() == 1, "an unchanged framing configured the observer again");

                audit(FrameworkDesktopShellApi.Mode.BASIC);
                controller.onWindowFramingChanged();
                check(controller.configured.equals(List.of(WindowFraming.UNDECIDED, framed)),
                        "the observer did not take the frame once the audit returned: "
                                + controller.configured);
                controller.onWindowFramingChanged();
                check(controller.configured.size() == 2, "the same framing was configured twice");

                // An audit that finds another caption decides that Desktop frames none, and an
                // audit that fails decides it too: either way the observer must hear it.
                checking();
                controller.onWindowFramingChanged();
                audit(FrameworkDesktopShellApi.Mode.NATIVE);
                controller.onWindowFramingChanged();
                checking();
                controller.onWindowFramingChanged();
                DesktopSetupStatus.snapshot = new DesktopSetupStatus.Snapshot(
                        DesktopSetupStatus.State.UNKNOWN, null);
                controller.onWindowFramingChanged();
                check(controller.configured.equals(List.of(WindowFraming.UNDECIDED, framed,
                        WindowFraming.UNDECIDED, WindowFraming.UNFRAMED,
                        WindowFraming.UNDECIDED, WindowFraming.UNFRAMED)),
                        "an audit that decided against frames left the observer waiting: "
                                + controller.configured);

                // A framing that did not reach the observer is sent again once it is ready.
                audit(FrameworkDesktopShellApi.Mode.BASIC);
                controller.watcherConfigures = false;
                controller.onWindowFramingChanged();
                controller.watcherConfigures = true;
                controller.onWindowFramingChanged();
                check(controller.configured.subList(6, controller.configured.size())
                        .equals(List.of(framed, framed)),
                        "a framing that did not reach the observer was taken as sent: "
                                + controller.configured);
                checking();
                controller.mTaskWatcherReady = false;
                controller.onWindowFramingChanged();
                controller.mTaskWatcherReady = true;
                controller.mRunning = false;
                controller.onWindowFramingChanged();
                check(controller.configured.size() == 8, "a stopped or unready controller configured");

                // The theme sizes the title bar and border; a new theme reframes the windows.
                audit(FrameworkDesktopShellApi.Mode.BASIC);
                controller.mRunning = true;
                TITLE_DP = 40;
                BORDER_DP = 6;
                controller.onWindowFramingChanged();
                check(controller.configured.get(controller.configured.size() - 1).equals(
                        WindowFraming.framed(new WindowFrameGeometry(80, 12))),
                        "the theme's title bar and border did not reach the observer: " + controller.configured);
                """);
    }

    @Test public void onlyTheCaptionWaitsForTheAudit() throws Exception {
        verify("""
                Fixture controller = new Fixture();
                checking();
                check(controller.windowFraming().equals(WindowFraming.UNDECIDED),
                        "Desktop framed windows before it knew the caption");
                OPTION = false;
                check(controller.windowFraming().equals(WindowFraming.UNFRAMED),
                        "the option off waited for the audit");
                OPTION = true;
                ADAPTED = true;
                check(controller.windowFraming().equals(WindowFraming.UNFRAMED),
                        "firmware that scales windows waited for the audit");
                ADAPTED = false;
                audit(FrameworkDesktopShellApi.Mode.UNKNOWN);
                check(controller.windowFraming().equals(WindowFraming.UNFRAMED),
                        "an unknown caption was framed");
                // A setup that needs attention still tells which caption Android has.
                DesktopSetupStatus.snapshot = new DesktopSetupStatus.Snapshot(
                        DesktopSetupStatus.State.SETUP_REQUIRED,
                        new DeviceSetupManager.Audit(FrameworkDesktopShellApi.Mode.BASIC));
                check(controller.windowFraming().equals(
                        WindowFraming.framed(new WindowFrameGeometry(72, 16))),
                        "an audited legacy caption was not framed");
                """);
    }

    @Test public void aRunningDesktopFollowsTheSetupAuditAndTheme() throws Exception {
        final String start = RuntimeSourceFixture.methods("DesktopTaskController", "start");
        final String stop = RuntimeSourceFixture.methods("DesktopTaskController", "stop");
        assertTrue("a started Desktop does not follow the setup audit",
                start.contains("DesktopSetupStatus.addListener(mWindowFramingChanged)"));
        assertTrue("a started Desktop does not follow the theme",
                start.contains("AppearanceStore.listen(mWindowFramingChanged)"));
        assertTrue("a stopped Desktop still follows the setup audit",
                stop.contains("DesktopSetupStatus.removeListener(mWindowFramingChanged)"));
        assertTrue("a stopped Desktop still follows the theme",
                stop.contains("AppearanceStore.unlisten(mWindowFramingChanged)"));
    }

    @Test public void aFramingCrossesToTheServiceAsItWasDecided() {
        final WindowFraming framed = WindowFraming.framed(new WindowFrameGeometry(71, 16));
        for (final WindowFraming framing : new WindowFraming[] {
                framed, WindowFraming.UNFRAMED, WindowFraming.UNDECIDED}) {
            assertEquals(framing, WindowFraming.decode(framing.encodedTitle(), framing.encodedBorder()));
        }
        assertEquals(-1, WindowFraming.UNDECIDED.encodedTitle());
        assertEquals(0, WindowFraming.UNFRAMED.encodedTitle());
        assertThrows(IllegalArgumentException.class,
                () -> new WindowFraming(new WindowFrameGeometry(71, 16), false));
        assertThrows(NullPointerException.class, () -> WindowFraming.framed(null));
    }

    private static void verify(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", STUBS
                + "static final class DesktopWindowTransitionController {\n"
                + RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                        "captionMaximizesToFullscreen")
                + "}\n"
                + RuntimeSourceFixture.methods("DesktopTaskController",
                        "onWindowFramingChanged", "configureTaskWatcher", "windowFraming")
                + "public static void verify() {\n" + scenario + "}\n",
                "WindowFraming", "WindowFrameGeometry", "ShellBounds");
    }

    private static final String STUBS = """
            static boolean OPTION = true;
            static boolean ADAPTED;
            static int TITLE_DP = 36;
            static int BORDER_DP = 8;
            static final class ShellWindowFrame {
                int titleHeightDp() { return TITLE_DP; }
                int borderDp() { return BORDER_DP; }
            }
            static final class Appearance {
                ShellWindowFrame windowFrame() { return new ShellWindowFrame(); }
            }
            static final class AppearanceStore {
                static Appearance current(Context context) {
                    check(context != null, "the theme was read without the Desktop's display");
                    return new Appearance();
                }
            }
            static final class DesktopCompatibilityPolicy {
                enum Option { WINDOW_FRAMES }
                boolean enabled(Option option) { return OPTION; }
            }
            static final class DesktopCompatibilitySettings {
                static DesktopCompatibilityPolicy current() { return new DesktopCompatibilityPolicy(); }
            }
            static final class FrameworkWindowGeometry {
                static boolean adapted() { return ADAPTED; }
            }
            static final class FrameworkDesktopShellApi {
                enum Mode { NATIVE, BASIC, UNKNOWN }
                final Mode mode;
                FrameworkDesktopShellApi(Mode mode) { this.mode = mode; }
                Mode mode() { return mode; }
            }
            static final class DeviceSetupManager {
                static final class Audit {
                    final FrameworkDesktopShellApi desktopShell;
                    Audit(FrameworkDesktopShellApi.Mode mode) {
                        desktopShell = new FrameworkDesktopShellApi(mode);
                    }
                }
            }
            static final class DesktopSetupStatus {
                enum State { CHECKING, READY, SETUP_REQUIRED, RESTART_REQUIRED, UNKNOWN }
                record Snapshot(State state, DeviceSetupManager.Audit audit) { }
                static Snapshot snapshot = new Snapshot(State.CHECKING, null);
                static Snapshot current() { return snapshot; }
            }
            static void checking() {
                DesktopSetupStatus.snapshot = new DesktopSetupStatus.Snapshot(
                        DesktopSetupStatus.State.CHECKING, null);
            }
            static void audit(FrameworkDesktopShellApi.Mode mode) {
                DesktopSetupStatus.snapshot = new DesktopSetupStatus.Snapshot(
                        DesktopSetupStatus.State.READY, new DeviceSetupManager.Audit(mode));
            }
            static final class DisplayMetrics { final float density = 2f; }
            static final class Resources {
                DisplayMetrics getDisplayMetrics() { return new DisplayMetrics(); }
            }
            static final class Context { Resources getResources() { return new Resources(); } }
            static final class Rect { }
            static final class NativeWindowBounds {
                Rect getFullscreenBounds() { return new Rect(); }
                Rect getTaskbarMaximizedBounds() { return new Rect(); }
            }
            record DesktopSessionSnapshot(int activeWorkspaceDisplayId, int hostTaskId) { }
            static final class DesktopRuntimeBridge {
                static DesktopSessionSnapshot getSessionSnapshot(int displayId) {
                    return new DesktopSessionSnapshot(0, 7);
                }
            }
            final List<WindowFraming> configured = new ArrayList<>();
            boolean watcherConfigures = true;
            final class TaskWatcher {
                boolean configure(int displayId, Rect display, Rect work, int host, boolean protect,
                        WindowFraming framing) {
                    configured.add(framing);
                    return watcherConfigures;
                }
            }
            final TaskWatcher mTaskWatcher = new TaskWatcher();
            final NativeWindowBounds mNativeWindowBounds = new NativeWindowBounds();
            final Context mWindowContext = new Context();
            final int mDisplayId = 0;
            final int mObserverDisplayId = 0;
            boolean mRunning = true;
            boolean mTaskWatcherReady = true;
            WindowFraming mConfiguredWindowFraming;
            boolean shouldProtectExternalSession() { return false; }
            """;
}
