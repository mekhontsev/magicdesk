package io.github.mekhontsev.magicdesk;

/** Android capture belongs to the View; each guest acknowledgement belongs to one output request. */
final class HostedPointerCapture {
    interface Host {
        void request();
        void release();
        boolean captured();
        void captureActive(boolean active);
    }

    private static final class Request {
        final HostedSurfaceOutput owner;
        final long serial;
        boolean submitted, active;
        Request(HostedSurfaceOutput owner, long serial) { this.owner = owner; this.serial = serial; }
    }

    private final Host host;
    private HostedSurfaceOutput output;
    private Request request;
    private long binding;
    private boolean eligible, releasing;

    HostedPointerCapture(Host host) { this.host = host; }

    void bind(HostedSurfaceOutput next) {
        long generation = ++binding;
        if (output != null) output.captureListener(null);
        output = null;
        cancel();
        if (generation != binding) return;
        output = next;
        if (next != null) next.captureListener(serial -> {
            if (binding != generation || (request == null ? 0 : request.serial) == serial) return;
            cancel();
            if (serial == 0 || binding != generation || request != null) return;
            request = new Request(next, serial);
            submit();
        });
    }

    private void submit() {
        Request current = request;
        // A guest can ask before the first viewport or window focus. Keep its
        // serial until the host is ready, the guest withdraws it or we unbind.
        if (!eligible || current == null || current.submitted) return;
        // Android reports the View's state, not a guest serial. Do not assign
        // the old capture's pending loss notification to the new request.
        if (releasing && host.captured()) return;
        releasing = false;
        current.submitted = true;
        try { host.request(); }
        catch (RuntimeException | Error failure) {
            if (request == current) ResourceCleanup.rollback(failure, this::cancel);
            throw failure;
        }
    }

    void eligible(boolean value) {
        if (eligible == value) return;
        eligible = value;
        if (value) submit();
        else cancel();
    }

    void changed(boolean captured) {
        if (!captured) {
            if (releasing) { releasing = false; submit(); }
            else if (request != null && request.submitted) end(false);
            return;
        }
        if (releasing) return;
        Request current = request;
        if (current == null || !current.submitted) { releasing = true; releaseHost(); return; }
        if (current.active) return;
        current.active = true;
        try {
            host.captureActive(true);
            // Releasing held buttons can synchronously retire this output.
            if (request == current) current.owner.pointerCapture(current.serial, true);
        } catch (RuntimeException | Error failure) {
            if (request == current) ResourceCleanup.rollback(failure, this::cancel);
            throw failure;
        }
    }

    long serial() { return request != null && request.active ? request.serial : 0; }

    void cancel() { end(true); }

    private void end(boolean release) {
        Request old = request;
        request = null;
        if (old == null) return;
        if (release && old.active) releasing = true;
        ResourceCleanup.run(
                () -> { if (old.active) host.captureActive(false); },
                () -> { if (release && old.submitted) releaseHost(); },
                () -> old.owner.pointerCapture(old.serial, false));
    }

    private void releaseHost() {
        try { host.release(); }
        catch (RuntimeException | Error failure) {
            // No release acknowledgement is guaranteed after a host error.
            releasing = false;
            throw failure;
        }
    }
}
