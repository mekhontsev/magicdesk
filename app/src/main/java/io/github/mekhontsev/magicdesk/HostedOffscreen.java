package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.Looper;
import io.github.mekhontsev.magicdesk.hosted.HostedImageOutput;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Session-owned, non-Activity hosts. Admission and input ownership run on the main thread. */
final class HostedOffscreen implements AutoCloseable {
    record Size(int width, int height) {
        Size { HostedImageOutput.validateSize(width, height); }
    }
    record Target(long window, Size size) { }
    static final class Output implements AutoCloseable {
        final long window;
        final HostedImageOutput image;
        final HostedSurfaceOutput input;
        private volatile boolean closed;
        private float x, y;
        private boolean positioned;
        private HostedSurfaceOutput.Button held;

        Output(Target target, Function<Target, HostedSurfaceOutput> open, Runnable changed) {
            window = target.window();
            var size = target.size();
            image = new HostedImageOutput(size.width(), size.height(), new Handler(Looper.getMainLooper()), changed);
            try { input = open.apply(target); }
            catch (RuntimeException | Error failure) {
                ResourceCleanup.all(List.of(image), HostedImageOutput::close, failure);
                throw failure;
            }
            try { input.setSurface(image.surface(), size.width(), size.height()); }
            catch (RuntimeException | Error failure) {
                ResourceCleanup.all(List.of(this), Output::close, failure);
                throw failure;
            }
        }
        boolean closed() { return closed; }
        void requireReady() {
            if (closed || !image.ready()) throw new IllegalStateException("Offscreen output is not ready");
        }
        private void position(float px, float py) {
            requireReady();
            validatePoint(px, py);
            positioned = true;
            x = px / image.width(); y = py / image.height();
        }
        void pointer(float px, float py) {
            position(px, py);
            input.focus();
            input.pointer(x, y);
        }
        void button(float px, float py, boolean down) {
            position(px, py);
            input.focus();
            input.button(x, y, HostedSurfaceOutput.Button.PRIMARY, down);
        }
        void press(int px, int py, HostedSurfaceOutput.Button button) {
            if (held != null) throw new IllegalStateException("Output pointer already held");
            position(px, py);
            input.focus();
            held = button;
            input.button(x, y, button, true);
        }
        void release() {
            var button = held;
            held = null;
            if (button != null) input.button(x, y, button, false);
        }
        void click(Integer px, Integer py, HostedSurfaceOutput.Button button) {
            if (px != null) position(px, py);
            else {
                requireReady();
                if (!positioned) throw new IllegalArgumentException("Supply x/y or move_pointer before clicking this output");
            }
            input.focus();
            try { input.button(x, y, button, true); }
            finally { input.button(x, y, button, false); }
        }
        void validatePoint(float px, float py) {
            if (!Float.isFinite(px) || !Float.isFinite(py) || px < 0 || py < 0
                    || px >= image.width() || py >= image.height())
                throw new IllegalArgumentException("Pointer is outside the offscreen output");
        }
        void key(int key, boolean down) { requireReady(); input.focus(); input.key(key, 0, down); }
        @Override public void close() {
            if (closed) return;
            closed = true;
            ResourceCleanup.run(this::release, input::close, image::close);
        }
    }

    private final Map<Long, Output> outputs = new LinkedHashMap<>();
    private final Function<Target, HostedSurfaceOutput> open;
    private final Runnable changed;
    private Size size;
    private String error = "";

    HostedOffscreen(Function<Target, HostedSurfaceOutput> open, Runnable changed) { this.open = open; this.changed = changed; }
    boolean enabled() { return size != null; }
    String error() { return error; }
    void failed(RuntimeException failure) { error = ShellAccess.usefulMessage(failure); }
    Size size() { return size; }
    List<Output> outputs() { return List.copyOf(outputs.values()); }

    void configure(Size next) {
        if (java.util.Objects.equals(size, next) && error.isEmpty()) return;
        close();
        size = next;
    }

    void reconcile(boolean ready, List<Target> targets) {
        if (!enabled() || !ready || !error.isEmpty()) return;
        outputs.entrySet().removeIf(entry -> {
            if (targets.stream().anyMatch(target -> target.window() == entry.getKey()
                    && target.size().width() == entry.getValue().image.width()
                    && target.size().height() == entry.getValue().image.height())) return false;
            entry.getValue().close(); return true;
        });
        for (var target : targets) {
            long window = target.window();
            if (outputs.containsKey(window)) continue;
            try {
                if (outputs.size() >= 8) throw new IllegalStateException("At most eight offscreen outputs per session");
                long pixels = outputs.values().stream().mapToLong(output -> (long) output.image.width() * output.image.height()).sum();
                if (pixels + (long) target.size().width() * target.size().height() > 16_777_216)
                    throw new IllegalStateException("Offscreen session exceeds 16 megapixels");
                outputs.put(window, new Output(target, open, changed));
                error = "";
            } catch (RuntimeException failure) { error = ShellAccess.usefulMessage(failure); break; }
        }
    }

    Output require(Long window) {
        if (window == null && outputs.size() == 1) return outputs.values().iterator().next();
        Output output = window == null ? null : outputs.get(window);
        if (output == null) throw new IllegalArgumentException("Select an offscreen windowId from graphics.list");
        return output;
    }

    @Override public void close() {
        size = null;
        var owned = List.copyOf(outputs.values());
        outputs.clear(); error = "";
        ResourceCleanup.all(owned, Output::close, null);
    }
}
