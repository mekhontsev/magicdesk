package io.github.mekhontsev.magicdesk;

import java.util.Set;

/** A firmware geometry adapter replaces no other Android services or provisioning. */
public abstract class WindowGeometryExtension implements PlatformExtension, PlatformWindowingDriver {
    protected abstract boolean canReadTaskScale();

    @Override public final PlatformMatch match(PlatformDevice device) {
        return device != null && device.sdkInt >= 34 && canReadTaskScale()
                ? PlatformMatch.matched(geometryDiagnostic())
                : PlatformMatch.unavailable("scaled-window task API unavailable");
    }

    @Override public final Set<PlatformComponent> components() { return Set.of(PlatformComponent.WINDOWING); }
    @Override public final String componentEvidence(PlatformComponent component) {
        return component == PlatformComponent.WINDOWING ? geometryDiagnostic() : "";
    }
    @Override public final PlatformFeatures extendFeatures(PlatformFeatures baseline) { return baseline; }
    @Override public final PlatformWindowingDriver windowing() { return this; }
    @Override public final String restrictionsPropertyKey() { return null; }
    @Override public final String roundedCornersPropertyKey() { return null; }
    @Override public final boolean configure(boolean restrictions, boolean corners) { return false; }
    @Override public final void restoreDefaults() { }
}
