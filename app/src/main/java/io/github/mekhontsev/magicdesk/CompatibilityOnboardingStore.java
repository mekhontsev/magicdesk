package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/** Manual compatibility observations tied to one exact firmware fingerprint. */
final class CompatibilityOnboardingStore {
    private static final String PREFS = "magicdesk_compatibility_onboarding";
    private static final String KEY_FINGERPRINT = "fingerprint";
    private static final String KEY_TARGET = "target";

    enum Target {
        PHONE,
        SIMULATED,
        WIRED,
        WIRELESS
    }

    enum State {
        NOT_TESTED,
        PASS,
        FAIL,
        UNAVAILABLE
    }

    enum Check {
        DESKTOP_START("desktop-start", R.string.onboarding_check_desktop_start),
        WINDOW_MOVE_RESIZE(
                "window-move-resize", R.string.onboarding_check_window_move_resize),
        FULLSCREEN_RESTORE(
                "fullscreen-restore", R.string.onboarding_check_fullscreen_restore),
        PHYSICAL_INPUT("physical-input", R.string.onboarding_check_physical_input),
        CAPTURE("capture", R.string.onboarding_check_capture),
        CLOSE_RESTORE("close-restore", R.string.onboarding_check_close_restore),
        HOME_ROLE("home-role", R.string.onboarding_check_home_role),
        OUTPUT_CONFIGURATION(
                "output-configuration", R.string.onboarding_check_output_configuration);

        final String wireName;
        final int labelResId;

        Check(final String wireName, final int labelResId) {
            this.wireName = wireName;
            this.labelResId = labelResId;
        }
    }

    static final class Record {
        final String fingerprint;
        final Target target;
        final Map<Check, State> states;

        Record(
                final String fingerprint,
                final Target target,
                final Map<Check, State> states) {
            this.fingerprint = fingerprint;
            this.target = target;
            this.states = Map.copyOf(states);
        }
    }

    private CompatibilityOnboardingStore() {
    }

    static Snapshot snapshot(Context context, String fingerprint) {
        return new Snapshot(fingerprint, preferences(context).getAll());
    }

    static final class Snapshot {
        final Target target;
        private final EnumMap<Target, Record> records = new EnumMap<>(Target.class);

        Snapshot(String fingerprint, Map<String, ?> saved) {
            Map<String, ?> values = fingerprint.equals(saved.get(KEY_FINGERPRINT)) ? saved : Map.of();
            target = parse(Target.class, values.get(KEY_TARGET), Target.PHONE);
            for (Target destination : Target.values()) {
                var states = new EnumMap<Check, State>(Check.class);
                for (Check check : Check.values())
                    states.put(check, parse(State.class, values.get(stateKey(destination, check)), State.NOT_TESTED));
                records.put(destination, new Record(fingerprint, destination, states));
            }
        }

        Record record(Target requested) {
            return records.get(requested);
        }

        void appendReport(final StringBuilder report) {
            report.append("## Compatibility onboarding\n");
            for (final Target target : Target.values()) {
                final Record record = record(target);
                report.append("Target: ")
                        .append(target.name().toLowerCase(Locale.ROOT))
                        .append('\n');
                for (final Check check : Check.values()) {
                    report.append(record.states.get(check).name())
                            .append(" [").append(check.wireName).append("]\n");
                }
            }
            report.append('\n');
        }

        JSONObject toJson() throws JSONException {
            final JSONArray targets = new JSONArray();
            for (final Target target : Target.values()) {
                final Record record = record(target);
                final JSONArray checks = new JSONArray();
                for (final Check check : Check.values()) {
                    checks.put(new JSONObject()
                            .put("id", check.wireName)
                            .put("state", record.states.get(check).name()
                                    .toLowerCase(Locale.ROOT)));
                }
                targets.put(new JSONObject()
                        .put("id", target.name().toLowerCase(Locale.ROOT))
                        .put("checks", checks));
            }
            return new JSONObject()
                    .put("selectedTarget", target.name()
                            .toLowerCase(Locale.ROOT))
                    .put("targets", targets);
        }
    }

    static void save(final Context context, final Record record) {
        final SharedPreferences preferences = preferences(context);
        final SharedPreferences.Editor editor = preferences.edit();
        if (!record.fingerprint.equals(preferences.getAll().get(KEY_FINGERPRINT))) {
            editor.clear();
        }
        editor
                .putString(KEY_FINGERPRINT, record.fingerprint)
                .putString(KEY_TARGET, record.target.name());
        for (final Check check : Check.values()) {
            editor.putString(
                    stateKey(record.target, check),
                    record.states.getOrDefault(check, State.NOT_TESTED).name());
        }
        editor.apply();
    }

    private static SharedPreferences preferences(final Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String stateKey(final Target target, final Check check) {
        return "state." + target.name() + '.' + check.name();
    }

    private static <T extends Enum<T>> T parse(
            final Class<T> type,
            final Object value,
            final T fallback) {
        try {
            return value instanceof String name ? Enum.valueOf(type, name) : fallback;
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }
}
