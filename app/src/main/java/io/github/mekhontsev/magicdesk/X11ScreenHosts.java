package io.github.mekhontsev.magicdesk;

import java.util.LinkedHashMap;
import java.util.Map;

/** One logical X screen follows its most recently focused Android host. */
final class X11ScreenHosts {
    private static final class Host {
        double scale;
        int displayId;
        long focusOrder;
    }

    private final Map<Object, Host> hosts = new LinkedHashMap<>();
    private Host owner;
    private long focusOrder;
    private double scale;

    X11ScreenHosts(double scale) {
        resolve(scale, 100);
        this.scale = scale;
    }

    int displayId() { return owner == null ? -1 : owner.displayId; }

    boolean update(Object host, double scale, int displayId, boolean focused) {
        resolve(scale, 100);
        int previousDisplay = displayId();
        Host state = hosts.computeIfAbsent(host, ignored -> new Host());
        state.scale = scale;
        state.displayId = displayId;
        if (owner == null || (focused && owner != state)) {
            owner = state;
            state.focusOrder = ++focusOrder;
        }
        if (owner != state) return false;
        return selectScale(scale) || previousDisplay != displayId;
    }

    boolean release(Object host) {
        Host removed = hosts.remove(host);
        if (removed == null || removed != owner) return false;
        owner = null;
        for (Host candidate : hosts.values())
            if (owner == null || candidate.focusOrder >= owner.focusOrder) owner = candidate;
        boolean scaleChanged = owner != null && selectScale(owner.scale);
        return scaleChanged || removed.displayId != displayId();
    }

    private boolean selectScale(double next) {
        if (scale == next) return false;
        scale = next;
        return true;
    }

    int resolve(int scalePercent) { return resolve(scale, scalePercent); }

    static int resolve(double scale, int scalePercent) {
        return (int) Math.round(96 * HostedUiScale.adjust(scale, scalePercent));
    }
}
