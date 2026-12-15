package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class WaylandHostBindingTest {
    @Test public void failedBindAndFailedRetirementReleaseOnlyTheHostResources() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                RuntimeSourceFixture.topLevelMethods("WaylandHostBinding", "<init>", "close")
                        .replace("WaylandHostBinding(", "Fixture(") + """
            static final List<String> log = new ArrayList<>();
            static class Handle {
                final String name;
                Handle(String name) { this.name = name; }
                void close() { log.add(name); }
            }
            static class WaylandSessions { static class Session {
                static class Execution { Object gamepads() { return null; } }
                Execution execution = new Execution();
                Handle openOutput(long window,int w,int h,float scale) {
                    check(scale == 1.375f, "first configure must include fractional scale");
                    return new Handle("output");
                }
                void releaseWindowControl(Object owner) { log.add("control"); }
            } }
            static class HostedSurfaceView {
                boolean fail;
                int getWidth() { return 1; } int getHeight() { return 1; }
                void bind(Object output) { if (fail) throw new IllegalStateException("bind"); }
                void requestFocus() { } void gamepads(Object route) { }
                void release() { log.add("surface"); if (fail) throw new IllegalStateException("release"); }
            }
            static class Activity { }
            static class HostedViewerActivity extends Activity { }
            static class WaylandTouchSettings { static boolean enabled(Activity a) { return false; } }
            static class WaylandSurfaceOutput {
                float scale;
                WaylandSurfaceOutput(Handle h,boolean t) { }
            }
            record WaylandContentExchange(Activity a, WaylandSessions.Session s, Handle h) { }
            static class HostedContentExchange {
                HostedContentExchange(Activity a, HostedSurfaceView s, WaylandContentExchange e) {}
                void close() { log.add("exchange"); throw new IllegalStateException("exchange"); }
            }
            static class Family extends Handle { Family() { super("family"); } void refresh() { } }
            final WaylandSurfaceOutput adapter;
            void updateDisplayTarget() { } void updateExchangeFocus() { }
            Family bindFamily(boolean t) { return new Family(); }
            boolean closed;
            final Activity activity; final HostedSurfaceView surface; final WaylandSessions.Session session;
            final long window; final Handle output; final Family family; final HostedContentExchange exchange;
            Handle commands, taskRequests, fullscreen; Object geometry;
            public static void verify() {
                var surface = new HostedSurfaceView(); surface.fail = true;
                try { new Fixture(new HostedViewerActivity(), surface, new WaylandSessions.Session(), 23, 1.375f); throw new AssertionError(); }
                catch (IllegalStateException e) {
                    check("bind".equals(e.getMessage()) && e.getSuppressed().length == 1, "lost bind or cleanup error");
                }
                check(log.equals(List.of("control","surface","output")), "partial host leaked: " + log);
                log.clear(); surface.fail = false;
                var f = new Fixture(new HostedViewerActivity(), surface, new WaylandSessions.Session(), 23, 1.375f);
                check(f.adapter.scale == 1.375f, "first surface lost its initial scale");
                try { f.close(); throw new AssertionError(); }
                catch (IllegalStateException e) { check("exchange".equals(e.getMessage()), "wrong failure"); }
                f.close();
                check(log.equals(List.of("control","family","exchange","surface","output")), "bad retirement: " + log);
            }
            """, "ResourceCleanup");
    }
}
