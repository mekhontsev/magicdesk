package io.github.mekhontsev.magicdesk;

import android.util.Base64;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

/** One caller-owned observation. No retained images, observer threads or cross-client cache. */
record AutomationFrames(CaptureRequest.Output output, int timeoutMillis) {
    interface Source { Frame sample() throws IOException, JSONException; }
    interface Advance { boolean await(long sequence, long remainingMillis) throws IOException, InterruptedException; }
    record Frame(JSONObject data, String digest, byte[] png) { }

    static AutomationFrames parse(JSONObject args) {
        String baseline = args.optString("ifChangedSince", "");
        int timeout = AutomationJsonArguments.optionalInt(args, "timeoutMillis", 0);
        if (args.has("ifChangedSince") && !baseline.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("ifChangedSince must be a frameHash");
        if (timeout != 0 && baseline.isEmpty())
            throw new IllegalArgumentException("Waiting requires ifChangedSince");
        return new AutomationFrames(new CaptureRequest.Output(AutomationJsonArguments.optionalInt(args, "maxWidth", 0),
                AutomationJsonArguments.optionalInt(args, "maxHeight", 0), baseline,
                args.optBoolean("metadataOnly", false)), timeout);
    }

    DesktopAutomationResult observe(Source source, Advance advance) throws IOException, JSONException {
        long started = System.nanoTime();
        String baseline = output.baseline();
        Frame frame;
        boolean changed;
        while (true) {
            frame = source.sample();
            changed = !baseline.equals(frame.digest());
            if (changed || timeoutMillis == 0) break;
            long left = timeoutMillis - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            if (left <= 0) break;
            try {
                if (advance != null) {
                    if (!advance.await(frame.data().getLong("frameSequence"), left)) break;
                } else {
                    // Android offers no change callback for arbitrary display or task pixels.
                    BoundedStateAwaiter.pauseInterruptibly(BoundedStateAwaiter.Reason.CAPTURE_CHANGE, Math.min(150, left));
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Capture wait interrupted", interrupted);
            }
        }
        var data = frame.data().put("frameHash", frame.digest()).put("imageIncluded", frame.png() != null);
        if (!baseline.isEmpty()) data.put("changed", changed).put("timedOut", timeoutMillis > 0 && !changed);
        if (frame.png() == null) return DesktopAutomationResult.success("frame inspected", data);
        return DesktopAutomationResult.success("screenshot captured", data.put("mimeType", "image/png"),
                new DesktopAutomationImage("image/png", Base64.encodeToString(frame.png(), Base64.NO_WRAP)));
    }
}
