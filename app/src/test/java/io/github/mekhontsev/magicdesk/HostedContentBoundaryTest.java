package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.Assert.*;

public final class HostedContentBoundaryTest {
    @Test public void readySurfaceRestoresOnlyOwnedFocus() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                RuntimeSourceFixture.methods("HostedSurfaceView", "attachSurface") + """
            static class SurfaceHolder { Object getSurface() { return this; } }
            static class Output {
                final List<String> calls = new ArrayList<>();
                void setSurface(Object surface, int width, int height) { calls.add("surface"); }
                void focus() { calls.add("focus"); }
            }
            interface SurfaceBinding { void changed(Object surface, int width, int height); }
            Output output = new Output();
            SurfaceBinding surfaceBinding = output::setSurface;
            Runnable focusBoundary;
            boolean inputAllowed = true, keyboardAllowed = true;
            boolean windowFocus, viewFocus;
            int captureUpdates;
            void updatePointerCapture() { captureUpdates++; }
            boolean hasWindowFocus() { return windowFocus; }
            boolean isFocused() { return viewFocus; }
            public static void verify() {
                var fixture = new Fixture();
                fixture.attachSurface(new SurfaceHolder(), 640, 480);
                check(fixture.output.calls.equals(List.of("surface")), "background output must not acquire focus");
                check(fixture.captureUpdates == 1, "surface attachment must refresh pointer capture");
                fixture.windowFocus = true;
                fixture.viewFocus = true;
                fixture.output.calls.clear();
                fixture.attachSurface(new SurfaceHolder(), 640, 480);
                check(fixture.output.calls.equals(List.of("surface", "focus")), "focus must follow surface visibility");
                fixture.focusBoundary = () -> fixture.output.calls.add("family");
                fixture.output.calls.clear();
                fixture.attachSurface(new SurfaceHolder(), 640, 480);
                check(fixture.output.calls.equals(List.of("surface", "family")), "split roots delegate to the family focus owner");
                fixture.focusBoundary = null;
                fixture.inputAllowed = false;
                fixture.output.calls.clear();
                fixture.attachSurface(new SurfaceHolder(), 640, 480);
                check(fixture.output.calls.equals(List.of("surface")), "unadmitted surface acquired focus");
                fixture.inputAllowed = true;
                fixture.keyboardAllowed = false;
                fixture.output.calls.clear();
                fixture.attachSurface(new SurfaceHolder(), 640, 480);
                check(fixture.output.calls.equals(List.of("surface")), "pointer admission is not keyboard ownership");
                fixture.keyboardAllowed = true;
                fixture.viewFocus = false;
                fixture.output.calls.clear();
                fixture.attachSurface(new SurfaceHolder(), 640, 480);
                check(fixture.output.calls.equals(List.of("surface")), "another view owns focus");
                fixture.output = null;
                fixture.attachSurface(new SurfaceHolder(), 640, 480);
            }
            """);
    }

    private static String source(String name) throws Exception {
        return Files.readString(Path.of(RuntimeSourceFixture.MAIN + name + ".java"));
    }

    @Test public void failedProtocolTeardownStillReleasesGrantsAndPointerOwnership() throws Exception {
        String owner = "HostedContentExchange";
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            interface HostedContentBackend { interface DragOffer { void finish(boolean accepted); } }
            static class AndroidContentPayload {
                enum Origin { DRAG }
                static AndroidContentPayload fromClipData(Object clip, Origin origin) {
                    if (clip instanceof String) throw new IllegalArgumentException("invalid clip");
                    return new AndroidContentPayload();
                }
                boolean truncated;
                boolean isEmpty() { return false; }
            }
            static class View {}
            record DragEvent(Object clip) {
                static final int ACTION_DRAG_STARTED=1, ACTION_DRAG_ENTERED=2, ACTION_DRAG_LOCATION=3,
                        ACTION_DRAG_EXITED=4, ACTION_DROP=5, ACTION_DRAG_ENDED=6;
                int getAction() { return ACTION_DROP; }
                Object getClipData() { return clip; }
                boolean getResult() { return true; }
            }
            static class Surface {
                int releases;
                void endContentDrag() { releases++; }
            }
            static class Scheduler {
                boolean accepts = true;
                boolean postDelayed(Runnable deadline, long timeout) { return accepts; }
                void removeCallbacks(Runnable deadline) {}
            }
            static class Permission {
                int releases;
                void release() { releases++; }
            }
            interface Target {
                void close();
                default void leave() {}
                default void drop() { throw new IllegalStateException("disconnected"); }
            }
            static class Incoming {
                Incoming() {}
                Incoming(DragEvent event) {}
                boolean entered, finished, dropped; Permission permissions; Outgoing local;
                final CompletableFuture<AndroidContentPayload> available = new CompletableFuture<>();
                Runnable deadline; Target target;
            }
            final Surface surface = new Surface();
            static final Scheduler MAIN = new Scheduler();
            static final long DROP_DEADLINE_MILLIS = 30000;
            boolean closed;
            static class Activity {
                final Permission grant = new Permission();
                Permission requestDragAndDropPermissions(DragEvent event) { return grant; }
            }
            final Activity activity = new Activity();
            void enter(Incoming value) { value.entered = true; }
            void point(Incoming value, DragEvent event) {}
            Incoming incoming; Outgoing outgoing; static Outgoing activeDrag;
            int reports;
            void report(Exception error) { reports++; }
            """ + RuntimeSourceFixture.nestedClass(owner, "Outgoing").replace(owner, "Fixture")
                + RuntimeSourceFixture.methods(owner, "onDrag", "handleDrag", "finishIncoming", "cleanup") + """
            public static void verify() {
                var host = new Fixture();
                var grant = new Permission();
                var drop = new Incoming();
                drop.permissions = grant;
                drop.dropped = true;
                var acknowledgments = new ArrayList<Boolean>();
                drop.local = host.outgoing = activeDrag = new Outgoing(host, ok -> {
                    acknowledgments.add(ok);
                    throw new IllegalStateException("offer disconnected");
                }, new AndroidContentPayload());
                host.incoming = drop;
                drop.target = () -> {
                    host.finishIncoming(drop, false);
                    throw new IllegalStateException("target disconnected");
                };
                host.finishIncoming(drop, false);
                host.finishIncoming(drop, true);
                check(grant.releases==1, "protocol failure retained Android grant");
                check(acknowledgments.equals(List.of(false)), "completion lost or repeated");
                check(host.surface.releases==1 && host.incoming==null && host.outgoing==null && activeDrag==null,
                        "retained pointer or drag owner");
                check(drop.available.isCompletedExceptionally(), "waiting read not cancelled");
                check(host.reports==2, "each protocol failure should be reported");
                for (int i=0; i<3; i++) {
                    var target = new Fixture();
                    var external = target.incoming = new Incoming();
                    int[] closes = {0};
                    external.target = () -> closes[0]++;
                    MAIN.accepts = i != 2;
                    check(!target.onDrag(null, new DragEvent(i==0 ? "bad" : new Object())), "failed DROP accepted");
                    check(target.activity.grant.releases==1 && closes[0]==1 && target.incoming==null,
                            "failed DROP retained ownership: " + i);
                    check(target.reports==(i==2 ? 0 : 1), "unexpected DROP failure report");
                }
            }
            """, "ResourceCleanup");
    }

    @Test public void repeatedDropCoordinatesDoNotRestartNegotiation() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                RuntimeSourceFixture.methods("HostedContentExchange", "enter", "point") + """
            static class android {
                static class graphics {
                    static class PointF {
                        final float x, y;
                        PointF(float x, float y) { this.x=x; this.y=y; }
                    }
                }
            }
            record DragEvent(float x, float y) {
                float getX() { return x; }
                float getY() { return y; }
            }
            static class Target {
                int entries, moves;
                float x, y;
                void enter() { entries++; }
                void move(float x, float y) { moves++; this.x=x; this.y=y; }
            }
            static class Incoming {
                final Target target = new Target();
                boolean entered;
                float lastX = Float.NaN, lastY = Float.NaN;
            }
            static class Surface {
                android.graphics.PointF contentPoint(float x, float y) {
                    return new android.graphics.PointF(x / 100, y / 100);
                }
            }
            final Surface surface = new Surface();
            final Incoming incoming = new Incoming();
            public static void verify() {
                var fixture = new Fixture();
                var value = fixture.incoming;
                fixture.enter(value);
                fixture.point(value, new DragEvent(20, 30));
                fixture.point(value, new DragEvent(20, 30));
                check(value.target.moves == 1, "identical drop must reuse negotiated position");
                fixture.point(value, new DragEvent(25, 30));
                check(value.target.moves == 2 && value.target.x == .25f,
                        "changed release position must still be delivered");
                fixture.enter(value);
                fixture.point(value, new DragEvent(25, 30));
                check(value.target.moves == 3 && value.target.entries == 2,
                        "reentry must negotiate even at the same position");
            }
            """);
    }

    @Test public void waylandLeaveFailureStillAbortsOwnedOfferExactlyOnce() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                RuntimeSourceFixture.methods("WaylandContentExchange", "end") + """
            static final int LEAVE=1, ABORT=2;
            long offer=17; Object local;
            boolean entered=true, dropped;
            static class Output { long id=12; }
            final Output output = new Output();
            interface Exchange { void drag(long id, int action, long offer, float x, float y, boolean accepted); }
            final List<Integer> calls = new ArrayList<>();
            final Exchange exchange = (id, action, token, x, y, accepted) -> {
                check(id==12 && token==17 && !entered, "transaction attribution");
                calls.add(action);
                if (action==LEAVE) throw new IllegalStateException("disconnected");
            };
            public static void verify() {
                for (boolean borrowed : new boolean[]{false,true}) {
                    for (boolean dropped : new boolean[]{false,true}) {
                        var f=new Fixture(); f.local=borrowed ? new Object() : null; f.dropped=dropped;
                        try { f.end(false); throw new AssertionError("lost protocol failure"); }
                        catch (IllegalStateException expected) {}
                        check(f.calls.equals(!borrowed && !dropped ? List.of(LEAVE,ABORT) : List.of(LEAVE)),
                                "wrong ownership on leave");
                        f.end(true); f.end(true);
                        check(f.offer==0 && f.calls.equals(borrowed ? List.of(LEAVE) : List.of(LEAVE,ABORT)),
                                "wrong ownership on close");
                    }
                }
            }
            """);
    }

    @Test public void androidHostsDoNotDependOnX11() throws Exception {
        for (String name : new String[]{"HostedViewport", "HostedSurfaceView", "HostedPointerInput", "HostedCursor", "HostedSurfaceOutput", "HostedContentExchange", "HostedContentBackend"}) {
            String source = source(name);
            assertFalse(name, source.contains("com.termux"));
            assertFalse(name, source.contains("X11"));
            assertFalse(name, source.contains("UTF8_STRING"));
            assertFalse(name, source.contains("windowId"));
        }
    }

    @Test public void sessionControlsNeverBorrowWindowResources() throws Exception {
        String manager = source("GraphicalSessionsActivity");
        for (String forbidden : new String[]{"openOutput", "hostDensity", "claimClipboard", "closeWindow", "SurfaceView", "releaseHost"})
            assertFalse(forbidden, manager.contains(forbidden));
        String destroy = RuntimeSourceFixture.methods("GraphicalSessionsActivity", "onDestroy");
        String start = RuntimeSourceFixture.methods("GraphicalSessionsActivity", "onStart");
        String stop = RuntimeSourceFixture.methods("GraphicalSessionsActivity", "onStop");
        assertTrue(start.contains("GraphicalSessions.listen(listener)"));
        assertTrue(stop.contains("GraphicalSessions.unlisten(listener)"));
        assertTrue(stop.contains("GraphicalShells.unlisten(listener)"));
        assertFalse(stop.contains("session.unwatch("));
        assertFalse(manager.contains("session.listen(listener)"));
        assertFalse(destroy.contains("session.close()"));
        assertFalse(source("X11Activity").contains("createSessionControls"));
        assertTrue(RuntimeSourceFixture.methods("ToolApplications", "intent").contains("GraphicalSessionsActivity.createIntent(context)"));
        assertTrue(RuntimeSourceFixture.methods("BuiltInDesktopAppCatalog", "searchEntries").contains("entry != X11_WINDOW"));
    }

    @Test public void x11AdapterOwnsFocusFormatsAndDragTransactions() throws Exception {
        String backend = source("HostedContentBackend");
        backend = backend.substring(backend.indexOf("interface HostedContentBackend"));
        String adapter = source("X11ContentExchange");
        adapter = "static " + adapter.substring(adapter.indexOf("final class X11ContentExchange"));
        String formats = source("HostedContentFormats");
        formats = "static " + formats.substring(formats.indexOf("final class HostedContentFormats"))
                .replaceAll("\\bCharset\\b", "java.nio.charset.Charset")
                .replaceAll("\\bStandardCharsets\\b", "java.nio.charset.StandardCharsets")
                .replaceAll("\\bURI\\b", "java.net.URI");
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", backend + adapter + formats + """
            static class Context { }
            static class AndroidContentPayload {
                final String text, htmlText = "";
                final List<UriItem> uriItems = List.of();
                AndroidContentPayload(String text) { this.text = text; }
                String text() { return text; }
                static class UriItem { String mimeType; }
            }
            record ParcelFileDescriptor(String text) { }
            interface HostedDataSource { List<String> types(); ParcelFileDescriptor open(String type) throws IOException; }
            static class android { static class os { static class RemoteException extends Exception { } } }
            static class X11Session {
                record Output(int id, long windowId) { }
            }
            static class X11DataExchange {
                static final int CLIPBOARD=1, DRAG=2, BEGIN=3, FINISH=4, CANCEL=5, ENTER=6, MOVE=7, LEAVE=8, DROP=9;
                record Offer(int channel, int output, int id) implements HostedDataSource {
                    public List<String> types() { return List.of("text/plain"); }
                    public ParcelFileDescriptor open(String type) { return new ParcelFileDescriptor("offer:" + id); }
                }
                int publishes, lastOperation, lastOffer, lastOutput;
                long lastWindow;
                boolean lastAccepted;
                float lastX, lastY;
                final List<Integer> operations = new ArrayList<>();
                HostedDataSource source;
                int publish(int channel, HostedDataSource source) { this.source=source; publishes++; return 100 + publishes; }
                void drag(int operation, int offer, int output, long window, float x, float y, boolean accepted) {
                    lastOperation=operation; lastOffer=offer; lastOutput=output; lastWindow=window; lastAccepted=accepted;
                    operations.add(operation);
                    if (operation == MOVE) { lastX=x; lastY=y; }
                }
            }
            static class X11Sessions {
                interface Listener {
                    void onChanged();
                    default void onDataOffer(X11DataExchange.Offer offer) { }
                    default void onDragEvent(int operation, int output, int offer, boolean accepted) { }
                }
                static class Session {
                    final String id;
                    final X11DataExchange exchange = new X11DataExchange();
                    final Set<Listener> listeners = new HashSet<>();
                    Listener owner;
                    Session(String id) { this.id=id; }
                    String id() { return id; }
                    boolean stopped() { return false; }
                    FilesAccess contentFiles() { return new FilesAccess(); }
                    X11DataExchange dataExchange() { return exchange; }
                    void listen(Listener listener) { listeners.add(listener); }
                    void unlisten(Listener listener) { listeners.remove(listener); }
                    void claimClipboard(Listener listener) { owner=listener; }
                    void releaseClipboard(Listener listener) { if (owner == listener) owner=null; }
                }
            }
            static class FilesAccess {
                ParcelFileDescriptor openContentFile(String uri) { return null; }
                String importContentFile(ParcelFileDescriptor fd, String name) { return ""; }
            }
            static class HostedContentTransfer {
                interface FilesAccess {
                    ParcelFileDescriptor open(String uri) throws IOException, android.os.RemoteException;
                    String importFile(ParcelFileDescriptor fd, String name) throws IOException, android.os.RemoteException;
                }
                HostedContentTransfer(Context context, FilesAccess files, java.util.function.BooleanSupplier stopped,
                        HostedContentFormats formats, String label) { }
                AndroidContentPayload receive(HostedDataSource offer) throws IOException { return new AndroidContentPayload(offer.open("text/plain").text()); }
                HostedDataSource offer(AndroidContentPayload payload) {
                    return new HostedDataSource() {
                        public List<String> types() { return List.of("UTF8_STRING", "text/plain"); }
                        public ParcelFileDescriptor open(String type) { return new ParcelFileDescriptor(payload.text()); }
                    };
                }
            }
            static class Events implements HostedContentBackend.Listener {
                HostedContentBackend.Content clipboard;
                HostedContentBackend.DragOffer drag;
                HostedContentBackend.Drop finished;
                int cancellations;
                boolean accepted;
                public void clipboardOffered(HostedContentBackend.Content content) { clipboard=content; }
                public void dragOffered(HostedContentBackend.DragOffer offer) { drag=offer; }
                public void dropFinished(HostedContentBackend.Drop drop, boolean accepted) { finished=drop; this.accepted=accepted; }
                public void dragCancelled() { cancellations++; }
            }
            public static void verify() throws Exception {
                var session = new X11Sessions.Session("a");
                var first = new X11ContentExchange(new Context(), session, new X11Session.Output(1, 31));
                var second = new X11ContentExchange(new Context(), session, new X11Session.Output(2, 32));
                var otherSession = new X11Sessions.Session("b");
                var other = new X11ContentExchange(new Context(), otherSession, new X11Session.Output(3, 33));
                var events = new Events(); var secondEvents = new Events(); var otherEvents = new Events();
                first.listen(events); second.listen(secondEvents); other.listen(otherEvents);
                check(session.listeners.size() == 2, "subscribed outputs");
                check(first.clipboardIdentity().equals(second.clipboardIdentity()), "session clipboard feedback identity");
                check(!first.clipboardIdentity().equals(other.clipboardIdentity()), "separate sessions");
                first.focus(true); second.focus(true); first.focus(false);
                check(session.owner == second, "old host must not release new clipboard owner");
                first.onDataOffer(new X11DataExchange.Offer(X11DataExchange.CLIPBOARD, 0, 20));
                check(events.clipboard.read().text().equals("offer:20"), "clipboard conversion");
                first.onDataOffer(new X11DataExchange.Offer(X11DataExchange.DRAG, 2, 21));
                check(events.drag == null, "foreign output must not receive drag");
                first.onDataOffer(new X11DataExchange.Offer(X11DataExchange.DRAG, 1, 22));
                var drag = events.drag;
                drag.begin();
                check(session.exchange.lastOperation == X11DataExchange.BEGIN && session.exchange.lastWindow == 31, "drag origin");
                var payload = new AndroidContentPayload("data");
                var same = second.createDrop(List.of("text/plain"), payload, () -> payload, drag);
                same.enter();
                check(session.exchange.publishes == 0 && session.exchange.lastOffer == 22 && session.exchange.lastAccepted, "same server reuses native offer");
                same.move(.2f, .3f); same.leave(); same.enter(); same.drop();
                second.onDragEvent(X11DataExchange.FINISH, 1, 22, true);
                check(secondEvents.finished == null, "foreign output finish");
                second.onDragEvent(X11DataExchange.FINISH, 2, 21, false);
                check(secondEvents.finished == null, "late finish from an older offer on the same output");
                second.onDragEvent(X11DataExchange.FINISH, 2, 22, true);
                check(secondEvents.finished == same && secondEvents.accepted, "drop identity and result");
                same.close(); secondEvents.finished = null;
                second.onDragEvent(X11DataExchange.FINISH, 2, 22, true);
                check(secondEvents.finished == null, "closed transaction cannot finish again");
                final int[] reads = {0};
                var foreign = other.createDrop(List.of("text/plain"), payload, () -> { reads[0]++; return payload; }, drag);
                check(reads[0] == 0, "no eager content read before Android grants");
                foreign.enter();
                check(otherSession.exchange.publishes == 1 && !otherSession.exchange.lastAccepted, "cross server publishes selection");
                check(otherSession.exchange.source.types().contains("UTF8_STRING"), "protocol targets owned by adapter");
                check(otherSession.exchange.source.open("UTF8_STRING").text().equals("data"), "content read");
                otherSession.exchange.source.open("text/plain");
                check(reads[0] == 1, "materialize an incoming selection once");
                foreign.close();
                otherSession.exchange.operations.clear();
                final boolean[] granted = {false};
                var external = other.createDrop(List.of("text/plain"), null, () -> {
                    check(granted[0], "Android data cannot be read before DROP");
                    return payload;
                }, null);
                external.enter(); external.move(.1f, .2f); external.leave();
                external.enter(); external.move(.5f, .6f);
                check(otherSession.exchange.operations.isEmpty() && otherSession.exchange.publishes == 1,
                        "external hover must not provoke premature X11 selection reads");
                granted[0] = true;
                external.drop();
                check(otherSession.exchange.operations.equals(List.of(X11DataExchange.ENTER,
                        X11DataExchange.MOVE, X11DataExchange.DROP)), "deferred negotiation order");
                check(otherSession.exchange.lastX == .5f && otherSession.exchange.lastY == .6f,
                        "deferred drop uses the final position after reentry");
                check(otherSession.exchange.source.open("UTF8_STRING").text().equals("data"), "granted drop data");
                external.close();
                otherSession.exchange.operations.clear();
                var cancelled = other.createDrop(List.of("text/plain"), null, () -> {
                    throw new IOException("cancelled offer cannot be read");
                }, null);
                cancelled.enter(); cancelled.move(.2f, .3f); cancelled.leave(); cancelled.close();
                check(otherSession.exchange.operations.isEmpty(), "cancelled Android hover creates no X11 drag");
                check(other.createDrop(List.of(), null, () -> payload, null) == null, "unsupported offer rejected");
                drag.finish(true);
                check(session.exchange.lastOperation == X11DataExchange.FINISH && session.exchange.lastOutput == 1, "source acknowledgement");
                first.onDragEvent(X11DataExchange.CANCEL, 2, 23, false);
                check(events.cancellations == 0, "foreign output cancellation");
                first.onDragEvent(X11DataExchange.CANCEL, 1, 23, false);
                check(events.cancellations == 1, "source cancellation");
                first.close(); second.close(); other.close();
                check(session.listeners.isEmpty() && session.owner == null, "listener and clipboard cleanup");
                first.onDragEvent(X11DataExchange.CANCEL, 1, 24, false);
                check(events.cancellations == 1, "closed adapter ignores late callbacks");
            }
            """);
    }
}
