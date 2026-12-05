package io.github.mekhontsev.magicdesk;

import java.util.LinkedHashMap;
import java.util.Map;

/** One logical X screen follows its most recently focused Android host. */
final class X11Density {
    private static final class Host {
        double scale;
        long focusOrder;
    }

    private final Map<Object, Host> hosts = new LinkedHashMap<>();
    private Host owner;
    private long focusOrder;
    private double scale;

    X11Density(double scale) {
        resolve(scale, 100);
        this.scale = scale;
    }

    boolean update(Object host, double scale, boolean focused) {
        resolve(scale, 100);
        Host state = hosts.computeIfAbsent(host, ignored -> new Host());
        state.scale = scale;
        if (owner == null || (focused && owner != state)) {
            owner = state;
            state.focusOrder = ++focusOrder;
        }
        return owner == state && selectScale(scale);
    }

    boolean release(Object host) {
        Host removed = hosts.remove(host);
        if (removed == null || removed != owner) return false;
        owner = null;
        for (Host candidate : hosts.values())
            if (owner == null || candidate.focusOrder >= owner.focusOrder) owner = candidate;
        return owner != null && selectScale(owner.scale);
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
