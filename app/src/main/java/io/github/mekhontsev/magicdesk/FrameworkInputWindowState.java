package io.github.mekhontsev.magicdesk;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Immutable, typed view of committed input-window topology. */
final class FrameworkInputWindowState {
    private static final int INPUT_CONFIG_NO_INPUT_CHANNEL = 1;
    private static final int INPUT_CONFIG_NOT_VISIBLE = 2;
    private static final int INPUT_CONFIG_NOT_FOCUSABLE = 4;
    private static final int INPUT_CONFIG_CLONE = 65_536;
    /** {@code WindowManager.LayoutParams.TYPE_NOTIFICATION_SHADE}: keyguard and shade. */
    static final int TYPE_NOTIFICATION_SHADE = 2040;
    static final class Window {
        final int displayId;
        final String packageName;
        final String name;
        final int ownerUid;
        final int inputConfig;
        final int type;

        Window(
                final int displayId,
                final String packageName,
                final String name,
                final int ownerUid,
                final int inputConfig,
                final int type) {
            this.displayId = displayId;
            this.packageName = packageName == null ? "" : packageName;
            this.name = name == null ? "" : name;
            this.ownerUid = ownerUid;
            this.inputConfig = inputConfig;
            this.type = type;
        }

        boolean isFocusCandidate() {
            final int excluded = INPUT_CONFIG_NO_INPUT_CHANNEL
                    | INPUT_CONFIG_NOT_VISIBLE
                    | INPUT_CONFIG_NOT_FOCUSABLE
                    | INPUT_CONFIG_CLONE;
            return displayId >= 0 && (inputConfig & excluded) == 0;
        }

        boolean isShown() {
            final int excluded = INPUT_CONFIG_NO_INPUT_CHANNEL
                    | INPUT_CONFIG_NOT_VISIBLE
                    | INPUT_CONFIG_CLONE;
            return displayId >= 0 && (inputConfig & excluded) == 0;
        }

    }

    static final class Snapshot {
        private final Map<Integer, Window> mFocusedWindows;
        private final Set<Integer> mShadeDisplays;
        final boolean available;

        private Snapshot(
                final Map<Integer, Window> focusedWindows,
                final Set<Integer> shadeDisplays,
                final boolean available) {
            mFocusedWindows = Collections.unmodifiableMap(
                    new LinkedHashMap<>(focusedWindows));
            mShadeDisplays = Collections.unmodifiableSet(
                    new LinkedHashSet<>(shadeDisplays));
            this.available = available;
        }

        static Snapshot unavailable() {
            return new Snapshot(Collections.emptyMap(), Collections.emptySet(), false);
        }

        Window focusedWindow(final int displayId) {
            return mFocusedWindows.get(Integer.valueOf(displayId));
        }

        /** Whether the keyguard or an opened notification shade is shown on the display. */
        boolean systemShadeShown(final int displayId) {
            return mShadeDisplays.contains(Integer.valueOf(displayId));
        }

    }

    private FrameworkInputWindowState() {
    }

    static Snapshot fromWindows(final List<Window> windows) {
        if (windows == null) {
            return Snapshot.unavailable();
        }
        final Map<Integer, Window> focused = new LinkedHashMap<>();
        final Set<Integer> shade = new LinkedHashSet<>();
        // The observation source supplies windows in descending Z order. The
        // first visible focusable input target on each display owns focus.
        for (final Window window : windows) {
            if (window == null) {
                continue;
            }
            // SystemUI hides the shade window while collapsed and unlocked.
            if (window.type == TYPE_NOTIFICATION_SHADE && window.isShown()) {
                shade.add(Integer.valueOf(window.displayId));
            }
            if (!window.isFocusCandidate()
                    || focused.containsKey(Integer.valueOf(window.displayId))) {
                continue;
            }
            focused.put(Integer.valueOf(window.displayId), window);
        }
        return new Snapshot(focused, shade, true);
    }

}
