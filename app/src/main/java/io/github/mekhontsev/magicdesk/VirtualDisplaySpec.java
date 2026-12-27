package io.github.mekhontsev.magicdesk;

/** Creation parameters; runtime display IDs are never preferences. */
final class VirtualDisplaySpec {
    static final int DEFAULT_WIDTH = 1920;
    static final int DEFAULT_HEIGHT = 1080;
    static final int DEFAULT_DPI = 160;
    private static final int MIN_DPI = 80, MAX_DPI = 640;
    final int width;
    final int height;
    final int densityDpi;
    final boolean protectedContent;
    final boolean alwaysUnlocked;
    final String originProfileKey;

    VirtualDisplaySpec(final int width, final int height, final int densityDpi) {
        this(width, height, densityDpi, false);
    }

    VirtualDisplaySpec(final int width, final int height, final int densityDpi,
            final boolean protectedContent) {
        this(width, height, densityDpi, protectedContent, false, "");
    }

    private VirtualDisplaySpec(final int width, final int height, final int densityDpi,
            final boolean protectedContent, final boolean alwaysUnlocked, final String originProfileKey) {
        if (width < 320 || height < 320 || width > 8192 || height > 8192
                || (long) width * height > 33_554_432L
                || densityDpi < MIN_DPI || densityDpi > MAX_DPI) {
            throw new IllegalArgumentException("invalid virtual display size or density");
        }
        this.width = width;
        this.height = height;
        this.densityDpi = densityDpi;
        this.protectedContent = protectedContent;
        this.alwaysUnlocked = alwaysUnlocked;
        this.originProfileKey = originProfileKey;
    }

    VirtualDisplaySpec withOrigin(final String profileKey) {
        return new VirtualDisplaySpec(width, height, densityDpi, protectedContent, alwaysUnlocked,
                java.util.Objects.requireNonNull(profileKey));
    }

    VirtualDisplaySpec withAlwaysUnlocked(final boolean enabled) {
        return new VirtualDisplaySpec(width, height, densityDpi, protectedContent, enabled, originProfileKey);
    }

    VirtualDisplaySpec withScaledDensity(int dpi) {
        int bounded = Math.max(MIN_DPI, Math.min(MAX_DPI, dpi));
        return bounded == densityDpi ? this : new VirtualDisplaySpec(
                width, height, bounded, protectedContent, alwaysUnlocked, originProfileKey);
    }

    void requireOverlayCompatible() {
        if (alwaysUnlocked) {
            throw new IllegalArgumentException("always-unlocked requires an owned virtual display, not overlay preview");
        }
        if (protectedContent) {
            throw new IllegalArgumentException("protected content requires an owned virtual display, not overlay preview");
        }
        // OverlayDisplayAdapter limits preview displays more tightly than VirtualDisplay.
        if (width > 4096 || height > 4096 || densityDpi < 120) {
            throw new IllegalArgumentException("phone preview requires size <= 4096 and density >= 120");
        }
    }
}
