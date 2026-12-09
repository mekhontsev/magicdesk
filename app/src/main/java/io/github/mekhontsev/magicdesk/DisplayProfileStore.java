package io.github.mekhontsev.magicdesk;

public final class DisplayProfileStore {
    private DisplayProfileStore() {
    }

    static Profile load(final String key,
            final int defaultDpi) {
        final Profile stored = DesktopStateStore.displayProfile(key);
        if (stored != null) {
            return stored;
        }

        final Profile profile = new Profile(key);
        profile.dpi = defaultDpi;
        profile.dpiExplicit = false;
        return profile;
    }

    public static boolean save(final Profile profile) {
        if (profile == null || profile.key == null
                || profile.key.length() == 0) {
            return false;
        }
        final Profile snapshot = copy(profile);
        return DesktopStateStore.update(state ->
                state.displayProfiles.put(snapshot.key, snapshot));
    }

    static void setOutputTiming(
            final Profile profile,
            final String outputTiming) {
        final String normalizedTiming = outputTiming == null
                || outputTiming.isEmpty() ? null : outputTiming;
        if (normalizedTiming == null) {
            profile.resetOutputModePending |= profile.outputTiming != null;
        } else {
            profile.resetOutputModePending = false;
        }
        profile.outputTiming = normalizedTiming;
    }

    static Profile copy(final Profile source) {
        if (source == null) {
            return null;
        }
        final Profile copy = new Profile(source.key);
        copy.dpi = source.dpi;
        copy.dpiExplicit = source.dpiExplicit;
        copy.outputTiming = source.outputTiming;
        copy.resetOutputModePending = source.resetOutputModePending;
        copy.originProfileKey = source.originProfileKey;
        copy.width = source.width;
        copy.height = source.height;
        copy.arranged = source.arranged;
        copy.arrangeX = source.arrangeX;
        copy.arrangeY = source.arrangeY;
        return copy;
    }

    /** Saved arrangement origins for the given profile keys; displays never arranged are absent. */
    static java.util.Map<String, DisplayArrangement.Position> arrangement(final java.util.Collection<String> keys) {
        return DesktopStateStore.read(state -> {
            final java.util.Map<String, DisplayArrangement.Position> result = new java.util.LinkedHashMap<>();
            for (final String key : keys) {
                final Profile profile = state.displayProfiles.get(key);
                if (profile != null && profile.arranged) {
                    result.put(key, new DisplayArrangement.Position(profile.arrangeX, profile.arrangeY));
                }
            }
            return result;
        }, java.util.Map.of());
    }

    /** Saves every live display's origin together, so a later partial reconnect keeps their relation. */
    static boolean saveArrangement(final DisplayArrangement arrangement, final java.util.Map<String, Integer> defaultDpi) {
        return DesktopStateStore.update(state -> {
            for (final DisplayArrangement.Screen screen : arrangement.screens()) {
                Profile profile = state.displayProfiles.get(screen.key());
                if (profile == null) {
                    profile = new Profile(screen.key());
                    profile.dpi = defaultDpi.getOrDefault(screen.key(), 0);
                    profile.dpiExplicit = false;
                    state.displayProfiles.put(screen.key(), profile);
                }
                profile.arranged = true;
                profile.arrangeX = screen.x();
                profile.arrangeY = screen.y();
            }
        });
    }

    public static final class Profile {
        public final String key;
        public int dpi;
        public boolean dpiExplicit;
        public String outputTiming;
        public boolean resetOutputModePending;
        public String originProfileKey = "";
        // Virtual creation size, not a physical output timing or a live display override.
        public int width;
        public int height;
        // Origin in the shared display arrangement plane; absent until the user arranges.
        public boolean arranged;
        public int arrangeX;
        public int arrangeY;
        Profile(final String key) {
            this.key = key;
        }
    }
}
