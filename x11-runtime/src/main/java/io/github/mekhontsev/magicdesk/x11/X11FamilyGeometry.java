package io.github.mekhontsev.magicdesk.x11;

import java.util.ArrayList;
import java.util.List;

/** Dependent paint/input in the owning client's coordinates. */
public record X11FamilyGeometry(int width, int height, X11ShellSurface.Rect paint,
        boolean inputComplete, List<X11ShellSurface.Rect> input) {
    private static final int MAX_INPUT_RECTS = 128;

    public X11FamilyGeometry {
        if (width < 0 || height < 0 || paint == null)
            throw new IllegalArgumentException("Invalid X11 family geometry");
        input = inputRegion(inputComplete, input);
    }

    static List<X11ShellSurface.Rect> inputRegion(boolean complete, List<X11ShellSurface.Rect> input) {
        if (input.size() > MAX_INPUT_RECTS) throw new IllegalArgumentException("Oversized X11 input region");
        var region = List.copyOf(input);
        if (!complete && !region.isEmpty()) throw new IllegalArgumentException("Partial X11 input region");
        return region;
    }

    static List<X11ShellSurface.Rect> decodeInput(int[] fields, int start) {
        int length = fields.length - start;
        if (length < 0 || length % 4 != 0 || length > 4 * MAX_INPUT_RECTS)
            throw new IllegalArgumentException("Invalid native X11 input region");
        var input = new ArrayList<X11ShellSurface.Rect>(length / 4);
        for (int i = start; i < fields.length; i += 4)
            input.add(new X11ShellSurface.Rect(fields[i], fields[i+1], fields[i+2], fields[i+3]));
        return input;
    }

    static X11FamilyGeometry decode(int[] fields) {
        var input = decodeInput(fields, 7);
        return new X11FamilyGeometry(fields[0], fields[1],
                new X11ShellSurface.Rect(fields[3], fields[4], fields[5], fields[6]), fields[2] != 0, input);
    }
}
