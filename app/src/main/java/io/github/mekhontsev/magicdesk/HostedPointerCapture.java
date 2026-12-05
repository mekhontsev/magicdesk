package io.github.mekhontsev.magicdesk;

/** Android capture belongs to the View; each guest acknowledgement belongs to one output request. */
final class HostedPointerCapture {
    interface Host {
        void request();
        void release();
        boolean captured();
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
        if (current == null || current.submitted) return;
        if (!eligible) { end(false); return; }
        // Android reports the View's state, not a guest serial. Do not assign
        // the old capture's pending loss notification to the new request.
        if (releasing && host.captured()) return;
        releasing = false;
        current.submitted = true;
        try { host.request(); }
        catch (RuntimeException | Error failure) {
            if (request == current) {
                try { cancel(); }
                catch (RuntimeException | Error cleanup) { ResourceCleanup.combine(failure, cleanup); }
            }
            throw failure;
        }
    }

    void eligible(boolean value) {
        eligible = value;
        if (!value) cancel();
    }

    void changed(boolean captured) {
        if (!captured) {
            if (releasing) { releasing = false; submit(); }
            else end(false);
            return;
        }
        if (releasing) return;
        if (request == null || !request.submitted) { releasing = true; host.release(); return; }
        if (!request.active) {
            request.active = true;
            request.owner.pointerCapture(request.serial, true);
        }
    }

    long serial() { return request != null && request.active ? request.serial : 0; }

    void cancel() { end(true); }

    private void end(boolean releaseHost) {
        Request old = request;
        request = null;
        if (old == null) return;
        if (releaseHost && old.submitted) {
            releasing |= old.active;
            try { host.release(); }
            catch (RuntimeException | Error failure) {
                // No release acknowledgement is guaranteed after a host error.
                releasing = false;
                try { old.owner.pointerCapture(old.serial, false); }
                catch (RuntimeException | Error cleanup) { ResourceCleanup.combine(failure, cleanup); }
                throw failure;
            }
        }
        old.owner.pointerCapture(old.serial, false);
    }
}
