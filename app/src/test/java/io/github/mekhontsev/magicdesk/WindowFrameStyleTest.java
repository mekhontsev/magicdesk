package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/**
 * Framed windows take the title bar and border Desktop configures: a window that fills the work
 * area keeps its title bar without a border, a captionless maximized window keeps neither, and a
 * new style reaches every other framed window at once.
 */
public final class WindowFrameStyleTest {
    private static final String STUBS = """
            static final class Rect {
                final int left, top, right, bottom;
                Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                Rect(Rect r) { this(r.left, r.top, r.right, r.bottom); }
                boolean isEmpty() { return right <= left || bottom <= top; }
                @Override public boolean equals(Object o) {
                    return o instanceof Rect r && r.left == left && r.top == top
                            && r.right == right && r.bottom == bottom;
                }
                @Override public int hashCode() { return left * 31 + top; }
                @Override public String toString() { return left + "," + top + "," + right + "," + bottom; }
            }
            record WindowFrameGeometry(int title, int border) {
                static final WindowFrameGeometry NONE = new WindowFrameGeometry(0, 0);
            }
            static final class Log { static void w(String tag, String message, Throwable error) { } }
            static final String TAG = "test";
            static final class Frame {
                final int appTaskId;
                Rect window;
                WindowFrameGeometry style;
                WindowFrameGeometry geometry;
                Frame(int appTaskId, Rect window, WindowFrameGeometry style, WindowFrameGeometry geometry) {
                    this.appTaskId = appTaskId; this.window = window; this.style = style;
                    this.geometry = geometry;
                }
            }
            interface Listener { void onError(String error); }
            final List<String> errors = new ArrayList<>();
            final Listener mListener = errors::add;
            final Map<Integer, Frame> mFrames = new LinkedHashMap<>();
            final List<String> placed = new ArrayList<>();
            int failing = -1;
            WindowFrameGeometry mStyle;
            Rect mWorkArea;
            boolean mClosed;
            void place(Frame frame, Rect window, WindowFrameGeometry geometry)
                    throws ReflectiveOperationException {
                if (frame.appTaskId == failing) throw new IllegalStateException("place failed");
                placed.add(frame.appTaskId + " " + geometry);
                frame.window = window;
                frame.geometry = geometry;
            }
            static final Rect WORK = new Rect(0, 72, 3392, 2280);
            static final Rect WINDOW = new Rect(100, 100, 900, 700);
            static final WindowFrameGeometry OLD = new WindowFrameGeometry(36, 8);
            static final WindowFrameGeometry NEW = new WindowFrameGeometry(54, 12);
            """;

    private static String frames() throws Exception {
        return RuntimeSourceFixture.methods("ShellWindowFrames",
                "configure", "style", "geometryAt", "styled");
    }

    @Test public void aWindowFillingTheWorkAreaHasNoBorder() throws Exception {
        RuntimeSourceFixture.verify(STUBS + frames() + """
                public static void verify() {
                    Fixture frames = new Fixture();
                    frames.configure(WORK, OLD);
                    check(frames.style() == OLD, "style");
                    check(frames.geometryAt(WINDOW, null).equals(OLD), "a floating window");
                    check(frames.geometryAt(new Rect(WORK), null).equals(new WindowFrameGeometry(36, 0)),
                            "a maximized window keeps its title bar without a border");
                    check(frames.geometryAt(WORK, WindowFrameGeometry.NONE) == WindowFrameGeometry.NONE,
                            "an explicit frame is kept");
                    frames.configure(null, null);
                    try {
                        frames.geometryAt(WINDOW, null);
                        check(false, "a style without frames");
                    } catch (IllegalStateException expected) {
                        check(frames.style() == null, "frames stay off");
                    }
                }
                """);
    }

    @Test public void aNewStyleReachesFramedWindowsAtOnce() throws Exception {
        RuntimeSourceFixture.verify(STUBS + frames() + """
                public static void verify() {
                    Fixture frames = new Fixture();
                    frames.configure(WORK, OLD);
                    frames.mFrames.put(1, new Frame(1, WINDOW, OLD, OLD));
                    frames.mFrames.put(2, new Frame(2, WORK, OLD, new WindowFrameGeometry(36, 0)));
                    frames.mFrames.put(3, new Frame(3, WORK, OLD, WindowFrameGeometry.NONE));
                    frames.configure(WORK, OLD);
                    check(frames.placed.isEmpty(), "an unchanged style moved windows: " + frames.placed);

                    frames.failing = 2;
                    frames.configure(WORK, NEW);
                    check(frames.placed.equals(List.of("1 " + NEW)), "restyled: " + frames.placed);
                    check(frames.errors.size() == 1 && frames.errors.get(0).contains("2"),
                            "a failed window is reported: " + frames.errors);
                    for (Frame frame : frames.mFrames.values()) {
                        check(frame.style == NEW, "window " + frame.appTaskId + " kept its old style");
                    }
                    check(frames.mFrames.get(3).geometry == WindowFrameGeometry.NONE,
                            "a captionless maximized window got a frame");

                    frames.failing = -1;
                    frames.placed.clear();
                    frames.mFrames.get(2).style = OLD;
                    frames.configure(WORK, NEW);
                    check(frames.placed.equals(List.of("2 " + new WindowFrameGeometry(54, 0))),
                            "a maximized window keeps no border: " + frames.placed);

                    frames.placed.clear();
                    frames.configure(WORK, null);
                    check(frames.placed.isEmpty() && frames.style() == null, "no style leaves frames alone");
                }
                """);
    }
}
