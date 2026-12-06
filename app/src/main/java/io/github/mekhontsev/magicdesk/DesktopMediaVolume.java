package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.IntentFilter;
import android.media.AudioManager;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Consumer;

/** Main-thread media stream shared by the tray and Quick Controls on this workspace. */
final class DesktopMediaVolume {
    record Level(int value, int max, boolean muted) {}
    private static final int STREAM = AudioManager.STREAM_MUSIC;
    private final Context context;
    private final AudioManager audio;
    private final UiSubscriptions changes = new UiSubscriptions();
    private final LinkedHashSet<Consumer<Level>> listeners = new LinkedHashSet<>();

    DesktopMediaVolume(Context context) {
        this.context = context;
        audio = context.getSystemService(AudioManager.class);
    }

    Level read() {
        return audio == null ? null : new Level(audio.getStreamVolume(STREAM),
                audio.getStreamMaxVolume(STREAM), audio.isStreamMute(STREAM));
    }

    void observe(UiSubscriptions.Scope scope, Consumer<Level> listener) {
        scope.acquire(() -> {
            if (audio != null) changes.start(s -> {
                var actions = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
                actions.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
                s.receive(context, actions, intent -> {
                    if (intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", STREAM) != STREAM) return;
                    Level level = read();
                    for (var next : List.copyOf(listeners)) next.accept(level);
                });
            });
            listeners.add(listener);
        }, () -> {
            listeners.remove(listener);
            if (listeners.isEmpty()) changes.stop();
        });
        if (scope.isActive()) listener.accept(read());
    }

    void set(int value) {
        if (audio != null) audio.setStreamVolume(STREAM, value, 0);
    }

    void adjust(int direction) {
        if (audio != null) audio.adjustStreamVolume(STREAM, direction, 0);
    }
}
