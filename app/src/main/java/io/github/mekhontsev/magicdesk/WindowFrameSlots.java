package io.github.mekhontsev.magicdesk;

/** One consumer owns each outstanding slot until its compositor releases it. */
final class WindowFrameSlots {
    private final int generation;
    private int available = 0b111;

    WindowFrameSlots(int generation) {
        if (generation <= 0) throw new IllegalArgumentException("Invalid window generation");
        this.generation = generation;
    }

    int take() {
        if (available == 0) return -1;
        int slot = Integer.numberOfTrailingZeros(available);
        available &= available - 1;
        return slot;
    }

    boolean release(int pool, int slot) {
        if (pool != generation) return false;
        if (slot < 0 || slot >= 3 || (available & (1 << slot)) != 0)
            throw new IllegalArgumentException("Frame slot is not in use");
        available |= 1 << slot;
        return true;
    }
}
