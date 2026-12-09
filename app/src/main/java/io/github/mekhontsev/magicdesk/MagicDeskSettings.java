package io.github.mekhontsev.magicdesk;

import org.json.JSONException;
import org.json.JSONObject;

final class MagicDeskSettings {
    private MagicDeskSettings() {
    }

    static Values load() {
        return DesktopStateStore.settings();
    }

    static boolean setTaskbarAutoHide(final boolean enabled) {
        return DesktopStateStore.update(
                state -> state.settings.taskbarAutoHide = enabled);
    }

    static boolean setKeepDesktopAwake(final boolean enabled) {
        return DesktopStateStore.update(
                state -> state.settings.keepDesktopAwake = enabled);
    }

    static boolean setSystemTheme(final DesktopSystemThemeSession.Preference theme) {
        if (theme == null) throw new IllegalArgumentException("system theme is required");
        return DesktopStateStore.update(state -> state.settings.systemTheme = theme);
    }

    static boolean setKeepScreenOn(final boolean enabled) {
        return DesktopStateStore.update(state -> state.settings.keepScreenOn = enabled);
    }

    static boolean setPhoneFullscreenByDefault(final boolean enabled) {
        return DesktopStateStore.update(state -> state.settings.phoneFullscreenByDefault = enabled);
    }

    static boolean setRequestHomeRole(final boolean enabled) {
        return DesktopStateStore.update(state -> state.settings.requestHomeRole = enabled);
    }

    static boolean setDisableAdaptiveBrightness(
            final boolean enabled) {
        return DesktopStateStore.update(state ->
                state.settings.disableAdaptiveBrightness =
                        enabled);
    }

    static boolean setOpenTouchpadAutomatically(final boolean enabled) {
        return DesktopStateStore.update(
                state -> state.settings.openTouchpadAutomatically = enabled);
    }

    static boolean setStartDesktopOnExternalDisplay(final boolean enabled) {
        return DesktopStateStore.update(state -> state.settings.startDesktopOnExternalDisplay = enabled);
    }

    static boolean setKeyboardOnAppDisplay(final boolean enabled) {
        return DesktopStateStore.update(state -> state.settings.keyboardOnAppDisplay = enabled);
    }

    static boolean setPointerCrossesDisplays(final boolean enabled) {
        return DesktopStateStore.update(state -> state.settings.pointerCrossesDisplays = enabled);
    }

    static boolean setRetainShortcutFilter(final boolean enabled) {
        return DesktopStateStore.update(state -> state.settings.retainShortcutFilter = enabled);
    }

    static boolean setCompatibilityOption(
            final DesktopCompatibilityPolicy.Option option, final boolean enabled) {
        return DesktopStateStore.update(
                state -> state.settings.compatibility.put(option, enabled));
    }

    static boolean resetCompatibilityOptions() {
        return DesktopStateStore.update(state -> state.settings.resetCompatibilityOptions());
    }

    static boolean setOpenFilesWithSingleClick(final boolean enabled) {
        return DesktopStateStore.update(
                state -> state.settings.openFilesWithSingleClick = enabled);
    }

    static final class Values {
        private static final String TASKBAR_AUTO_HIDE = "taskbarAutoHide";
        private static final String KEEP_DESKTOP_AWAKE = "keepDesktopAwake";
        private static final String KEEP_SCREEN_ON = "keepScreenOn";
        private static final String PHONE_FULLSCREEN_BY_DEFAULT = "phoneFullscreenByDefault";
        private static final String DISABLE_ADAPTIVE_BRIGHTNESS =
                "disableAdaptiveBrightness";
        private static final String OPEN_TOUCHPAD_AUTOMATICALLY =
                "openTouchpadAutomatically";
        private static final String COMPATIBILITY = "compatibility";
        private static final String KEYBOARD_ON_APP_DISPLAY = "keyboardOnAppDisplay";
        private static final String POINTER_CROSSES_DISPLAYS = "pointerCrossesDisplays";
        private static final String RETAIN_SHORTCUT_FILTER = "retainShortcutFilter";
        private static final String OPEN_FILES_WITH_SINGLE_CLICK =
                "openFilesWithSingleClick";
        private static final String START_DESKTOP_ON_EXTERNAL_DISPLAY =
                "startDesktopOnExternalDisplay";

        boolean taskbarAutoHide;
        boolean keepDesktopAwake;
        DesktopSystemThemeSession.Preference systemTheme = DesktopSystemThemeSession.Preference.UNCHANGED;
        boolean keepScreenOn;
        boolean phoneFullscreenByDefault;
        boolean requestHomeRole = true;
        boolean disableAdaptiveBrightness;
        boolean openTouchpadAutomatically;
        boolean keyboardOnAppDisplay;
        // Move the pointer between arranged displays at their shared edges.
        boolean pointerCrossesDisplays = true;
        // Keep the shortcut Accessibility service enabled between Desktop sessions.
        boolean retainShortcutFilter;
        // Unset follows the platform recommendation without persisting it.
        final java.util.EnumMap<DesktopCompatibilityPolicy.Option, Boolean> compatibility =
                new java.util.EnumMap<>(DesktopCompatibilityPolicy.Option.class);
        boolean openFilesWithSingleClick;
        // Start Desktop on a wired, wireless or simulated display as it connects.
        boolean startDesktopOnExternalDisplay;

        static Values defaults() {
            final Values values = new Values();
            values.openTouchpadAutomatically = true;
            return values;
        }

        static Values fromJson(final JSONObject json) {
            final Values values = defaults();
            if (json != null) {
                values.taskbarAutoHide = json.optBoolean(
                        TASKBAR_AUTO_HIDE, false);
                values.keepDesktopAwake = json.optBoolean(
                        KEEP_DESKTOP_AWAKE, false);
                values.systemTheme = DesktopSystemThemeSession.Preference.parse(json.optString("systemTheme", ""));
                values.keepScreenOn = json.optBoolean(KEEP_SCREEN_ON, false);
                values.phoneFullscreenByDefault = json.optBoolean(PHONE_FULLSCREEN_BY_DEFAULT, false);
                values.requestHomeRole = json.optBoolean("requestHomeRole", true);
                values.disableAdaptiveBrightness =
                        json.optBoolean(DISABLE_ADAPTIVE_BRIGHTNESS, false);
                values.openTouchpadAutomatically = json.optBoolean(
                        OPEN_TOUCHPAD_AUTOMATICALLY, true);
                values.keyboardOnAppDisplay = json.optBoolean(KEYBOARD_ON_APP_DISPLAY, false);
                values.pointerCrossesDisplays = json.optBoolean(POINTER_CROSSES_DISPLAYS, true);
                values.retainShortcutFilter = json.optBoolean(RETAIN_SHORTCUT_FILTER, false);
                final JSONObject options = json.optJSONObject(COMPATIBILITY);
                if (options != null) {
                    for (final DesktopCompatibilityPolicy.Option option
                            : DesktopCompatibilityPolicy.Option.values()) {
                        if (options.opt(option.key) instanceof Boolean) {
                            values.compatibility.put(option, options.optBoolean(option.key));
                        }
                    }
                }
                values.openFilesWithSingleClick = json.optBoolean(
                        OPEN_FILES_WITH_SINGLE_CLICK, false);
                values.startDesktopOnExternalDisplay = json.optBoolean(
                        START_DESKTOP_ON_EXTERNAL_DISPLAY, false);
            }
            return values;
        }

        Values copy() {
            final Values copy = new Values();
            copy.taskbarAutoHide = taskbarAutoHide;
            copy.keepDesktopAwake = keepDesktopAwake;
            copy.systemTheme = systemTheme;
            copy.keepScreenOn = keepScreenOn;
            copy.phoneFullscreenByDefault = phoneFullscreenByDefault;
            copy.requestHomeRole = requestHomeRole;
            copy.disableAdaptiveBrightness =
                    disableAdaptiveBrightness;
            copy.openTouchpadAutomatically = openTouchpadAutomatically;
            copy.keyboardOnAppDisplay = keyboardOnAppDisplay;
            copy.pointerCrossesDisplays = pointerCrossesDisplays;
            copy.retainShortcutFilter = retainShortcutFilter;
            copy.compatibility.putAll(compatibility);
            copy.openFilesWithSingleClick = openFilesWithSingleClick;
            copy.startDesktopOnExternalDisplay = startDesktopOnExternalDisplay;
            return copy;
        }

        JSONObject toJson() throws JSONException {
            final JSONObject json = new JSONObject();
            json.put(TASKBAR_AUTO_HIDE, taskbarAutoHide);
            json.put(KEYBOARD_ON_APP_DISPLAY, keyboardOnAppDisplay);
            json.put(POINTER_CROSSES_DISPLAYS, pointerCrossesDisplays);
            json.put(RETAIN_SHORTCUT_FILTER, retainShortcutFilter);
            json.put(KEEP_DESKTOP_AWAKE, keepDesktopAwake);
            json.put("systemTheme", systemTheme.name());
            json.put(KEEP_SCREEN_ON, keepScreenOn);
            json.put(PHONE_FULLSCREEN_BY_DEFAULT, phoneFullscreenByDefault);
            json.put("requestHomeRole", requestHomeRole);
            json.put(
                    DISABLE_ADAPTIVE_BRIGHTNESS,
                    disableAdaptiveBrightness);
            json.put(
                    OPEN_TOUCHPAD_AUTOMATICALLY,
                    openTouchpadAutomatically);
            final JSONObject options = new JSONObject();
            for (final DesktopCompatibilityPolicy.Option option : compatibility.keySet()) {
                options.put(option.key, compatibility.get(option));
            }
            json.put(COMPATIBILITY, options);
            json.put(
                    OPEN_FILES_WITH_SINGLE_CLICK,
                    openFilesWithSingleClick);
            json.put(START_DESKTOP_ON_EXTERNAL_DISPLAY, startDesktopOnExternalDisplay);
            return json;
        }

        void resetCompatibilityOptions() {
            compatibility.clear();
        }

        DesktopCompatibilityPolicy compatibilityPolicy(
                final PlatformFeatures features) {
            DesktopCompatibilityPolicy result = features.compatibilityDefaults;
            for (final DesktopCompatibilityPolicy.Option option : compatibility.keySet()) {
                result = result.with(option, compatibility.get(option));
            }
            return result;
        }
    }
}
