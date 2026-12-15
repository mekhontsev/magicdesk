package io.github.mekhontsev.magicdesk;

/** Last placement request for an external input target, not the visibility of an IME window. */
record KeyboardPlacement(int displayId, Policy requested, Integer observedCode, String error) {
    enum Policy {
        LOCAL(0), FALLBACK_DISPLAY(1), HIDE(2), UNKNOWN(-1);

        final int code;
        Policy(int code) { this.code = code; }

        static Policy request(boolean onAppDisplay) {
            return onAppDisplay ? LOCAL : FALLBACK_DISPLAY;
        }
    }

    enum Status { INACTIVE, APPLIED, DIFFERENT, UNKNOWN, FAILED }

    static final KeyboardPlacement INACTIVE = new KeyboardPlacement(-1, Policy.UNKNOWN, null, "");

    Policy observed() {
        if (observedCode == null) return Policy.UNKNOWN;
        for (Policy policy : Policy.values()) if (policy.code == observedCode) return policy;
        return Policy.UNKNOWN;
    }

    Status status() {
        if (displayId < 0) return Status.INACTIVE;
        if (!error.isEmpty()) return Status.FAILED;
        Policy actual = observed();
        if (actual == Policy.UNKNOWN) return Status.UNKNOWN;
        return actual == requested ? Status.APPLIED : Status.DIFFERENT;
    }
}
