package io.github.mekhontsev.magicdesk;

/** Until a replacement is confirmed, either of our writes may still be effective. */
record SettingChange<T>(T previous, T applied, T unconfirmedFrom) {
    SettingChange(T previous, T applied) { this(previous, applied, null); }

    static <T> SettingChange<T> begin(SettingChange<T> prior, T current, T desired) {
        if (prior != null && prior.owns(current)) {
            return new SettingChange<>(prior.previous(), desired, current);
        }
        return new SettingChange<>(current, desired);
    }

    boolean owns(T current) {
        return !current.equals(previous) && (current.equals(applied) || current.equals(unconfirmedFrom));
    }

    SettingChange<T> confirmed() {
        if (previous.equals(applied)) return null;
        return unconfirmedFrom == null ? this : new SettingChange<>(previous, applied);
    }
}
