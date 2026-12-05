package io.github.mekhontsev.magicdesk;

import java.util.Set;

/** Privileged-process admission snapshot; readers never query application state. */
final class ShellWorkspaceMembership {
    // The phone Desktop takes precedence; otherwise the lowest external display owns normalization.
    private volatile int mOwner = -1;

    void update(final Set<Integer> displays) {
        int owner = -1;
        for (int display : displays) {
            if (display >= 0 && (owner < 0 || display < owner)) owner = display;
        }
        mOwner = owner;
    }

    boolean hasPhoneDesktop() {
        return mOwner == 0;
    }

    boolean ownsPhoneNormalization(final int displayId) {
        return displayId > 0 && mOwner == displayId;
    }
}
