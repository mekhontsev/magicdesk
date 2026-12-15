package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class WaylandHostDensityTest {
    @Test public void monitorMovePublishesOneConsistentSizeAndScaleInEitherCallbackOrder() throws Exception {
        RuntimeSourceFixture.verify("""
                final Activity activity = new Activity();
                final Output output = new Output();
                int displayId, surfaceWidth, surfaceHeight;
                float scale = 1, appliedScale;
                record Display(int id) {
                    static final int DEFAULT_DISPLAY = 0;
                    int getDisplayId() { return id; }
                }
                static class Activity {
                    Display display = new Display(0);
                    Display getDisplay() { return display; }
                }
                static class Surface { }
                static class Output {
                    List<Integer> displays = new ArrayList<>();
                    List<Double> scales = new ArrayList<>();
                    List<String> logical = new ArrayList<>();
                    void display(int id) { displays.add(id); }
                    void scale(double value) { scales.add(value); }
                    void setSurface(Surface surface, int width, int height, double scale) {
                        if (surface != null) logical.add(Math.round(width / scale) + "x" + Math.round(height / scale));
                    }
                }
                public static void verify() {
                    for (boolean layoutFirst : new boolean[]{true, false}) {
                        var host = new Fixture();
                        var surface = new Surface();
                        host.scale = 2;
                        host.setSurface(surface, 2560, 1440);
                        host.laidOut(2560, 1440);
                        host.activity.display = new Display(42);
                        host.updateDisplayTarget();
                        host.updateDisplayTarget();
                        host.scale = 1.25f;
                        if (layoutFirst) host.laidOut(1920, 1080);
                        host.setSurface(surface, 1920, 1080);
                        host.laidOut(1920, 1080);
                        host.setSurface(surface, 1000, 600);
                        check(host.output.scales.isEmpty(), "new scale sent against old pixel size");
                        check(host.output.logical.equals(List.of("1280x720","1536x864","800x480")),
                                "unexpected client geometry: " + host.output.logical);
                        host.activity.display = new Display(7);
                        host.updateDisplayTarget();
                        host.laidOut(1000, 600);
                        check(host.output.scales.isEmpty(), "equal-density display republished scale");
                        host.activity.display = new Display(0);
                        host.updateDisplayTarget();
                        check(host.output.displays.equals(List.of(42, 7, 0)), "display ownership lost");
                        host.scale = 1.95f;
                        host.laidOut(1000, 600);
                        host.laidOut(1000, 600);
                        host.scale = 2.925f;
                        host.laidOut(1000, 600);
                        host.setSurface(null, 0, 0);
                        host.scale = 1;
                        host.laidOut(1000, 600);
                        host.setSurface(surface, 1000, 600);
                        check(host.output.scales.equals(List.of((double)1.95f, (double)2.925f)),
                                "scale-only updates lost or duplicated: " + host.output.scales);
                        check(host.output.logical.get(3).equals("1000x600"), "reattach lost 1x scale");
                    }
                }
                """ + RuntimeSourceFixture.methods("WaylandHostBinding", "updateDisplayTarget")
                + RuntimeSourceFixture.methods("WaylandSurfaceOutput", "setSurface", "laidOut").replace("@Override", ""));
    }

    @Test public void constraintsPlacementAndOutputUseTheSameSessionScale() throws Exception {
        RuntimeSourceFixture.verify("""
                int scalePercent = 125;
                static class Activity { float temporary; }
                static class HostedViewerActivity {
                    record Area(float automatic) {
                        float adjusted(int percent) { return automatic * percent / 100f; }
                    }
                    static Area displayArea(Activity a) { return new Area(1.5f); }
                }
                static class HostedStartupWindow {
                    static float scale(Activity a, float fallback) { return a.temporary == 0 ? fallback : a.temporary; }
                }
                public static void verify() {
                    var session = new Fixture();
                    var activity = new Activity();
                    check(session.unitScale(activity) == 1.875f, "lost user adjustment");
                    activity.temporary = 2;
                    check(session.unitScale(activity) == 2, "temporary host changed its placement scale");
                }
                """ + RuntimeSourceFixture.methods("WaylandSessions", "unitScale")
                        .replace("android.app.Activity", "Activity").replace("@Override", ""));
    }
}
