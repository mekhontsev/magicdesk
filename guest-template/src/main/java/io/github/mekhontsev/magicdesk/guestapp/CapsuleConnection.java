package io.github.mekhontsev.magicdesk.guestapp;

/** Main-thread admission of one host connection. A grant cannot change a running process's bindings. */
enum CapsuleConnection {
    NONE, REQUESTING, OFFERED, REPLACING, NEXT, ATTACHED;

    CapsuleConnection accepted(boolean running) {
        if (this != REQUESTING) throw new IllegalStateException("No pending connection");
        return running ? OFFERED : NEXT;
    }

    CapsuleConnection ended(boolean sessionBound) {
        return switch (this) {
            case REPLACING -> NEXT;
            case ATTACHED -> sessionBound ? NONE : NEXT;
            case OFFERED -> NONE;
            default -> this;
        };
    }

    boolean canStart() { return this == NONE || this == NEXT; }
    boolean granted() { return this != NONE && this != REQUESTING; }
}
