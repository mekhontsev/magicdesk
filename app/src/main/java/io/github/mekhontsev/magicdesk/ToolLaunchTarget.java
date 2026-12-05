package io.github.mekhontsev.magicdesk;

import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

/** Activity placement is independent of authorization and Desktop lifetime. */
final class ToolLaunchTarget {
    final int displayId;
    final boolean desktop;

    private ToolLaunchTarget(final int displayId, final boolean desktop) {
        this.displayId = displayId;
        this.desktop = desktop;
    }

    static ToolLaunchTarget resolve(final String placement, final int requestedDisplay,
            final Set<Integer> desktops) {
        return resolve(placement, requestedDisplay, desktops::contains, () -> desktops);
    }

    static ToolLaunchTarget resolve(final String placement, final int requestedDisplay,
            final IntPredicate hasWorkspace, final Supplier<Set<Integer>> workspaceIds) {
        if (requestedDisplay < -1) {
            throw new IllegalArgumentException("invalid display id");
        }
        switch (placement) {
            case "auto":
            case "desktop":
                final int display;
                final boolean managed;
                if (requestedDisplay >= 0) {
                    display = requestedDisplay;
                    managed = hasWorkspace.test(display);
                } else {
                    final Set<Integer> desktops = workspaceIds.get();
                    display = defaultDisplay(desktops);
                    managed = !desktops.isEmpty();
                }
                if (!managed && "desktop".equals(placement)) {
                    throw new IllegalStateException("no desktop session on the requested display");
                }
                return new ToolLaunchTarget(display, managed);
            case "phone":
                if (requestedDisplay > 0) {
                    throw new IllegalArgumentException("phone placement requires display 0");
                }
                return new ToolLaunchTarget(0, false);
            case "display":
                return display(requestedDisplay);
            default:
                throw new IllegalArgumentException("unknown tool placement: " + placement);
        }
    }

    static ToolLaunchTarget display(final int displayId) {
        if (displayId < 0) throw new IllegalArgumentException("display placement requires displayId");
        return new ToolLaunchTarget(displayId, false);
    }

    private static int defaultDisplay(final Set<Integer> desktops) {
        if (desktops.size() > 1) {
            throw new IllegalStateException("several Desktops are running; specify displayId");
        }
        return desktops.isEmpty() ? 0 : desktops.iterator().next();
    }

    void requireCurrent(final IntPredicate hasWorkspace) {
        if (desktop && !hasWorkspace.test(displayId)) {
            throw new IllegalStateException("the selected Desktop is no longer running");
        }
    }
}
