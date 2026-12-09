package io.github.mekhontsev.magicdesk;

import java.util.Objects;

/**
 * MagicDesk's frame of Desktop windows: the height of its title bar, the width of the border that
 * shows the window's shadow and resizes it, the rounding of its top corners, where the title and
 * the window controls sit, and the paint of the active window's title bar and of the others.
 * Density-independent; Desktop sends the title bar and border to the shell in pixels.
 */
public record ShellWindowFrame(int titleHeightDp, int borderDp, int radiusDp,
        ShellAppearance.Alignment title, Side controls, Paint active, Paint inactive) {
    /** The side of the title bar that holds the minimize, maximize and close controls. */
    public enum Side { START, END }

    /** A title bar's fill and the color of its title and controls, as palette roles. */
    public record Paint(UiColor fill, UiColor content) {
        public Paint {
            Objects.requireNonNull(fill);
            Objects.requireNonNull(content);
        }
    }

    public ShellWindowFrame {
        ShellAppearance.range(titleHeightDp, 28, 56, "window title height");
        ShellAppearance.range(borderDp, 4, 16, "window border");
        ShellAppearance.range(radiusDp, 0, 16, "window radius");
        Objects.requireNonNull(title);
        Objects.requireNonNull(controls);
        Objects.requireNonNull(active);
        Objects.requireNonNull(inactive);
    }

    public static ShellWindowFrame defaults() {
        return new ShellWindowFrame(36, 8, 0, ShellAppearance.Alignment.START, Side.END,
                new Paint(UiColor.SURFACE_HIGH, UiColor.TEXT), new Paint(UiColor.SURFACE_LOW, UiColor.MUTED));
    }

    /** The paint of an active window's title bar, or of another window's. */
    public Paint paint(final boolean activeWindow) {
        return activeWindow ? active : inactive;
    }
}
