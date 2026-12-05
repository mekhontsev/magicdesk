package io.github.mekhontsev.magicdesk;

import java.util.regex.Pattern;

/** Record boundaries in the text emitted by SurfaceFlinger --layers. */
final class SurfaceLayerDump {
    static final String COMPOSITION = "Composition list (bottom to top)";
    static final String INPUT = "Input list";
    static final Pattern HEADER = Pattern.compile("^\\s*Layer \\[(\\d+)(?:\\s+[^\\]]*)?\\] (.*)");
    static final Pattern STACK = Pattern.compile("^LayerStack=(\\d+)\\s*$");

    private SurfaceLayerDump() {}

    static boolean isSectionBoundary(String line) {
        return !line.isEmpty() && !Character.isWhitespace(line.charAt(0))
                && !line.startsWith("Layer [") && !STACK.matcher(line).matches();
    }
}
