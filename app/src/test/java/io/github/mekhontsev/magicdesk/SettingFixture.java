package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class SettingFixture<T> implements TemporarySetting.Access<T> {
    T current;
    SettingChange<T> record;
    final List<T> writes = new ArrayList<>();
    boolean observing, stopFails, failAfterWrite;
    int reads;

    SettingFixture(T initial) { current = initial; }

    TemporarySetting<T> open() {
        return new TemporarySetting<>(this, new TemporarySetting.Storage<T>() {
            public SettingChange<T> read() { return record; }
            public void write(SettingChange<T> value) { record = value; }
        });
    }

    @Override public T read() { reads++; return current; }
    @Override public void write(T value) throws IOException {
        if (record == null) throw new AssertionError("write not journaled");
        writes.add(value);
        current = value;
        if (failAfterWrite) throw new IOException("lost reply");
    }

    @Override public void setObserving(boolean enabled) {
        observing = enabled;
        if (!enabled && stopFails) throw new IllegalStateException("unregister failed");
    }
}
