package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DisplayViewerGeometryTest {
    @Test public void geometryCompletionBelongsToTheSourceBindingNotJustTheSession() throws Exception {
        RuntimeSourceFixture.verify(DisplayConnectionFixture.source() + """
                static class Looper { static Object getMainLooper() { return null; } }
                static class Handler { Handler(Object looper) { } }
                DisplayConnections.Watch mSource, mOutput;
                static class android {
                    static class util { static class DisplayMetrics { int widthPixels, heightPixels, densityDpi; } }
                    static class view { static class Display { void getRealMetrics(util.DisplayMetrics m) { } } }
                }
                static class Ui {
                    void post(Runnable r) { r.run(); }
                    Ui getContext() { return this; }
                    Ui createDisplayContext(android.view.Display d) { return this; }
                    android.view.Display getDisplay() { return getDisplay(0); }
                    android.view.Display getDisplay(int id) { return new android.view.Display(); }
                    void close() { }
                }
                final Ui mDisplays = new Ui(), mFrame = new Ui(), mMain = new Ui(), mConnection = new Ui();
                boolean mAttached, mTouching;
                Object mGeometryRead;
                long mRenderedBinding = -1;
                DisplayPresentations.Session mSession;
                void removeSurface() { } void createSurface() { } void fit() { } void attachWhenSized() { }
                static class DesktopDisplayInfo {
                    final int id, width = 640, height = 480, densityDpi = 160;
                    final String uniqueId;
                    DesktopDisplayInfo(int id) { this.id = id; uniqueId = "display:" + id; }
                }
                static class DisplayPresentations {
                    static class Session {
                        long bindingGeneration; boolean closed; Object change;
                        DesktopDisplayInfo source,output=new DesktopDisplayInfo(8);
                    }
                    static int updates, failures, detaches;
                    static void detach(Session s) { detaches++; }
                    static Runnable onFailure;
                    static void failed(Session s, Throwable t) { failures++; if (onFailure != null) onFailure.run(); }
                    static void updateGeometry(Session s, DesktopDisplayInfo d) { updates++; }
                }
                static class DisplayOperations {
                    interface Reply { void accept(DesktopDisplayInfo[] ds, String error); }
                    static final Deque<Reply> reads = new ArrayDeque<>();
                    static void readDisplays(Reply r) { reads.add(r); }
                }
                public static void verify() {
                    Fixture f = new Fixture();
                    var s = new DisplayPresentations.Session();
                    s.source = new DesktopDisplayInfo(1); f.bind(s);
                    var a = DisplayOperations.reads.remove();
                    s.source = new DesktopDisplayInfo(2); s.bindingGeneration++; f.bind(s);
                    var displays=MagicDeskApplication.context.displays;
                    displays.remove(1);
                    check(displays.live==1 && DisplayPresentations.detaches==0,
                            "former source detached the new binding");
                    check(DisplayOperations.reads.size() == 1, "old read blocked the new source");
                    a.accept(null, "stale catalog failure");
                    check(DisplayPresentations.failures == 0, "old source failed the replacement binding");
                    f.bind(s);
                    check(DisplayOperations.reads.size() == 1, "lost or duplicated replacement read");
                    DisplayOperations.reads.remove().accept(new DesktopDisplayInfo[]{s.source}, null);
                    check(DisplayPresentations.updates == 1, "current source refresh was discarded");
                    DisplayPresentations.onFailure = () -> f.bind(s);
                    f.bind(s);
                    DisplayOperations.reads.remove().accept(null, "current catalog unavailable");
                    check(DisplayPresentations.failures == 1 && DisplayOperations.reads.isEmpty(),
                            "failure notification retried the same read recursively");
                    f.bind(s);
                    var pending = DisplayOperations.reads.remove();
                    s.change = new Object();
                    pending.accept(new DesktopDisplayInfo[0], null);
                    check(DisplayPresentations.detaches == 0, "late disappearance aborted an in-flight exchange");
                    s.change = null; f.bind(s);
                    DisplayOperations.reads.remove().accept(new DesktopDisplayInfo[0], null);
                    check(DisplayPresentations.detaches == 1, "current source disappearance was ignored");
                    displays.listener.onDisplayChanged(8);
                    check(DisplayOperations.reads.isEmpty(),"output triggered a source query");
                    displays.listener.onDisplayChanged(2);
                    check(DisplayOperations.reads.size()==1,"source geometry change ignored");
                    displays.remove(8);
                    check(DisplayPresentations.detaches==2,"output loss kept its presentation");
                    f.bind(null);
                    DisplayOperations.reads.remove().accept(null,"stale error");
                    check(displays.live==0 && DisplayPresentations.failures==1,"detached binding retained callbacks");
                }
                """ + RuntimeSourceFixture.methods("DisplayViewerContent", "bind", "refreshSourceGeometry"));
    }
}
