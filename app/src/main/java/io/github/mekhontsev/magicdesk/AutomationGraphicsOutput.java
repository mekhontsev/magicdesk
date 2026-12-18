package io.github.mekhontsev.magicdesk;

import android.graphics.Bitmap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.io.ByteArrayOutputStream;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** The ordinary capture/input commands addressed to a retained output, not an Android display. */
final class AutomationGraphicsOutput {
    static DesktopAutomationResult execute(String operation, JSONObject args) {
        try {
            validateTarget(args);
            String id = args.getString("graphicsSessionId");
            var output = resolve(args);
            var result = new JSONObject().put("graphicsSessionId", id).put("windowId", output.window)
                    .put("coordinateSpace", "output_pixels");
            if (operation.equals("capture_screenshot") || operation.equals("sample_pixels"))
                return capture(output, operation, args, result);
            AutomationInputSequence.Sink sink = new AutomationInputSequence.Sink() {
                public void validatePoint(float x, float y) { output.validatePoint(x, y); }
                public void pointer(int action, float x, float y) {
                    dispatch(() -> {
                        if (action == MotionEvent.ACTION_DOWN) output.button(x, y, true);
                        else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                            output.button(x, y, false);
                        else output.pointer(x, y);
                    });
                }
                public void key(int action, int key, int meta) {
                    dispatch(() -> output.key(key, action == KeyEvent.ACTION_DOWN));
                }
            };
            switch (operation) {
                case "input.gesture" -> AutomationInputSequence.gesture(sink, args);
                case "input.key_chord" -> AutomationInputSequence.keyChord(sink, args);
                case "send_key" -> AutomationInputSequence.keyChord(sink,
                        new JSONObject().put("keys", new JSONArray().put(args.getString("keyCode"))));
                case "move_pointer" -> {
                    int x = AutomationJsonArguments.requiredInt(args, "x"), y = AutomationJsonArguments.requiredInt(args, "y");
                    dispatch(() -> output.pointer(x, y));
                }
                case "click_pointer" -> {
                    if (args.has("x") != args.has("y")) throw new IllegalArgumentException("x and y must be supplied together");
                    Integer x = args.has("x") ? AutomationJsonArguments.requiredInt(args, "x") : null;
                    Integer y = args.has("y") ? AutomationJsonArguments.requiredInt(args, "y") : null;
                    var button = switch (args.optString("button", "primary")) {
                        case "primary" -> HostedSurfaceOutput.Button.PRIMARY;
                        case "secondary" -> HostedSurfaceOutput.Button.SECONDARY;
                        default -> throw new IllegalArgumentException("Unknown pointer button");
                    };
                    dispatch(() -> output.click(x, y, button));
                }
                default -> throw new IllegalArgumentException("This operation does not accept a graphical output target");
            }
            return DesktopAutomationResult.success("input dispatched", result.put("injected", true));
        } catch (DispatchFailure error) {
            return error.result;
        } catch (Exception error) {
            Throwable cause = error instanceof java.util.concurrent.CompletionException ? error.getCause() : error;
            return DesktopAutomationResult.failure(cause instanceof IllegalArgumentException || cause instanceof org.json.JSONException
                    ? DesktopAutomationErrorCode.INVALID_ARGUMENT : DesktopAutomationErrorCode.ACTION_FAILED,
                    ShellAccess.usefulMessage(cause), false);
        }
    }

    private static HostedOffscreen.Output resolve(JSONObject args) throws org.json.JSONException {
        String id = args.getString("graphicsSessionId");
        Long window = args.has("windowId") ? AutomationJsonArguments.requiredLong(args, "windowId") : null;
        return AutomationMainThread.read(() -> {
            var session = GraphicalSessions.find(id);
            if (session == null) throw new IllegalArgumentException("Graphical session is unavailable");
            return session.offscreen().require(window);
        });
    }

    static AutomationPointer.Target pointer(JSONObject args, boolean secondary) throws org.json.JSONException {
        validateTarget(args);
        var output = resolve(args);
        var button = secondary ? HostedSurfaceOutput.Button.SECONDARY : HostedSurfaceOutput.Button.PRIMARY;
        return new AutomationPointer.Target() {
            public boolean retired() { return output.closed(); }
            public void press(int x, int y) { dispatch(() -> output.press(x, y, button)); }
            public void move(int x, int y) { dispatch(() -> output.pointer(x, y)); }
            public void finish(boolean cancel) { dispatch(output::release); }
        };
    }

    static void validateTarget(JSONObject args) {
        if (args.has("displayId") || args.has("taskId") || args.has("sessionId"))
            throw new IllegalArgumentException("graphicsSessionId excludes Android display/task and Linux accessibility session selectors");
    }

    private static void dispatch(Runnable action) {
        var result = AutomationMainThread.await(AutomationMainThread.submit(() -> {
            action.run(); return new JSONObject();
        }), "offscreen input", false);
        if (!result.success) throw new DispatchFailure(result);
    }

    private static final class DispatchFailure extends RuntimeException {
        final DesktopAutomationResult result;
        DispatchFailure(DesktopAutomationResult result) { super(result.message); this.result = result; }
    }

    private static DesktopAutomationResult capture(HostedOffscreen.Output output, String operation,
            JSONObject args, JSONObject result) throws Exception {
        if (operation.equals("capture_screenshot")) {
            var options = AutomationFrames.parse(args);
            var region = args.has("region") ? DesktopAutomationCapture.region(args.getJSONObject("region"))
                    : new CaptureRequest.Region(0, 0, output.image.width(), output.image.height());
            return options.observe(() -> frame(output, region, options.output(), result), output.image::awaitFrame);
        }
        var points = args.getJSONArray("points");
        CaptureRequest.requirePointCount(points.length());
        int[] x = new int[points.length()], y = new int[points.length()];
        for (int i = 0; i < points.length(); i++) {
            x[i] = AutomationJsonArguments.requiredInt(points.getJSONObject(i), "x");
            y[i] = AutomationJsonArguments.requiredInt(points.getJSONObject(i), "y");
            output.validatePoint(x[i], y[i]);
        }
        var region = CaptureRequest.pixelBounds(x, y);
        var snapshot = output.image.capture(region.left(), region.top(), region.right(), region.bottom());
        var bitmap = snapshot.bitmap();
        try {
            describeFrame(output, snapshot, region, bitmap, result);
            var samples = new JSONArray();
            for (int i = 0; i < x.length; i++) {
                int color = bitmap.getPixel(x[i] - region.left(), y[i] - region.top());
                samples.put(new JSONObject().put("x", x[i]).put("y", y[i]).put("argb", String.format(Locale.ROOT, "#%08X", color))
                        .put("alpha", color >>> 24).put("red", color >>> 16 & 255).put("green", color >>> 8 & 255).put("blue", color & 255));
            }
            return DesktopAutomationResult.success("output pixels sampled", result.put("samples", samples));
        } finally { bitmap.recycle(); }
    }

    private static void describeFrame(HostedOffscreen.Output output,
            io.github.mekhontsev.magicdesk.hosted.HostedImageOutput.Snapshot snapshot,
            CaptureRequest.Region region, Bitmap bitmap, JSONObject result) throws org.json.JSONException {
        result.put("sourceType", "graphics").put("sourceWidth", output.image.width()).put("sourceHeight", output.image.height())
                .put("width", bitmap.getWidth()).put("height", bitmap.getHeight())
                .put("frameSequence", snapshot.sequence()).put("frameUptimeMillis", snapshot.receivedUptimeMillis())
                .put("sourceBounds", new JSONObject().put("left", region.left()).put("top", region.top())
                        .put("right", region.right()).put("bottom", region.bottom()));
    }

    private static AutomationFrames.Frame frame(HostedOffscreen.Output output, CaptureRequest.Region region,
            CaptureRequest.Output options, JSONObject result) throws java.io.IOException, org.json.JSONException {
        var snapshot = output.image.capture(region.left(), region.top(), region.right(), region.bottom());
        Bitmap bitmap = snapshot.bitmap();
        try {
            bitmap = CaptureScaling.fit(bitmap, options.maxWidth(), options.maxHeight());
            describeFrame(output, snapshot, region, bitmap, result);
            String hash = Hex.encode(CaptureFingerprint.digest(bitmap));
            if (!options.needsImage(hash)) return new AutomationFrames.Frame(result, hash, null);
            var png = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, png)) throw new java.io.IOException("PNG encoding failed");
            if (png.size() > CaptureService.MAX_CAPTURE_BYTES) throw new java.io.IOException("capture is too large");
            return new AutomationFrames.Frame(result, hash, png.toByteArray());
        } finally { bitmap.recycle(); }
    }
    private AutomationGraphicsOutput() { }
}
