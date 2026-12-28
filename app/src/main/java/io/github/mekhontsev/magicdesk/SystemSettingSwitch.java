package io.github.mekhontsev.magicdesk;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

import java.io.IOException;

/** Persistent, profile-scoped switches. Their lifetimes are independent of Desktop startup. */
final class SystemSettingSwitch implements TemporarySetting.Access<SystemSettingSwitch.Value> {
    enum Key {
        IME("show_ime_with_hard_keyboard", true),
        MIRROR("mirror_built_in_display", true),
        BRIGHTNESS(Settings.System.SCREEN_BRIGHTNESS_MODE, false);

        final String name;
        final boolean secure;

        Key(String name, boolean secure) {
            this.name = name;
            this.secure = secure;
        }
    }

    enum Value {
        ABSENT, OFF, ON;

        static Value parse(String raw) throws IOException {
            if (raw == null) return ABSENT;
            return switch (raw) {
                case "0" -> OFF;
                case "1" -> ON;
                default -> throw new IOException("Unknown Android switch value: " + raw);
            };
        }
    }

    private static SystemSettingSwitch keyboard, brightness;
    private final ContentResolver resolver;
    private final Key key;
    private final UiSubscriptions observation = new UiSubscriptions();
    private final TemporarySetting<Value> setting;

    static void initialize(Context context) {
        keyboard = new SystemSettingSwitch(context, Key.IME);
        brightness = new SystemSettingSwitch(context, Key.BRIGHTNESS);
        ShellAccess.addStateListener(state -> {
            if (state.isReady()) TaskCommandQueue.execute(() -> {
                keyboard.recover();
                brightness.recover();
            });
        });
    }

    static TemporarySetting<Value> keyboard() { return keyboard.setting; }
    static TemporarySetting<Value> brightness() { return brightness.setting; }

    private SystemSettingSwitch(Context context, Key key) {
        this.resolver = context.getContentResolver();
        this.key = key;
        setting = new TemporarySetting<>(this, new SettingJournal<>(context, "temporary_" + key.name, Value.class));
    }

    private void recover() {
        try {
            setting.recover();
        } catch (IOException | RuntimeException error) {
            CompatibilityDiagnostics.record("SETTING-RESTORE-001", "Could not restore " + key,
                    ShellAccess.usefulMessage(error), error);
        }
    }

    @Override public Value read() throws IOException {
        if (key.secure) return ShellAccess.readSystemSwitch(key);
        int mode = Settings.System.getInt(resolver, key.name, -1);
        return Value.parse(Integer.toString(mode));
    }

    @Override public void write(Value value) throws IOException {
        ShellAccess.writeSystemSwitch(key, value);
    }

    @Override public void setObserving(boolean enabled) {
        if (!enabled) {
            observation.stop();
            return;
        }
        observation.start(scope -> scope.observeOn(resolver,
                event -> TaskCommandQueue.execute(() -> {
                    synchronized (setting) { event.run(); }
                }), this::changed, key.secure ? Settings.Secure.getUriFor(key.name) : Settings.System.getUriFor(key.name)));
    }

    private void changed() {
        try {
            setting.systemChanged();
        } catch (IOException | RuntimeException error) {
            CompatibilityDiagnostics.record("SETTING-OBSERVE-001", "Could not observe " + key,
                    ShellAccess.usefulMessage(error), error);
        }
    }
}
