package io.github.mekhontsev.magicdesk;

import java.io.IOException;

/** Android rejected Activity placement, as distinct from a missing display or failed transport. */
final class DisplayActivityDeniedException extends IOException {
    DisplayActivityDeniedException(String message) { super(message); }
    DisplayActivityDeniedException(SecurityException cause) { super(cause.getMessage(), cause); }
}
