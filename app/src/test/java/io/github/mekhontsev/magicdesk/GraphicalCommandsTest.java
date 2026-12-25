package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Test;

public final class GraphicalCommandsTest {
    @Test public void offscreenAdmissionReleasesExactlyWhatItAcquired() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                interface Function<T,R> extends java.util.function.Function<T,R> { }
                static class Looper { static Looper getMainLooper() { return null; } }
                static class Handler { Handler(Looper unused) { } }
                static class ShellAccess { static String usefulMessage(Throwable t) { return t.getMessage(); } }
                static String fail;
                static boolean failRelease;
                static int inputs, images, releasedInputs, releasedImages;
                static void stage(String step) { if (step.equals(fail)) throw new IllegalStateException(step); }
                static class HostedImageOutput {
                    HostedImageOutput(int w, int h, Handler handler, Runnable changed) { stage("image"); images++; }
                    static void validateSize(int w, int h) { }
                    Object surface() { return this; }
                    int width() { return 40; } int height() { return 30; } boolean ready() { return true; }
                    void close() { releasedImages++; }
                }
                static class HostedSurfaceOutput {
                    enum Button { PRIMARY }
                    HostedSurfaceOutput() { stage("open"); inputs++; }
                    void setSurface(Object s, int w, int h) { stage("attach"); }
                    int focus, motion, presses, releases;
                    float x, y;
                    void focus() { focus++; } void pointer(float x, float y) { motion++; }
                    void button(float x, float y, Button b, boolean down) {
                        this.x = x; this.y = y;
                        if (down) presses++; else releases++;
                    }
                    void key(int key, int scan, boolean down) { }
                    void scroll(float x, float y, float h, float v) { }
                    void close() {
                        releasedInputs++;
                        if (failRelease) throw new IllegalStateException("release");
                    }
                }
                public static void verify() {
                    for (String fault : List.of("image", "open", "attach", "success")) {
                        fail = fault;
                        failRelease = fault.equals("attach");
                        inputs = images = releasedInputs = releasedImages = 0;
                        var size = new HostedOffscreen.Size(40, 30);
                        var manager = new HostedOffscreen(target -> {
                            check(target.window() == 17 && target.size().equals(size), "open lost fitted window geometry");
                            return new HostedSurfaceOutput();
                        }, () -> {});
                        manager.configure(new HostedOffscreen.Size(800, 600));
                        manager.reconcile(true, List.of(new HostedOffscreen.Target(17, size)));
                        boolean success = fault.equals("success");
                        check(manager.outputs().size() == (success ? 1 : 0), fault + ": partial output published");
                        check(manager.error().equals(success ? "" : fault), fault + ": wrong failure");
                        if (success) check(inputs == 1 && images == 1 && releasedInputs + releasedImages == 0,
                                "released live output");
                        if (success) {
                            var output = manager.require(17L);
                            try { output.click(null, null, HostedSurfaceOutput.Button.PRIMARY); throw new AssertionError(); }
                            catch (IllegalArgumentException expected) { }
                            output.click(10, 15, HostedSurfaceOutput.Button.PRIMARY);
                            output.click(null, null, HostedSurfaceOutput.Button.PRIMARY);
                            var i = output.input;
                            check(i.focus == 2 && i.motion == 0 && i.presses == 2 && i.releases == 2,
                                    "one focus and two positioned edges per click");
                            check(i.x == .25f && i.y == .5f, "reuse the last normalized position");
                        }
                        manager.close(); manager.close();
                        check(inputs == releasedInputs && images == releasedImages, fault + ": unbalanced release");
                    }
                    var manager = new HostedOffscreen(w -> new HostedSurfaceOutput(), () -> {});
                    var size = new HostedOffscreen.Size(40, 30);
                    manager.configure(size);
                    manager.reconcile(true, List.of(new HostedOffscreen.Target(1,size), new HostedOffscreen.Target(2,size)));
                    failRelease = true;
                    try { manager.close(); throw new AssertionError("cleanup failure hidden"); }
                    catch (IllegalStateException expected) { check(expected.getSuppressed().length == 1, "lost second failure"); }
                    manager.close();
                    check(inputs == releasedInputs && images == releasedImages && manager.outputs().isEmpty(),
                            "one failing output stranded its sibling");
                }
                """ + "static " + RuntimeSourceFixture.nestedClass("HostedOffscreen", "HostedOffscreen"),
                "ResourceCleanup");
    }

    @Test public void offscreenFrameRecoveryNotifiesOutsideTheImageLock() throws Exception {
        String source = Path.of("../hosted-runtime/src/main/java/io/github/mekhontsev/magicdesk/hosted/HostedImageOutput.java")
                .toAbsolutePath().toString();
        RuntimeSourceFixture.verify("""
                static class Image { boolean closed; void close() { closed = true; } }
                static class ImageReader {
                    boolean fail;
                    Image acquireLatestImage() {
                        if (fail) throw new IllegalStateException("no frame");
                        return new Image();
                    }
                }
                static class SystemClock { static long uptimeMillis() { return 1; } }
                boolean closed; Image latest; long sequence, received; String failure = "";
                java.util.concurrent.CountDownLatch pending;
                int changes;
                Runnable readiness = () -> {
                    check(!Thread.holdsLock(this), "output monitor held during notification");
                    changes++;
                };
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    ImageReader reader = new ImageReader();
                    f.receive(reader);
                    Image first = f.latest;
                    check(!f.awaitFrame(1, 1), "unchanged revision should time out");
                    var latch = f.pending;
                    f.receive(reader);
                    check(latch.getCount() == 0 && f.awaitFrame(1, 1), "missed frame notification");
                    check(first.closed && f.changes == 1, "steady frames leaked or repeatedly notified");
                    reader.fail = true;
                    f.receive(reader); f.receive(reader);
                    check(!f.ready() && f.changes == 2, "failure did not publish once");
                    reader.fail = false;
                    f.receive(reader);
                    check(f.ready() && f.changes == 3 && f.sequence == 3, "valid frames did not restore readiness");
                }
                """ + RuntimeSourceFixture.methods(source, "receive", "ready", "signal", "awaitFrame"));
    }

    @Test public void launcherScaleUsesEveryExecutorAndPreservesRecentTermuxIdentity() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Activity { }
                enum DesktopExecBackend { APP, SHELL, TERMUX }
                static class DesktopApplicationShortcut {
                    DesktopExecBackend execBackend; Object graphics; boolean exec = true;
                    boolean hasExecLaunch() { return exec; }
                }
                static class IntegrationPackage {
                    static final IntegrationPackage TERMUX = new IntegrationPackage();
                    String selected() { return "com.current.termux"; }
                }
                static class CommandExecution {
                    static boolean shellReady = true;
                    String scope;
                    CommandExecution(Activity activity, DesktopExecBackend backend) {
                        if (backend == DesktopExecBackend.SHELL && !shellReady) throw new IllegalStateException("unavailable");
                        if (backend == DesktopExecBackend.TERMUX) throw new AssertionError("Termux identity recaptured");
                        scope = backend == DesktopExecBackend.APP ? "app:10123" : "shell:2000";
                    }
                }
                public static void verify() {
                    var app = new DesktopApplicationShortcut(); app.graphics = new Object();
                    for (var backend : DesktopExecBackend.values()) {
                        app.execBackend = backend;
                        check(supports(app, "/launcher.desktop"), "executor excluded from scale");
                    }
                    app.graphics = null; check(!supports(app, "/launcher.desktop"), "nongraphical launcher scaled");
                    app.graphics = new Object(); app.exec = false;
                    check(!supports(app, "/launcher.desktop"), "Android launcher treated as Linux");
                    app.exec = true; check(!supports(app, "") && !supports(null, "/launcher.desktop"), "missing identity accepted");
                    var activity = new Activity();
                    check(executorScope(activity, DesktopExecBackend.TERMUX, "com.previous.termux").equals("com.previous.termux"), "recent rebound");
                    check(executorScope(activity, DesktopExecBackend.TERMUX, null).equals("com.current.termux"), "selected Termux lost");
                    check(executorScope(activity, DesktopExecBackend.SHELL, null).equals("shell:2000"), "Shell scope differs from launch");
                    CommandExecution.shellReady = false;
                    check(executorScope(activity, DesktopExecBackend.APP, null).equals("app:10123"), "User requires Shell");
                    try { executorScope(activity, DesktopExecBackend.SHELL, null); throw new AssertionError("identity guessed"); }
                    catch (IllegalStateException expected) { }
                }
                """ + RuntimeSourceFixture.methods("GraphicalScaleDialog", "supports", "executorScope"));
        for (String name : new String[]{"StartMenuContent", "DesktopContextMenuController"}) {
            assertTrue(name, source(name).contains("GraphicalScaleDialog.supports("));
            assertTrue(name, source(name).contains("GraphicalScaleDialog.show("));
        }
        String bind = RuntimeSourceFixture.methods("StartMenuContent", "bindContextMenu");
        assertTrue(bind.contains("mHost.fileActions(menu, application.desktopFile)"));
        assertFalse(bind.contains("mHost.fileContext("));
    }

    @Test public void offscreenUsesExistingInputAndCaptureGrantsAndExplicitTargets() throws Exception {
        for (String operation : new String[]{"capture_screenshot", "sample_pixels", "send_key", "move_pointer",
                "click_pointer", "input.key_chord", "input.gesture"}) {
            var schema = AutomationCommandCatalog.describe(operation).getJSONObject("inputSchema");
            assertTrue(operation, schema.getJSONObject("properties").has("graphicsSessionId"));
            assertTrue(operation, schema.getJSONObject("properties").has("windowId"));
        }
        AutomationCommandCatalog.check("input.key_chord", new JSONObject().put("graphicsSessionId", "test")
                .put("keys", new org.json.JSONArray().put("ENTER")));
        assertTrue(new McpAccessPolicy(Set.of("control")).allows("graphics.set_offscreen"));
        assertFalse(new McpAccessPolicy(Set.of()).allows("graphics.close_session"));
        assertTrue(new McpAccessPolicy(Set.of("input_tests")).allows("input.key_chord"));
        assertTrue(new McpAccessPolicy(Set.of("content")).allows("capture_screenshot"));
        String output = source("AutomationGraphicsOutput");
        assertFalse(output.contains("requireService"));
        assertFalse(output.contains("FrameworkUiAutomationApi"));
        assertTrue(output.contains("AutomationInputSequence.keyChord"));
        assertTrue(source("AutomationInputSequence").contains("KeyChord.dispatch"));
        assertTrue(source("ShellDisplayKeyboard").contains("KeyChord.dispatch"));
        String host = Files.readString(Path.of("../hosted-runtime/src/main/java/io/github/mekhontsev/magicdesk/hosted/HostedImageOutput.java"));
        assertFalse(host.contains("VirtualDisplay"));
        assertFalse(host.contains("Thread.sleep"));
    }
    @Test public void authorizationSeparatesObservationExecutionAndPlacement() {
        var observation = new McpAccessPolicy(Set.of());
        assertTrue(observation.allows("graphics.list"));
        assertFalse(observation.allows("graphics.start"));
        var control = new McpAccessPolicy(Set.of("control"));
        assertTrue(control.allows("graphics.open_window"));
        assertTrue(control.allows("graphics.set_scale"));
        assertFalse(observation.allows("graphics.set_scale"));
        assertFalse(control.allows("graphics.execute"));
        var execution = new McpAccessPolicy(Set.of("shell"));
        assertTrue(execution.allows("graphics.start"));
        assertTrue(execution.allows("graphics.stop"));
        assertFalse(execution.allows("graphics.open_window"));
    }

    @Test public void schemasRequireExplicitProtocolAndExecutorButNotDesktop() throws Exception {
        var tools = AutomationCommandCatalog.create();
        JSONObject start = null, open = null;
        for (int i = 0; i < tools.length(); i++) {
            var tool = tools.getJSONObject(i);
            if (tool.getString("name").equals("graphics.start")) start = tool.getJSONObject("inputSchema");
            if (tool.getString("name").equals("graphics.open_window")) open = tool.getJSONObject("inputSchema");
        }
        assertNotNull(start); assertNotNull(open);
        assertEquals(Set.of("protocol", "backend", "name"), strings(start.getJSONArray("required")));
        assertEquals(Set.of("sessionId", "windowId"), strings(open.getJSONArray("required")));
        assertFalse(start.getJSONObject("properties").has("displayId"));
        assertTrue(open.getJSONObject("properties").has("displayId"));
        assertEquals("boolean", start.getJSONObject("properties").getJSONObject("wholeDesktop").getString("type"));
        AutomationCommandCatalog.check("graphics.start", new JSONObject()
                .put("protocol", "wayland").put("backend", "termux").put("name", "Test"));
        try {
            AutomationCommandCatalog.check("graphics.start", new JSONObject().put("protocol", "wayland").put("name", "Test"));
            fail("Missing explicit executor accepted");
        } catch (IllegalArgumentException expected) { }
    }

    @Test public void managerKeepsDisplayedCloseActionAndLogicalSessionOwner() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class GraphicalSessions {
                    static class Session {
                        final String id; boolean closing; int releases, requests, cancels;
                        Session(String id) { this.id=id; }
                        String id(){return id;} String name(){return id;}
                        Session shutdown(){return this;} boolean requested(){return closing;}
                        void cancelClose(){cancels++;closing=false;} void requestClose(){requests++;closing=true;}
                        void close(){throw new AssertionError();} void unwatch(Object ignored){releases++;}
                    }
                }
                static class R {static class string {static final int graphics_stop_session=1,
                    graphics_cancel_close=2,graphics_close_normally=3,task_manager_force_stop=4,graphics_force_stop_session=5;}}
                static class UiDialogs {
                    interface Click {void click(Object dialog,int which);}
                    static Click positive; static int label;
                    static UiDialogs builder(Object context){return new UiDialogs();}
                    UiDialogs setTitle(int id){return this;} UiDialogs setMessage(Object text){return this;}
                    UiDialogs setPositiveButton(int id,Click c){label=id;positive=c;return this;}
                    UiDialogs setNegativeButton(int id,Click c){return this;} UiDialogs setNeutralButton(int id,Click c){return this;}
                    void show(){}
                }
                GraphicalSessions.Session session; int refreshes;
                void onChanged(){refreshes++;} void scheduleRefresh(){refreshes++;}
                void showError(Throwable error){throw new AssertionError(error);}
                public static void verify() {
                    Fixture f=new Fixture();
                    var first=new GraphicalSessions.Session("session-1");
                    f.select(first); f.select(new GraphicalSessions.Session("session-1"));
                    check(f.session==first && first.releases==0,"reselecting the same session detached its manager");
                    f.stop();check(UiDialogs.label==R.string.graphics_close_normally,"expected close");
                    first.closing=true; UiDialogs.positive.click(null,0);
                    check(first.requests==1 && first.cancels==0,"Close cancelled another client's request");
                    f.stop();check(UiDialogs.label==R.string.graphics_cancel_close,"expected cancel");
                    first.closing=false;
                    var other=new GraphicalSessions.Session("session-2");f.select(other);
                    UiDialogs.positive.click(null,0);
                    check(first.cancels==1 && first.requests==1 && first.releases==1 && other.requests==0,
                          "Cancel issued a new close or acted on the wrong session");
                }
                """ + RuntimeSourceFixture.methods("GraphicalSessionsActivity", "select", "stop"));
    }

    @Test public void managerAndBothProtocolsUseSharedPlacementAndExecution() throws Exception {
        String manager = source("GraphicalSessionsActivity");
        assertTrue(manager.contains("GraphicalSessions.start("));
        for (String caller : List.of("GraphicalSessionsActivity", "TaskManagerActions",
                "LinuxConnectionActivity", "AutomationGraphics"))
            assertTrue(caller, source(caller).contains("GraphicalSessions.openWindow("));
        var launch = RuntimeSourceFixture.methods("GraphicalSessions", "openWindow");
        assertTrue(launch.contains("ToolApplications.openSibling("));
        assertTrue(launch.contains("ToolApplications.open("));
        String selection = RuntimeSourceFixture.methods("GraphicalSessionsActivity", "select");
        assertFalse(selection.contains("session.watch("));
        assertFalse(selection.contains("openWindow("));
        for (String name : new String[]{"X11Sessions", "WaylandSessions"})
            assertTrue(source(name).contains("new HostedWindowPresentation(context, this)"));
        assertTrue(source("WaylandActivity").contains("new HostedSurfaceView(this)"));
        assertTrue(source("WaylandExecution").contains("HostedServerProcess.start("));
        assertTrue(source("X11Execution").contains("HostedServerProcess.start("));
        for (String forbidden : new String[]{"startDesktop", "setHome", "Shizuku", "Thread.sleep"})
            assertFalse(forbidden, source("WaylandSessions").contains(forbidden));
    }

    private static String source(String name) throws Exception {
        return Files.readString(Path.of(RuntimeSourceFixture.MAIN + name + ".java"));
    }

    @Test public void scaleSchemaAndManagerAreSharedAndNeedNoDesktopOrShell() throws Exception {
        var tool = AutomationCommandCatalog.describe("graphics.set_scale");
        var schema = tool.getJSONObject("inputSchema");
        assertEquals(Set.of("sessionId", "scalePercent"), strings(schema.getJSONArray("required")));
        var percent = schema.getJSONObject("properties").getJSONObject("scalePercent");
        assertEquals(50, percent.getInt("minimum"));
        assertEquals(200, percent.getInt("maximum"));
        AutomationCommandCatalog.check("graphics.set_scale", new JSONObject().put("sessionId", "test").put("scalePercent", 150));
        assertThrows(IllegalArgumentException.class, () -> AutomationCommandCatalog.check("graphics.set_scale",
                new JSONObject().put("sessionId", "test")));
        assertTrue(source("GraphicalSessionsActivity").contains("GraphicalScaleDialog.show(this, session)"));
        assertFalse(source("StartMenuContent").contains("graphics.protocol() == GraphicalProtocol.X11"));
        for (String name : new String[]{"X11Sessions", "WaylandSessions"})
            assertTrue(source(name).contains("GraphicalPresentationPreferences.load(context, presentationKey)"));
    }

    private static Set<String> strings(org.json.JSONArray values) throws Exception {
        Set<String> result = new java.util.HashSet<>();
        for (int i = 0; i < values.length(); i++) result.add(values.getString(i));
        return result;
    }
}
