package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Samples one desktop pixel around a self-test task transition. */
final class DesktopTransitionSurfaceProbe {
    // Window composition can shift an unchanged wallpaper by a few channel
    // levels. Keep that noise distinct from a replaced desktop surface.
    private static final int COLOR_TOLERANCE = 8;

    private DesktopTransitionSurfaceProbe() {
    }

    static boolean parseReportedSurfaceChange(final String output)
            throws IOException {
        final String value = parseReportedValue(
                output, "transition-surface-changed");
        if ("true".equals(value)) {
            return true;
        }
        if ("false".equals(value)) {
            return false;
        }
        throw new IOException("invalid desktop surface observation: " + value);
    }

    static String parseReportedSamples(final String output)
            throws IOException {
        return parseReportedValue(output, "transition-pixels");
    }

    static String parseReportedError(final String output) {
        try {
            return parseReportedValue(output, "transition-probe-error");
        } catch (IOException ignored) {
            return "";
        }
    }

    private static String parseReportedValue(
            final String output,
            final String key) throws IOException {
        final java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?m)^" + java.util.regex.Pattern.quote(key)
                        + "=(.*)$")
                .matcher(output == null ? "" : output);
        if (!matcher.find()) {
            throw new IOException("task transfer returned no " + key);
        }
        return matcher.group(1).trim();
    }

    static Observation begin(final Reference reference) {
        return new Observation(reference);
    }

    private static void validatePoint(
            final DisplayCaptureSource captureSource,
            final int x,
            final int y) {
        if (captureSource == null || x < 0 || y < 0) {
            throw new IllegalArgumentException("invalid desktop sample point");
        }
    }

    static boolean sameColor(final int first, final int second) {
        if (withinCaptureTolerance(first, second)) {
            return true;
        }
        return preservesColorUnderSystemDim(first, second);
    }

    private static boolean withinCaptureTolerance(
            final int first,
            final int second) {
        return Math.abs(red(first) - red(second)) <= COLOR_TOLERANCE
                && Math.abs(green(first) - green(second)) <= COLOR_TOLERANCE
                && Math.abs(blue(first) - blue(second)) <= COLOR_TOLERANCE;
    }

    private static boolean preservesColorUnderSystemDim(
            final int first,
            final int second) {
        final int[] expected = {red(first), green(first), blue(first)};
        final int[] actual = {red(second), green(second), blue(second)};
        double minimumRatio = 1.0;
        double maximumRatio = 0.0;
        for (int index = 0; index < expected.length; index++) {
            if (expected[index] < 32 || actual[index] > expected[index]) {
                return false;
            }
            final double ratio = (double) actual[index] / expected[index];
            if (ratio < 0.88 || ratio > 1.0) {
                return false;
            }
            minimumRatio = Math.min(minimumRatio, ratio);
            maximumRatio = Math.max(maximumRatio, ratio);
        }
        // Native freeform shadows can change physical-display composition.
        // Accept that bounded dim while still rejecting a flat replacement.
        return maximumRatio - minimumRatio <= 0.08;
    }

    private static int red(final int color) {
        return (color >>> 16) & 0xFF;
    }

    private static int green(final int color) {
        return (color >>> 8) & 0xFF;
    }

    private static int blue(final int color) {
        return color & 0xFF;
    }

    static String formatColor(final int color) {
        return String.format(java.util.Locale.US, "%08x", color);
    }

    private static String usefulMessage(final Throwable error) {
        if (error == null) {
            return "unknown error";
        }
        final String message = error.getMessage();
        return message == null || message.isEmpty()
                ? error.getClass().getSimpleName() : message;
    }

    // A committed wallpaper buffer may still be animated by the system.
    // Decide readiness only before the operation; never rebase an Observation.
    static final class Baseline {
        private int anchor;
        private int matches;

        Baseline(int first) { anchor = first; }

        boolean sample(int color) {
            if (!withinCaptureTolerance(anchor, color)) {
                anchor = color;
                matches = 0;
            } else {
                matches++;
            }
            return ready();
        }

        boolean ready() { return matches >= 2; }
    }

    static final class Reference {
        final DisplayCaptureSource captureSource;
        final int x;
        final int y;
        final int color;

        Reference(
                final DisplayCaptureSource captureSource,
                final int x,
                final int y,
                final int color) {
            validatePoint(captureSource, x, y);
            this.captureSource = captureSource;
            this.x = x;
            this.y = y;
            this.color = color;
        }

        String commandArguments() {
            return captureSource.commandArgument() + " " + x + " " + y + " "
                    + formatColor(color);
        }

        static Reference parse(final String[] args, final int offset) {
            return new Reference(
                    DisplayCaptureSource.parse(args[offset]),
                    Integer.parseInt(args[offset + 1]),
                    Integer.parseInt(args[offset + 2]),
                    (int) Long.parseLong(args[offset + 3], 16));
        }
    }

    static final class Observation {
        private final Reference mReference;
        private final List<String> mSamples = new ArrayList<>();
        private boolean mChanged;
        private String mError = "";

        Observation(final Reference reference) {
            mReference = reference;
            mSamples.add("start:" + formatColor(reference.color));
        }

        void sample(final String stage, final int color) {
            if (!mError.isEmpty()) {
                return;
            }
            mSamples.add(stage + ":" + formatColor(color));
            mChanged |= !sameColor(mReference.color, color);
        }

        void sample(final String stage) {
            if (!mError.isEmpty()) {
                return;
            }
            try {
                final int color = DisplayPixelProbe.capturePixel(
                        mReference.captureSource,
                        mReference.x,
                        mReference.y);
                sample(stage, color);
            } catch (IOException error) {
                mError = usefulMessage(error);
            }
        }

        void recordError(final String error) {
            if (mError.isEmpty()) {
                mError = error == null ? "" : error;
            }
        }

        Result finish() {
            return new Result(mChanged, mSamples, mError);
        }
    }

    static final class Result {
        final boolean surfaceChanged;
        final List<String> samples;
        final String error;

        Result(
                final boolean surfaceChanged,
                final List<String> samples,
                final String error) {
            this.surfaceChanged = surfaceChanged;
            this.samples = Collections.unmodifiableList(
                    new ArrayList<>(samples));
            this.error = error == null ? "" : error;
        }
    }
}
