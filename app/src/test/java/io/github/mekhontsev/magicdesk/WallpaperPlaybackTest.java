package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class WallpaperPlaybackTest {
    @Test public void resizeDuringAnimationDecodeDoesNotRestartPlayback() throws Exception {
        verify("""
            fixture.refresh();
            fixture.viewport = new Size(1080, 1920); fixture.refresh();
            check(work.pending.size() == 1, "resize started another decode");
            work.run(); main.run();
            var playing = displayed;
            fixture.viewport = new Size(1920, 1080); fixture.refresh();
            check(playing.started && !playing.stopped && displayed == playing && work.pending.isEmpty(),
                    "resize replaced the animation");
            """);
    }

    @Test public void videoMeasuresTheSameSurfaceAgainstEachNewViewportAndFit() throws Exception {
        RuntimeSourceFixture.verify("""
            static class Context {}
            record WallpaperAsset(int width, int height) {}
            static class ShellResources { enum WallpaperFit { COVER, CONTAIN } }
            ShellResources.WallpaperFit fit;
            static class Build { static class VERSION { static int SDK_INT; } }
            static class SurfaceView {
                static final int SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT = 1;
                int w,h,order,lifecycle;
                SurfaceView(Context c) {}
                void setSurfaceLifecycle(int policy) { lifecycle = policy; }
                void setCompositionOrder(int layer) { order = layer; }
                protected void onMeasure(int w, int h) { setMeasuredDimension(w,h); }
                void setMeasuredDimension(int w,int h) { this.w=w; this.h=h; }
                int getMeasuredWidth(){return w;} int getMeasuredHeight(){return h;}
            }
            """ + RuntimeSourceFixture.nestedClass("WallpaperView", "VideoSurface")
                    .replace("android.os.Build", "Build") + """
            public static void verify() {
                var host = new Fixture();
                Build.VERSION.SDK_INT = 30;
                var legacy = host.new VideoSurface(new Context(), new WallpaperAsset(1600,900));
                check(legacy.lifecycle == 0 && legacy.order == 0, "API 30 invoked modern SurfaceView operations");
                Build.VERSION.SDK_INT = 34;
                var middle = host.new VideoSurface(new Context(), new WallpaperAsset(1600,900));
                check(middle.lifecycle == 1 && middle.order == 0, "API 34 surface policy");
                Build.VERSION.SDK_INT = 36;
                var surface = host.new VideoSurface(new Context(), new WallpaperAsset(1600,900));
                check(surface.lifecycle == 1 && surface.order < -2, "wallpaper overlaps app surfaces");
                for(var mode:ShellResources.WallpaperFit.values()) {
                    host.fit=mode;
                    for(int[] size:new int[][]{{400,800,400,225},{800,400,711,400},{400,800,400,225},{0,0,0,0}}) {
                        surface.onMeasure(size[0], size[1]);
                        int expected = mode==ShellResources.WallpaperFit.CONTAIN ? 2 : 0;
                        check(surface.w==size[expected] && surface.h==size[expected+1],"wrong measured video: "+mode);
                    }
                }
            }
            """);
    }

    @Test public void refusedDecodeOrUiAttachmentFallsBackWithoutStrandingOwner() throws Exception {
        verify("""
            for(var kind:List.of(WallpaperAsset.Kind.ANIMATED_IMAGE,WallpaperAsset.Kind.SHADER)){
                for(boolean refused:List.of(true,false)){
                    fixture.failed=false;fixture.asset.kind=kind;work.reject=refused;fixture.rejectImage=!refused;
                    int before=failures.size();fixture.refresh();work.run();main.run();
                    check(failures.size()==before+1 && fixture.failed && !fixture.preparing && fixture.playback==null,
                            "did not recover from "+kind+" refused="+refused);
                    if(!refused){
                        check(kind==WallpaperAsset.Kind.SHADER ? ShaderWallpaperDrawable.last.closed : fixture.asset.last.stopped,
                                "leaked refused playback "+kind);
                    }
                }
            }
            """);
    }
    @Test public void policyChangeAtHandoffDoesNotStrandPreparation() throws Exception {
        verify("""
            for (var kind : List.of(WallpaperAsset.Kind.ANIMATED_IMAGE, WallpaperAsset.Kind.SHADER)) {
                fixture.asset.kind = kind;
                fixture.refresh(); work.run();
                fixture.visible = false; main.run();
                check(!fixture.preparing && fixture.playback == null, "lost preparation after policy change: " + kind);
                fixture.visible = true; fixture.refresh();
                check(work.pending.size() == 1, "visible host could not resume: " + kind);
                work.run(); main.run();
                check(fixture.playback != null, "visible host has no playback");
                fixture.endPlayback();
            }
            """);
    }
    @Test public void shadersUseTheSameCancellationAndCommittedFrameLifecycle() throws Exception {
        verify("""
            fixture.asset.kind = WallpaperAsset.Kind.SHADER;
            fixture.refresh(); check(work.pending.size() == 1, "shader preparation must be off UI");
            fixture.visible = false; fixture.refresh(); work.run(); main.run();
            check(ShaderWallpaperDrawable.last == null, "hidden host attached late shader");
            fixture.visible = true; fixture.refresh(); work.run(); main.run();
            var first = ShaderWallpaperDrawable.last;
            check(first.started && !states.contains("playing"), "reported playback before frame commit");
            fixture.endPlayback(); image.commit(); main.run();
            check(first.closed && !states.contains("playing"), "stale committed frame reported playback");
            fixture.refresh(); work.run(); main.run(); image.commit(); main.run();
            check(states.get(states.size() - 1).equals("playing"), "current frame not reported");
            fixture.endPlayback(); fixture.asset.broken = true;
            fixture.refresh(); work.run(); main.run();
            check(failures.size() == 1 && fixture.failed && fixture.playback == null, "shader error did not retain poster");
            fixture.refresh(); check(work.pending.isEmpty(), "broken shader retried on state event");
            """);
    }
    @Test public void stoppedOrReplacedLoadsCannotAttachOrReportStaleErrors() throws Exception {
        verify("""
            var first = fixture.asset;
            fixture.refresh(); check(work.pending.size() == 1, "one decode per output");
            fixture.refresh(); check(work.pending.size() == 1, "duplicate decode");
            fixture.visible = false; fixture.refresh();
            work.run(); main.run();
            check(first.last.stopped && displayed == null, "late decode attached after hide");
            fixture.visible = true; fixture.asset = new WallpaperAsset(); fixture.refresh();
            var replacement = fixture.asset;
            work.run(); main.run();
            check(displayed == replacement.last && displayed.started, "replacement not playing");
            check(states.equals(List.of("paused", "playing")), "unexpected playback states " + states);
            fixture.endPlayback();
            check(displayed.stopped && displayed.callback == null && displayed.cleared, "decoder callback retained");
            first.broken = true; fixture.asset = first; fixture.refresh();
            fixture.endPlayback(); work.run(); main.run();
            check(failures.isEmpty() && !fixture.failed, "stale error contaminated new source");
            """);
    }
    @Test public void currentFailureKeepsPosterAndDoesNotRetryOnEveryEvent() throws Exception {
        verify("""
            fixture.asset.broken = true; fixture.refresh(); work.run(); main.run();
            check(fixture.failed && failures.size() == 1 && posters > 0, "missing static fallback");
            fixture.refresh(); fixture.refresh();
            check(work.pending.isEmpty() && failures.size() == 1, "failed source retried");
            fixture.asset = new WallpaperAsset(); fixture.failed = false;
            fixture.refresh(); work.run(); main.run();
            check(displayed.started, "new source cannot recover");
            fixture.closed = true; fixture.endPlayback();
            fixture.refresh(); check(work.pending.isEmpty() && fixture.playback == null, "closed host reopened");
            """);
    }
    @Test public void posterFramesHaveNoDensityScalingAndVideoIsContentSniffed() throws Exception {
        RuntimeSourceFixture.verify("""
            enum Kind { IMAGE }
            static class Bitmap {
                static final int DENSITY_NONE = 0; int density = 520;
                void setDensity(int value) { density = value; } int getWidth() { return 1920; } int getHeight() { return 1080; }
            }
            static class WallpaperAsset {
                final Kind kind; final Bitmap poster; final byte[] encoded; final int width, height;
                static class ShaderWallpaperAsset {} final ShaderWallpaperAsset shader;
            """ + RuntimeSourceFixture.topLevelMethods("WallpaperAsset", "<init>") + """
            }
            """ + RuntimeSourceFixture.methods("WallpaperAsset", "image", "videoSignature").replace("ByteBuffer", "java.nio.ByteBuffer") + """
            public static void verify() {
                var bitmap = new Bitmap(); var source = image(bitmap);
                check(source.poster == bitmap && bitmap.density == 0, "poster pixels must not inherit process density");
                byte[] mp4 = new byte[12]; java.nio.ByteBuffer.wrap(mp4).putInt(12).putInt(0x66747970);
                check(videoSignature(mp4), "MP4 content not detected");
                check(!videoSignature(new byte[4]) && !videoSignature(new byte[12]), "invalid data admitted as video");
            }
            """);
    }

    private static void verify(String body) throws Exception {
        RuntimeSourceFixture.verify("""
            interface Playback { void close(); }
            static class Queue implements java.util.concurrent.Executor {
                final List<Runnable> pending = new ArrayList<>();
                boolean reject;
                public void execute(Runnable r) { if(reject)throw new RejectedExecutionException();pending.add(r); }
                void post(Runnable r) { pending.add(r); }
                void run() { var copy = List.copyOf(pending); pending.clear(); copy.forEach(Runnable::run); }
            }
            static class AnimatedImageDrawable {
                boolean started, stopped, cleared; Object callback = new Object();
                void start() { started = true; } void stop() { stopped = true; }
                void clearAnimationCallbacks() { cleared = true; } void setCallback(Object value) { callback = value; }
            }
            static class WallpaperAsset {
                enum Kind { VIDEO, ANIMATED_IMAGE, SHADER }
                boolean broken; AnimatedImageDrawable last;
                Kind kind = Kind.ANIMATED_IMAGE;
                Kind kind() { return kind; }
                WallpaperAsset shader() { return this; }
                final Spec spec = new Spec();
                Object createShader() throws IOException {
                    if (broken) throw new IOException("compile failed"); return new Object();
                }
                AnimatedImageDrawable animation(int w, int h) throws IOException {
                    if (broken) throw new IOException("decode failed");
                    return last = new AnimatedImageDrawable();
                }
            }
            static class Spec { int fps() { return 30; } int fallbackColor() { return -1; } List<Object> signals() { return List.of(); } }
            static class ShaderSignalBindings {
                ShaderSignalBindings(List<Object> signals, java.util.function.Function<Object,Object> subscribe) { throw new AssertionError("unused signals subscribed"); }
            }
            static class AppearanceSignalSources { static Object acquire(Object context, Object requested) { throw new AssertionError("unused sources opened"); } }
            Object getContext() { return null; }
            static class ShaderWallpaperDrawable {
                static ShaderWallpaperDrawable last;
                boolean started, closed;
                ShaderWallpaperDrawable(Object shader, int fps, int color, ShaderSignalBindings signals, java.util.function.Consumer<Throwable> failure) { last = this; }
                void start() { started = true; } void close() { closed = true; }
            }
            static class Image {
                List<Runnable> frames = new ArrayList<>(); Image getViewTreeObserver() { return this; }
                void registerFrameCommitCallback(Runnable r) { frames.add(r); }
                void commit() { var pending = List.copyOf(frames); frames.clear(); pending.forEach(Runnable::run); }
            }
            final class VideoPlayback implements Playback { VideoPlayback(int token, WallpaperAsset asset) {} void attach() {} public void close() {} }
            static Queue work = new Queue(), main = new Queue();
            final java.util.concurrent.Executor decoder = work;
            WallpaperAsset asset = new WallpaperAsset(); Playback playback;
            static List<String> states = new ArrayList<>(); static List<Throwable> failures = new ArrayList<>();
            java.util.function.Consumer<String> state = states::add;
            java.util.function.Consumer<Throwable> failure = failures::add;
            int playbackGeneration;
            record Size(int getWidth, int getHeight) {}
            Size viewport = new Size(1920, 1080);
            Size decodeTarget() { return viewport; }
            boolean preparing, failed, closed, visible = true;
            static final Image image = new Image();
            static AnimatedImageDrawable displayed; static int posters;
            boolean shouldPlay() { return visible && !closed && !failed; }
            boolean rejectImage;
            void setImage(AnimatedImageDrawable value) { if(rejectImage)throw new IllegalStateException();displayed = value; }
            void setImage(ShaderWallpaperDrawable value) { if(rejectImage)throw new IllegalStateException(); }
            void showPoster() { posters++; }
            """ + RuntimeSourceFixture.methods("WallpaperView", "refresh", "prepareShader", "decode", "acceptPlayback", "endPlayback", "failed")
                + "public static void verify() { var fixture = new Fixture();\n" + body + "\n}");
    }
}
