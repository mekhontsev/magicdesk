package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class HostedWindowPresentationTest {
    @Test public void presentationAndRecoveryShareReservationsButRetainExactHostPlacement() throws Exception {
        RuntimeSourceFixture.verify(DisplayConnectionFixture.source()
                + "static class DisplayTaskRecents { static void hostChanged() {} } static "
                + RuntimeSourceFixture.nestedClass("HostedWindowPresentation", "HostedWindowPresentation")
                .replace("WeakReference<", "java.lang.ref.WeakReference<") + """
            record HostedWindowLayout(long parent) { static final HostedWindowLayout NONE = new HostedWindowLayout(0); }
            static class View {
                interface OnLayoutChangeListener { void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob); }
                interface OnAttachStateChangeListener { void onViewAttachedToWindow(View v); void onViewDetachedFromWindow(View v); }
                int listeners;
                void addOnLayoutChangeListener(OnLayoutChangeListener listener) { listeners++; }
                void removeOnLayoutChangeListener(OnLayoutChangeListener listener) { listeners--; }
                void addOnAttachStateChangeListener(OnAttachStateChangeListener listener) { listeners++; }
                void removeOnAttachStateChangeListener(OnAttachStateChangeListener listener) { listeners--; }
            }
            static class BuiltInWindowRegistry {
                static int outputFor(int display, int task) { return task == 12 && display == 90 ? 7 : display; }
            }
            static class HostedKeyboardShortcuts {
                interface Target {}
                interface Host { boolean acceptsHostedShortcuts(); Target keyboardShortcuts(); }
            }
            static class HostedSurfaceView extends View {
                HostedKeyboardShortcuts.Target keyboardShortcuts() { return null; }
                record Geometry() { }
                boolean isAttachedToWindow() { return true; }
                Geometry geometry() { return new Geometry(); }
            }
            static class Context { }
            static class Activity extends Context {
                final int task;
                int display, geometry, finishes;
                boolean destroyed, finishing, recreating;
                Activity(int task, int display) { this.task = task; this.display = display; this.geometry = task; }
                boolean isDestroyed() { return destroyed; }
                boolean isFinishing() { return finishing; }
                boolean hasWindowFocus() { return true; }
                boolean isChangingConfigurations() { return recreating; }
                void finishAndRemoveTask() { finishing = true; finishes++; }
                Display getDisplay() { return display < 0 ? null : new Display(display); }
                int getTaskId() { return task; }
            }
            static class ContentActivity extends Activity implements HostedWindowPresentation.ContentHost {
                HostedSurfaceView surface = new HostedSurfaceView();
                boolean desktop;
                long toplevel;
                ContentActivity(int task, int display) { super(task, display); }
                public HostedSurfaceView hostedSurface() { return surface; }
                public long hostedWindowId() { return desktop ? toplevel : 1; }
                public boolean wholeDesktopViewer() { return desktop; }
            }
            static class Looper { static Object getMainLooper() { return null; } }
            static class Handler {
                static final List<Runnable> pending = new ArrayList<>();
                Handler(Object looper) { }
                void post(Runnable work) { pending.add(work); }
                static void drain() { while (!pending.isEmpty()) pending.remove(0).run(); }
            }
            static class TaskCommandQueue { static int commands; static void execute(Runnable work) { commands++; work.run(); } }
            static class ShellAccess { static boolean ready; static boolean isReady() { return ready; } }
            static class Intent {
                long window;
                Intent putExtra(String key, Object value) { if (key.equals("window")) window = (Long) value; return this; }
            }
            static class X11Activity {
                static final String SESSION = "session", WINDOW = "window";
                static Intent windowIntent(Context context, X11Sessions.Session session, long window) {
                    return new Intent().putExtra(WINDOW, window);
                }
            }
            static class BuiltInWindowLauncher { interface Callback { void onComplete(Throwable error); } }
            static class SystemBarInsets { static void preserveCaption(Activity activity, Intent intent) { } }
            static class HostedWindowSizing {
                static int calls, instances;
                HostedWindowSizing() { instances++; }
                HostedWindowSizing(HostedWindowLayout offer) { instances++; }
                void apply(Activity activity, ToolApplications.WindowPlacement placement,
                        HostedWindowLayout layout, float scale, Runnable changed) {
                    if (placement != null) calls++;
                }
            }
            record DesktopLaunchPresentation(int geometry) { }
            static class ToolApplications {
                record WindowPlacement(int target, String uniqueId, int presentation) { }
                static int opens, restoredDisplay, restoredGeometry;
                static int siblingSource;
                static long restoredWindow;
                static boolean fail;
                static boolean defer;
                static boolean constrained;
                static BuiltInWindowLauncher.Callback pending;
                static WindowPlacement windowPlacement(int display, int task) throws IOException {
                    return new WindowPlacement(display, "display-" + display, task);
                }
                static DesktopLaunchPresentation replacementPresentation(Activity activity, WindowPlacement placement) {
                    return new DesktopLaunchPresentation(activity.geometry);
                }
                static DesktopLaunchPresentation hostedWindowPresentation(Activity activity, HostedWindowLayout layout, float scale) {
                    return constrained ? new DesktopLaunchPresentation(42) : null;
                }
                static void openSibling(Activity activity, Intent intent, DesktopLaunchPresentation presentation, BuiltInWindowLauncher.Callback done) {
                    opens++; siblingSource = activity.task; done.onComplete(fail ? new IOException("unavailable") : null);
                }
                static void open(Context context, Intent intent, int target, String identity, BuiltInWindowLauncher.Callback done) {
                    open(context, intent, target, identity, -1, done);
                }
                static void open(Context context, Intent intent, int target, String identity,
                        DesktopLaunchPresentation presentation, BuiltInWindowLauncher.Callback done) {
                    open(context, intent, target, identity, presentation.geometry(), done);
                }
                static void open(Context context, Intent intent, int target, String identity, int geometry,
                        BuiltInWindowLauncher.Callback done) {
                    check(identity.equals("display-" + target), "stable display identity");
                    opens++; restoredDisplay = target; restoredGeometry = geometry; restoredWindow = intent.window;
                    if (defer) pending = done;
                    else done.onComplete(fail ? new IOException("unavailable") : null);
                }
            }
            static class X11Sessions {
                enum State { READY, CLOSED }
                record Window(long id) { }
                static class Session implements HostedWindowPresentation.Session {
                    int changes, failures, otherHost = -1;
                    boolean background;
                    public boolean backgroundOutput() { return background; }
                    public void viewerAttached() { background = false; }
                    long parent;
                    int parentTask = -1;
                    State state = State.READY;
                    List<Window> windows = List.of(new Window(1), new Window(2), new Window(3));
                    String id() { return "session"; }
                    public boolean ready() { return state == State.READY; }
                    public boolean containsWindow(long id) { return windows.stream().anyMatch(item -> item.id() == id); }
                    public Intent windowIntent(Context context, long id) { return new Intent().putExtra("window", id); }
                    State state() { return state; }
                    List<Window> windows() { return windows; }
                    public int hostTaskId(long window) { return window == parent ? parentTask : otherHost; }
                    final Map<Integer,Long> tasks=new HashMap<>();
                    public void host(int task,long window,boolean focused){tasks.put(task,window);}
                    public void releaseHost(int task){tasks.remove(task);}
                    public HostedWindowLayout layout(long window) { return new HostedWindowLayout(parent); }
                    public void presentationChanged() { changes++; }
                    public void presentationFailed(Throwable error) { failures++; }
                }
            }
            static ContentActivity viewer(int task, int display) {
                var viewer=new ContentActivity(task,display);
                viewer.desktop=true;
                return viewer;
            }
            static void displayLifetimes() {
                var displays=MagicDeskApplication.context.displays;
                var session=new X11Sessions.Session();
                var owner=new HostedWindowPresentation(new Context(),session);
                var first=viewer(10,4);
                var second=viewer(11,4);
                var moved=viewer(12,5);
                int commands=TaskCommandQueue.commands;
                owner.host(first); owner.host(second); owner.host(moved);
                check(owner.viewerTask(5,0)==12 && owner.viewerTask(0,0)<0,"mixed viewers from different displays");
                check(owner.viewerTask(5,2)<0,"offered the X11 desktop for an individual window");
                moved.display=90; owner.refreshHost(moved);
                check(owner.viewerTask(7,0)==12 && owner.viewerTask(90,0)<0,"viewer was keyed by the private display");
                moved.display=5; owner.refreshHost(moved);
                moved.toplevel=19;
                check(owner.viewerTask(5,19)==12 && owner.viewerTask(5,0)==12 && owner.viewerTask(5,20)<0,
                        "nested desktop must match its own toplevel and the desktop selector");
                moved.desktop=false;
                check(owner.viewerTask(5,0)<0 && owner.viewerTask(5,1)<0,"offered individual application as a desktop");
                moved.desktop=true;
                int reads=displays.reads;
                owner.refreshHost(first); owner.refreshHost(first);
                check(displays.live==1 && displays.reads==reads && TaskCommandQueue.commands==commands,
                        "focus queried placement or installed another listener");
                first.display=-1; owner.refreshHost(first);
                check(!first.finishing,"unknown display treated as phone");
                moved.display=6; owner.refreshHost(moved);
                check(owner.viewerTask(5,0)<0 && owner.viewerTask(6,19)==12,"retained the old display after movement");
                displays.remove(5);
                check(!moved.finishing,"move between live displays was undone");
                displays.getDisplay(4).valid=false;
                first.display=0; owner.refreshHost(first);
                check(first.finishing && !owner.ownsHost(first) && !second.finishing,
                        "configuration before removal adopted an evacuated viewer");
                displays.remove(4);
                second.display=0; owner.refreshHost(second);
                check(first.finishes==1 && second.finishes==1 && first.surface.listeners==0
                        && second.surface.listeners==0 && owner.requestHost()==moved,
                        "disconnect was not local to the lost connection");
                owner.hostRemoved(first,0,false); owner.hostRemoved(second,0,false);
                var previous=displays.listener;
                moved.display=0; owner.refreshHost(moved);
                check(displays.live==0 && !moved.finishing && owner.requestDisplay()==0,
                        "explicit phone move retained an external watch");
                var reopened=viewer(13,6); owner.host(reopened);
                previous.onDisplayRemoved(6);
                check(!reopened.finishing,"stale notification closed a replacement");
                displays.listener.onDisplayAdded(6);
                check(reopened.finishing && !moved.finishing,"reused ID inherited an old viewer");
                owner.hostRemoved(reopened,0,false);
                owner.detachViewer(12);
                owner.detachOutputs();
                check(moved.finishes==1 && owner.hasOutputs(),"duplicate close or premature output release");
                owner.hostRemoved(moved,0,false);
                check(!owner.hasOutputs() && session.failures==0 && displays.live==0,"disconnect leaked resources");
                owner.close();
            }
            static void displayRecreation() {
                var displays=MagicDeskApplication.context.displays;
                var session=new X11Sessions.Session();
                var owner=new HostedWindowPresentation(new Context(),session);
                var original=viewer(14,8);
                owner.host(original); original.recreating=true;
                owner.hostRemoved(original,0,false);
                check(original.surface.listeners==0 && !owner.hasOutputs(),"configuration retained Activity");
                var replacement=viewer(14,8);
                owner.host(replacement);
                owner.hostRemoved(original,0,false);
                check(owner.ownsHost(replacement) && !replacement.finishing,"live reattachment rejected");
                replacement.recreating=true;
                owner.hostRemoved(replacement,0,false);
                displays.remove(8);
                var evacuated=viewer(14,0);
                owner.host(evacuated);
                check(evacuated.finishing && !owner.ownsHost(evacuated),"recreation hid a disconnect");
                owner.hostRemoved(evacuated,0,false);
                var client=new ContentActivity(15,9);
                owner.host(client);
                check(displays.live==0,"individual clients acquired a removal policy");
                client.display=0; owner.refreshHost(client); Handler.drain();
                check(session.changes==1 && !client.finishing,"old placement published after client move");
                owner.hostRemoved(client,1,true); Handler.drain();
                check(ToolApplications.restoredDisplay==0,"client recovery did not follow new placement");
                var late=new ContentActivity(16,3);
                owner.host(late);
                session.background=true;
                owner.detachOutputs(); owner.refreshHost(late); Handler.drain();
                check(session.background && session.changes==1 && !owner.ownsHost(late),
                        "late callback revived a retiring output");
                owner.hostRemoved(late,1,true);
                session.background=false;
                var previous=viewer(19,0);
                owner.host(previous); previous.recreating=true;
                owner.hostRemoved(previous,0,false);
                session.background=true;
                owner.detachOutputs();
                var obsolete=viewer(19,0);
                owner.host(obsolete);
                check(obsolete.finishing && session.background,"relaunch interrupted offscreen handoff");
                owner.hostRemoved(obsolete,0,false);
                var finalViewer=viewer(17,11);
                owner.host(finalViewer);
                owner.close();
                check(displays.live==0 && finalViewer.surface.listeners==0,"session retained a display watch");
            }
            public static void verify() {
                var session = new X11Sessions.Session();
                var presentation = new HostedWindowPresentation(new Context(), session);
                check(!presentation.present(1), "no host or placement yet");
                var host = new Activity(11, 7);
                presentation.host(host); Handler.drain();
                check(session.changes == 1, "placement availability wakes presentation");
                presentation.beginLaunch();
                check(!presentation.present(1), "a temporary host must not start the main window on its own");
                presentation.endLaunch();
                check(presentation.present(1), "live host, no focus prerequisite or shell");
                check(!presentation.present(1) && ToolApplications.opens == 1, "duplicate catalog delivery");
                presentation.claim(2);
                check(!presentation.present(2), "launch host already owns window");
                host.destroyed = true;
                check(!presentation.present(3), "no implicit elevation for background launch");
                ShellAccess.ready = true;
                check(presentation.present(3), "verified destination survives destroyed host");
                check(!presentation.present(1), "catalog alone cannot duplicate an existing host");

                var other = new Activity(22, 9);
                presentation.host(other); Handler.drain();
                int before = ToolApplications.opens;
                host.geometry = 99;
                presentation.hostRemoved(host, 1, true);
                host.geometry = 100;
                presentation.hostRemoved(host, 1, true);
                check(ToolApplications.opens == before, "recovery waits for teardown, not a timer");
                Handler.drain();
                check(ToolApplications.opens == before + 1 && ToolApplications.restoredDisplay == 7
                        && ToolApplications.restoredGeometry == 99 && ToolApplications.restoredWindow == 1,
                        "recovery captures final geometry before teardown, not old placement or last focused sibling");
                check(!presentation.present(1), "recovery keeps catalog reservation");

                presentation.host(other); Handler.drain();
                before = ToolApplications.opens;
                presentation.hostRemoved(other, 2, true);
                session.windows = List.of(new X11Sessions.Window(1));
                presentation.retain(Set.of(1L)); Handler.drain();
                check(ToolApplications.opens == before, "client destruction cancels recovery");
                session.windows = List.of(new X11Sessions.Window(1), new X11Sessions.Window(2));

                presentation.host(other); Handler.drain();
                session.otherHost = 33;
                presentation.hostRemoved(other, 2, true); Handler.drain();
                check(ToolApplications.opens == before, "another live host prevents duplication");
                session.otherHost = -1;

                presentation.host(other); Handler.drain();
                presentation.hostRemoved(other, 0, false); Handler.drain();
                check(ToolApplications.opens == before, "whole desktop viewer is not restored");
                presentation.host(other); Handler.drain();
                presentation.hostRemoved(other, 2, false); Handler.drain();
                check(ToolApplications.opens == before, "recreation does not restore a second host");

                presentation.host(other); Handler.drain();
                ToolApplications.fail = true;
                presentation.hostRemoved(other, 2, true); Handler.drain();
                check(ToolApplications.opens == before + 1 && session.failures == 1, "restore error reported");
                check(!presentation.present(2), "failed recovery cannot cause a launch loop");
                ToolApplications.fail = false;

                presentation.host(other); Handler.drain();
                ShellAccess.ready = false;
                presentation.hostRemoved(other, 2, true); Handler.drain();
                check(ToolApplications.opens == before + 1 && session.failures == 2, "no implicit shell startup");
                ShellAccess.ready = true;

                presentation.host(other); Handler.drain();
                presentation.hostRemoved(other, 2, true);
                session.state = X11Sessions.State.CLOSED; Handler.drain();
                check(ToolApplications.opens == before + 1, "session stop suppresses pending recovery");
                session.state = X11Sessions.State.READY;
                presentation.host(other); Handler.drain();
                presentation.hostRemoved(other, 2, true);
                presentation.close(); Handler.drain();
                check(ToolApplications.opens == before + 1 && !presentation.present(5), "Exit cancels all pending presentations");

                var retained = new X11Sessions.Session();
                var retainedPresentation = new HostedWindowPresentation(new Context(), retained);
                retainedPresentation.host(other); Handler.drain();
                ToolApplications.defer = true;
                retainedPresentation.hostRemoved(other, 2, true); Handler.drain();
                var late = ToolApplications.pending;
                check(late != null, "replacement launch is in flight");
                retained.windows = List.of(new X11Sessions.Window(1));
                retainedPresentation.retain(Set.of(1L));
                retained.windows = List.of(new X11Sessions.Window(1), new X11Sessions.Window(2));
                retainedPresentation.host(other); Handler.drain();
                retainedPresentation.hostRemoved(other, 2, true); Handler.drain();
                var newer = ToolApplications.pending;
                late.onComplete(new IOException("task vanished during launch"));
                check(retained.failures == 0 && retained.state() == X11Sessions.State.READY,
                        "closed client cancels replacement failure despite ID reuse");
                check(newer != late, "client ID reuse did not launch a new replacement");
                newer.onComplete(null);

                retainedPresentation.host(other); Handler.drain();
                retainedPresentation.hostRemoved(other, 1, true); Handler.drain();
                ToolApplications.pending.onComplete(new IOException("real launch failure"));
                check(retained.failures == 1, "a surviving client still reports a real launch failure");

                retainedPresentation.host(other); Handler.drain();
                retainedPresentation.hostRemoved(other, 1, true); Handler.drain();
                retainedPresentation.close();
                ToolApplications.pending.onComplete(new IOException("session closed during launch"));
                check(retained.failures == 1, "session closure cancels in-flight presentation errors");

                var family = new X11Sessions.Session(); family.parent = 1; family.parentTask = 31;
                var familyPresentation = new HostedWindowPresentation(new Context(), family);
                var parent = new Activity(31, 7);
                var sibling = new Activity(32, 9);
                familyPresentation.host(parent); Handler.drain();
                familyPresentation.host(sibling); Handler.drain();
                check(familyPresentation.present(2) && ToolApplications.siblingSource == 31,
                        "child followed last-focused sibling instead of its actual parent");

                var content = new ContentActivity(44, 7);
                ToolApplications.constrained = true;
                check(familyPresentation.present(1), "bounded client reserves initial sizing");
                familyPresentation.host(content); Handler.drain();
                familyPresentation.host(content); Handler.drain();
                check(HostedWindowSizing.calls == 2 && HostedWindowSizing.instances == 1,
                        "host callbacks reuse one client sizing state");
                family.parentTask = 44;
                check(!familyPresentation.present(1) && HostedWindowSizing.calls == 3,
                        "new client metadata updates the existing host without reopening it");
                check(content.surface.listeners == 2, "one observer per surface");
                check(familyPresentation.liveWindowCount() == 1, "manager or dead peer counted as a window");
                var observations = familyPresentation.observations();
                check(observations.size() == 1 && observations.get(0).windowId() == 1
                        && observations.get(0).attached(), "only live graphical content hosts are exposed");
                try { familyPresentation.detachViewer(44); throw new AssertionError("individual client detached"); }
                catch (IllegalArgumentException expected) { }
                content.desktop = true;
                familyPresentation.detachViewer(44);
                check(content.finishing && familyPresentation.observations().isEmpty()
                        && familyPresentation.liveWindowCount() == 0, "viewer removal is immediately observable");
                familyPresentation.hostRemoved(content, 0, false);
                check(content.surface.listeners == 0, "surface observation released");
                content = new ContentActivity(44, 7);
                familyPresentation.host(content); Handler.drain();
                check(HostedWindowSizing.instances == 1, "Activity recreation must retain client sizing state");
                familyPresentation.hostRemoved(content, 1, false);
                var retainedViewer = new ContentActivity(45, 7);
                familyPresentation.host(retainedViewer); Handler.drain();
                familyPresentation.close();
                check(retainedViewer.surface.listeners == 0, "session close removes observers");
                var background = new X11Sessions.Session();
                var headless = new HostedWindowPresentation(new Context(), background);
                var viewer = new ContentActivity(60, 0);
                headless.host(viewer); Handler.drain();
                background.background = true;
                headless.detachOutputs();
                check(viewer.finishing && headless.hasOutputs(), "offscreen waits for actual output teardown");
                check(!headless.present(1), "no replacement Activity during offscreen handoff");
                headless.host(viewer);
                check(background.background, "late focus of finishing viewer cannot cancel handoff");
                headless.hostRemoved(viewer, 1, false);
                check(!headless.hasOutputs() && background.changes > 1, "teardown wakes offscreen owner");
                viewer = new ContentActivity(61, 4);
                headless.host(viewer); Handler.drain();
                check(!background.background, "new viewer hands ownership back to Android");

                var protocol = new X11Sessions.Session();
                var replacing = new HostedWindowPresentation(new Context(), protocol);
                var retired = new ContentActivity(67, 7);
                var successor = new ContentActivity(67, 7);
                replacing.host(retired);
                replacing.updateClient(retired,1,true);
                replacing.host(successor);
                replacing.updateClient(successor,2,true);
                replacing.refreshHost(retired);
                replacing.updateClient(retired,3,true);
                replacing.hostRemoved(retired, 1, true);
                Handler.drain();
                check(retired.surface.listeners == 0 && successor.surface.listeners == 2
                        && replacing.observations().size() == 1 && protocol.tasks.equals(Map.of(67,2L))
                        && !replacing.ownsHost(retired) && replacing.ownsHost(successor)
                        && protocol.failures==0, "late teardown removed replacement host");
                replacing.close();
                check(protocol.tasks.isEmpty() && successor.surface.listeners==0, "close retained host registration");
                displayLifetimes();
                displayRecreation();
            }
            """);
    }
}
