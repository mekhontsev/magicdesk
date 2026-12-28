package io.github.mekhontsev.magicdesk;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class DesktopStateStore {
    static final int FORMAT = 2;

    private static final String TAG = "MagicDeskState";
    private static final Object LOCK = new Object();
    private static final Storage SHELL_STORAGE = new Storage() {
        @Override
        public String read() throws IOException {
            return ShellAccess.readDesktopState();
        }

        @Override
        public void write(final String encoded) throws IOException {
            ShellAccess.writeDesktopState(encoded);
        }
    };

    private static State sState;
    private static String sEncoded;
    // External JSON may be valid but have a different order or omit defaults.
    private static String sCanonical;
    private static Storage sStorage = SHELL_STORAGE;
    record Publication(long external, long pins, long placements) {}
    private static volatile Publication sPublication = new Publication(0, 0, 0);

    private DesktopStateStore() {
    }

    interface Mutation {
        void apply(State state);
    }

    interface Storage {
        String read() throws IOException;

        void write(String encoded) throws IOException;
    }

    private static <T> T read(final java.util.function.Function<State, T> projection, final T unavailableValue) {
        synchronized (LOCK) {
            try {
                ensureLoadedLocked();
                return projection.apply(sState);
            } catch (IOException error) {
                report("Could not load desktop state", error);
                return unavailableValue;
            }
        }
    }

    static List<AppReference> pins() { return read(s -> new ArrayList<>(s.taskbarApps), List.of()); }
    static boolean isPinned(AppReference app) { return read(s -> s.taskbarApps.contains(app), false); }
    static Map<String, SavedWindowLayout> layouts() { return read(s -> Map.copyOf(s.layouts), Map.of()); }
    static Map<String, GlobalDesktopPlacement> placements() {
        return read(s -> new LinkedHashMap<>(s.desktopPlacements), Map.of());
    }
    static AppWindowState window(AppWindowKey key) {
        return read(s -> {
            AppWindowState own = s.appWindows.get(key);
            if (key.workspace().isEmpty() || (own != null && own.mode != null && own.windowBounds != null)) return own;
            return AppWindowStateStore.overlay(s.appWindows.get(new AppWindowKey(key.app(), "")), own);
        }, null);
    }
    static AppPresentationProfile presentation(AppIdentity app) { return read(s -> s.appPresentations.get(app), null); }
    static Map<AppIdentity, AppPresentationProfile> presentations() {
        return read(s -> Collections.unmodifiableMap(new LinkedHashMap<>(s.appPresentations)), Map.of());
    }
    static DisplayProfileStore.Profile displayProfile(String key) {
        return read(s -> DisplayProfileStore.copy(s.displayProfiles.get(key)), null);
    }
    static MagicDeskSettings.Values settings() {
        MagicDeskSettings.Values settings = read(s -> s.settings.copy(), null);
        return settings == null ? MagicDeskSettings.Values.defaults() : settings;
    }

    static void load() throws IOException {
        synchronized (LOCK) {
            ensureLoadedLocked();
        }
    }

    static boolean update(final Mutation mutation) {
        synchronized (LOCK) {
            try {
                ensureLoadedLocked();
                // Never mutate published state before persistence succeeds.
                // A failed mutation, encoding, or write simply discards this copy.
                final State updated = snapshotLocked();
                mutation.apply(updated);
                final String encoded = toJson(updated).toString();
                if (sCanonical == null) sCanonical = encode(sState);
                if (encoded.equals(sCanonical)) {
                    return true;
                }
                sStorage.write(encoded);
                boolean pins = !updated.taskbarApps.equals(sState.taskbarApps);
                boolean placements = !updated.desktopPlacements.equals(sState.desktopPlacements);
                sState = updated;
                sEncoded = encoded;
                sCanonical = encoded;
                if (pins || placements) {
                    final Publication last = sPublication;
                    sPublication = new Publication(last.external, last.pins + (pins ? 1 : 0),
                            last.placements + (placements ? 1 : 0));
                }
                return true;
            } catch (IOException | JSONException | RuntimeException error) {
                report("Could not save desktop state", error);
                return false;
            }
        }
    }

    static Publication publication() { return sPublication; }

    static Publication reload() {
        synchronized (LOCK) {
            try {
                // Reading and publication share the write lock. Posting a raw
                // file snapshot to UI would let it overwrite a newer local save.
                final String encoded = sStorage.read();
                if (Objects.equals(encoded, sEncoded)) {
                    return sPublication;
                }
                sState = decode(encoded);
                sEncoded = encoded;
                sCanonical = null;
                final Publication last = sPublication;
                sPublication = new Publication(last.external + 1, last.pins, last.placements);
            } catch (IOException | JSONException | RuntimeException error) {
                report("Could not reload desktop state", error);
            }
            return sPublication;
        }
    }

    static State decode(final String encoded) throws JSONException {
        if (encoded == null || encoded.trim().isEmpty()) {
            return new State();
        }
        final JSONObject root = new JSONObject(encoded);
        if (root.getInt("format") != FORMAT) {
            throw new JSONException("unsupported desktop state format");
        }
        final State state = new State();
        readAppReferences(root.optJSONArray("taskbar"), state.taskbarApps);
        final JSONObject layouts = root.optJSONObject("windowLayouts");
        if (layouts != null) {
            for (var names = layouts.keys(); names.hasNext();) {
                String name = names.next();
                JSONObject windows = layouts.optJSONObject(name);
                if (name.trim().isEmpty() || windows == null) continue;
                var entries = new LinkedHashMap<AppReference, RelativeWindowBounds>();
                for (var keys = windows.keys(); keys.hasNext();) {
                    String key = keys.next();
                    var bounds = readBounds(windows.optJSONArray(key));
                    if (bounds == null) continue;
                    try {
                        var app = AppReference.fromPersistentKey(key).windowStateKey();
                        if (app != null) entries.put(app, bounds);
                    } catch (IllegalArgumentException ignored) { }
                }
                if (!entries.isEmpty()) state.layouts.put(name, new SavedWindowLayout(entries));
            }
        }
        readDesktopPlacements(
                root.optJSONObject("desktopPlacements"),
                state.desktopPlacements);
        readAppWindows(
                root.optJSONObject("appWindows"), state.appWindows);
        readAppPresentations(
                root.optJSONObject("appPresentations"),
                state.appPresentations);
        state.settings = MagicDeskSettings.Values.fromJson(
                root.optJSONObject("settings"));

        final JSONObject profiles = root.optJSONObject("displayProfiles");
        if (profiles != null) {
            final java.util.Iterator<String> keys = profiles.keys();
            while (keys.hasNext()) {
                final String key = keys.next();
                final JSONObject value = profiles.optJSONObject(key);
                final DisplayProfileStore.Profile profile =
                        profileFromJson(value);
                if (profile != null && key.equals(profile.key)) {
                    state.displayProfiles.put(key, profile);
                }
            }
        }

        return state;
    }

    static String encode(final State state) throws JSONException {
        return toJson(state).toString();
    }

    private static void ensureLoadedLocked() throws IOException {
        if (sState != null) {
            return;
        }
        final String encoded = sStorage.read();
        try {
            final State state = decode(encoded);
            sEncoded = encoded;
            sState = state;
        } catch (JSONException | RuntimeException error) {
            report("Desktop state is invalid; using defaults", error);
            sState = new State();
            sEncoded = null;
        }
    }

    private static State snapshotLocked() {
        final State snapshot = new State();
        snapshot.taskbarApps.addAll(sState.taskbarApps);
        snapshot.layouts.putAll(sState.layouts);
        snapshot.desktopPlacements.putAll(sState.desktopPlacements);
        snapshot.appWindows.putAll(sState.appWindows);
        snapshot.appPresentations.putAll(sState.appPresentations);
        snapshot.settings = sState.settings.copy();
        for (final Map.Entry<String, DisplayProfileStore.Profile> entry
                : sState.displayProfiles.entrySet()) {
            snapshot.displayProfiles.put(
                    entry.getKey(), DisplayProfileStore.copy(entry.getValue()));
        }
        return snapshot;
    }

    static void useStorageForTests(final Storage storage) {
        synchronized (LOCK) {
            sStorage = storage == null ? SHELL_STORAGE : storage;
            sState = null;
            sEncoded = null;
            sPublication = new Publication(0, 0, 0);
            sCanonical = null;
        }
    }

    private static JSONObject toJson(final State state) throws JSONException {
        final JSONObject root = new JSONObject();
        root.put("format", FORMAT);
        root.put("taskbar", appReferencesToJson(state.taskbarApps));
        if (!state.layouts.isEmpty()) {
            var layouts = new JSONObject();
            for (var layout : state.layouts.entrySet()) {
                var windows = new JSONObject();
                for (var window : layout.getValue().entries().entrySet()) {
                    windows.put(window.getKey().persistentKey(), encodeBounds(window.getValue()));
                }
                layouts.put(layout.getKey(), windows);
            }
            root.put("windowLayouts", layouts);
        }
        root.put(
                "desktopPlacements",
                desktopPlacementsToJson(state.desktopPlacements));
        root.put("appWindows", appWindowsToJson(state.appWindows));
        root.put(
                "appPresentations",
                appPresentationsToJson(state.appPresentations));
        root.put("settings", state.settings.toJson());

        final JSONObject profiles = new JSONObject();
        for (final Map.Entry<String, DisplayProfileStore.Profile> entry
                : state.displayProfiles.entrySet()) {
            final DisplayProfileStore.Profile profile = entry.getValue();
            if (profile != null && entry.getKey().equals(profile.key)) {
                profiles.put(entry.getKey(), profileToJson(profile));
            }
        }
        root.put("displayProfiles", profiles);

        return root;
    }

    private static JSONArray appReferencesToJson(final List<AppReference> values) {
        final JSONArray array = new JSONArray();
        for (final AppReference value : values) {
            if (value != null) {
                array.put(value.persistentKey());
            }
        }
        return array;
    }

    private static void readAppReferences(
            final JSONArray values,
            final List<AppReference> destination) {
        if (values == null) {
            return;
        }
        final var seen = new HashSet<>(destination);
        for (int index = 0; index < values.length(); index++) {
            try {
                final AppReference app = AppReference.fromPersistentKey(values.getString(index));
                if (seen.add(app)) {
                    destination.add(app);
                }
            } catch (IllegalArgumentException | JSONException ignored) {
                // An unresolved reference is not a current-profile application.
            }
        }
    }

    private static JSONObject profileToJson(
            final DisplayProfileStore.Profile profile) throws JSONException {
        final JSONObject json = new JSONObject();
        json.put("key", profile.key);
        json.put("dpi", profile.dpi);
        json.put("dpiExplicit", profile.dpiExplicit);
        if (!profile.originProfileKey.isEmpty()) { json.put("originProfileKey", profile.originProfileKey); }
        if (profile.width > 0 && profile.height > 0) {
            json.put("width", profile.width).put("height", profile.height);
        }
        if (profile.outputTiming != null && !profile.outputTiming.isEmpty()) {
            json.put("outputTiming", profile.outputTiming);
        }
        if (profile.resetOutputModePending) {
            json.put("resetOutputModePending", true);
        }
        return json;
    }

    private static DisplayProfileStore.Profile profileFromJson(
            final JSONObject json) {
        if (json == null) {
            return null;
        }
        final String profileKey = json.optString("key", "");
        if (profileKey.isEmpty()) {
            return null;
        }
        final DisplayProfileStore.Profile profile =
                new DisplayProfileStore.Profile(profileKey);
        profile.dpi = json.optInt("dpi", 192);
        profile.dpiExplicit = json.optBoolean("dpiExplicit", false);
        profile.originProfileKey = json.optString("originProfileKey", "");
        profile.width = json.optInt("width", 0);
        profile.height = json.optInt("height", 0);
        final String outputTiming = json.optString("outputTiming", "");
        profile.outputTiming = outputTiming.isEmpty() ? null : outputTiming;
        profile.resetOutputModePending = json.optBoolean(
                "resetOutputModePending", false);
        return profile;
    }

    private static JSONObject desktopPlacementsToJson(
            final Map<String, GlobalDesktopPlacement> placements)
            throws JSONException {
        final JSONObject json = new JSONObject();
        for (final Map.Entry<String, GlobalDesktopPlacement> entry
                : placements.entrySet()) {
            final String itemId = entry.getKey();
            final GlobalDesktopPlacement placement = entry.getValue();
            if (itemId == null || itemId.isEmpty() || placement == null) {
                continue;
            }
            final JSONArray values = new JSONArray();
            values.put(placement.x);
            values.put(placement.y);
            values.put(placement.columnSpan);
            values.put(placement.rowSpan);
            json.put(itemId, values);
        }
        return json;
    }

    private static void readDesktopPlacements(
            final JSONObject json,
            final Map<String, GlobalDesktopPlacement> destination) {
        if (json == null) {
            return;
        }
        final java.util.Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            final String itemId = keys.next();
            final JSONArray values = json.optJSONArray(itemId);
            if (itemId.isEmpty() || itemId.length() > 2048
                    || values == null || values.length() != 4
                    || values.optInt(0, -1) < 0
                    || values.optInt(1, -1) < 0
                    || values.optInt(0) > GlobalDesktopPlacement.SCALE
                    || values.optInt(1) > GlobalDesktopPlacement.SCALE
                    || values.optInt(2, 0) <= 0
                    || values.optInt(3, 0) <= 0) {
                continue;
            }
            destination.put(itemId, new GlobalDesktopPlacement(
                    values.optInt(0),
                    values.optInt(1),
                    values.optInt(2),
                    values.optInt(3)));
        }
    }

    private static JSONObject appWindowsToJson(
            final Map<AppWindowKey, AppWindowState> appWindows)
            throws JSONException {
        final JSONObject json = new JSONObject();
        for (final Map.Entry<AppWindowKey, AppWindowState> entry
                : appWindows.entrySet()) {
            final AppWindowKey stateKey = entry.getKey();
            final AppWindowState state = entry.getValue();
            if (stateKey == null
                    || state == null
                    || (state.mode == null
                            && state.windowBounds == null)) {
                continue;
            }
            final JSONObject value = new JSONObject();
            if (state.mode != null) {
                value.put("mode", state.mode == AppWindowState.Mode.WINDOWED
                        ? "windowed" : "fullscreen");
            }
            if (state.windowBounds != null) {
                value.put("bounds", encodeBounds(state.windowBounds));
            }
            json.put(stateKey.persistentKey(), value);
        }
        return json;
    }

    private static void readAppWindows(
            final JSONObject json,
            final Map<AppWindowKey, AppWindowState> destination) {
        if (json == null) {
            return;
        }
        final java.util.Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            final String key = keys.next();
            final AppWindowKey stateKey;
            try {
                stateKey = AppWindowKey.parse(key);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            final JSONObject value = json.optJSONObject(key);
            if (stateKey == null
                    || value == null) {
                continue;
            }
            final String encodedMode = value.optString("mode", "");
            final AppWindowState.Mode mode;
            if ("windowed".equals(encodedMode)) {
                mode = AppWindowState.Mode.WINDOWED;
            } else if ("fullscreen".equals(encodedMode)) {
                mode = AppWindowState.Mode.FULLSCREEN;
            } else {
                mode = null;
            }
            final RelativeWindowBounds bounds = readBounds(value.optJSONArray("bounds"));
            if (mode == null && bounds == null) {
                continue;
            }
            destination.put(stateKey, new AppWindowState(mode, bounds));
        }
    }

    private static JSONArray encodeBounds(RelativeWindowBounds bounds) {
        return new JSONArray().put(bounds.x).put(bounds.y).put(bounds.width).put(bounds.height);
    }

    private static RelativeWindowBounds readBounds(JSONArray b) {
        if (b == null || b.length() != 4 || !isRelativeValue(b.optInt(0, -1), false)
                || !isRelativeValue(b.optInt(1, -1), false) || !isRelativeValue(b.optInt(2, -1), true)
                || !isRelativeValue(b.optInt(3, -1), true)) return null;
        return new RelativeWindowBounds(b.optInt(0), b.optInt(1), b.optInt(2), b.optInt(3));
    }

    private static JSONObject appPresentationsToJson(
            final Map<AppIdentity, AppPresentationProfile> profiles)
            throws JSONException {
        final JSONObject json = new JSONObject();
        for (final Map.Entry<AppIdentity, AppPresentationProfile> entry
                : profiles.entrySet()) {
            final AppPresentationProfile profile = entry.getValue();
            if (AppPresentationProfile.supportsPackage(entry.getKey().packageName)
                    && profile != null) {
                json.put(entry.getKey().persistentKey(), profile.scalePercent);
            }
        }
        return json;
    }

    private static void readAppPresentations(
            final JSONObject json,
            final Map<AppIdentity, AppPresentationProfile> destination) {
        if (json == null) {
            return;
        }
        final java.util.Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            final String key = keys.next();
            final AppIdentity application;
            try {
                application = AppIdentity.fromPersistentKey(key);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            final int scalePercent = json.optInt(key, -1);
            if (!AppPresentationProfile.supportsPackage(application.packageName)
                    || !AppPresentationProfile.isValidScale(scalePercent)) {
                continue;
            }
            destination.put(
                    application,
                    new AppPresentationProfile(scalePercent));
        }
    }

    private static boolean isRelativeValue(
            final int value,
            final boolean positive) {
        return value >= (positive ? 1 : 0)
                && value <= RelativeWindowBounds.SCALE;
    }

    private static void report(final String message, final Throwable error) {
        try {
            Log.w(TAG, message, error);
        } catch (RuntimeException ignored) {
            // Diagnostics must not alter storage transaction semantics.
        }
        try {
            CompatibilityDiagnostics.record(
                    "DESKTOP-STATE-001",
                    message,
                    error.getMessage() == null
                            ? error.getClass().getSimpleName()
                            : error.getMessage(),
                    error);
        } catch (RuntimeException ignored) {
            // A rejected update leaves the published state untouched.
        }
    }

    static final class State {
        final List<AppReference> taskbarApps = new ArrayList<>();
        final Map<String, SavedWindowLayout> layouts = new LinkedHashMap<>();
        final Map<String, GlobalDesktopPlacement> desktopPlacements =
                new LinkedHashMap<>();
        final Map<AppWindowKey, AppWindowState> appWindows =
                new LinkedHashMap<>();
        final Map<AppIdentity, AppPresentationProfile> appPresentations =
                new LinkedHashMap<>();
        final Map<String, DisplayProfileStore.Profile> displayProfiles =
                new LinkedHashMap<>();
        MagicDeskSettings.Values settings = MagicDeskSettings.Values.defaults();
    }
}
