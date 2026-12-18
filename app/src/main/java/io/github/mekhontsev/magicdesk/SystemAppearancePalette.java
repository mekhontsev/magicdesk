package io.github.mekhontsev.magicdesk;

import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.res.Configuration;
import java.util.EnumMap;
import java.util.Map;
import java.util.WeakHashMap;

/** Public Android colors are presentation inputs, never persisted theme values. */
final class SystemAppearancePalette implements ComponentCallbacks {
    private static SystemAppearancePalette sInstance;
    private final Context context;
    private final Runnable changed;
    private final WeakHashMap<ShellAppearance, ShellAppearance> cache = new WeakHashMap<>();
    private Map<UiColor, Integer> light, dark;

    private SystemAppearancePalette(Context context, Runnable changed) {
        this.context = context.getApplicationContext(); this.changed = changed;
        this.context.registerComponentCallbacks(this);
    }
    static synchronized void initialize(Context context, Runnable changed) {
        if (sInstance == null) sInstance = new SystemAppearancePalette(context, changed);
    }
    static synchronized ShellAppearance resolve(ShellAppearance definition) {
        if (sInstance == null) return definition;
        if (definition.palette().source() == ShellAppearance.ColorSource.FIXED
                && definition.palette().mode() != ShellAppearance.ColorMode.SYSTEM) return definition;
        return sInstance.cache.computeIfAbsent(definition, sInstance::resolveTheme);
    }
    private ShellAppearance resolveTheme(ShellAppearance definition) {
        boolean systemNight = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        boolean night = definition.palette().night(systemNight);
        Map<UiColor, Integer> base = null;
        if (definition.palette().source() == ShellAppearance.ColorSource.SYSTEM) {
            if (night && dark == null) dark = read(true);
            if (!night && light == null) light = read(false);
            base = night ? dark : light;
        }
        return definition.withPalette(definition.palette().resolve(systemNight, base));
    }
    private Map<UiColor, Integer> read(boolean night) {
        var result = new EnumMap<UiColor, Integer>(UiColor.class);
        result.putAll(ShellAppearance.preset(night ? "dark" : "light").palette().colors());
        if (android.os.Build.VERSION.SDK_INT < 34) {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                put(result, UiColor.ACCENT, night, android.R.color.system_accent1_200, android.R.color.system_accent1_600);
                put(result, UiColor.ON_ACCENT, night, android.R.color.system_accent1_800, android.R.color.system_accent1_0);
                put(result, UiColor.ACCENT_CONTAINER, night, android.R.color.system_accent1_700, android.R.color.system_accent1_100);
                put(result, UiColor.ON_ACCENT_CONTAINER, night, android.R.color.system_accent1_100, android.R.color.system_accent1_900);
            }
            return Map.copyOf(result);
        }
        put(result, UiColor.BACKGROUND, night, android.R.color.system_surface_dark, android.R.color.system_surface_light);
        put(result, UiColor.PANEL, night, android.R.color.system_surface_container_dark, android.R.color.system_surface_container_light);
        put(result, UiColor.SURFACE, night, android.R.color.system_surface_container_dark, android.R.color.system_surface_container_light);
        put(result, UiColor.SURFACE_LOW, night, android.R.color.system_surface_container_low_dark, android.R.color.system_surface_container_low_light);
        put(result, UiColor.SURFACE_HIGH, night, android.R.color.system_surface_container_high_dark, android.R.color.system_surface_container_high_light);
        put(result, UiColor.HOVER, night, android.R.color.system_surface_container_highest_dark, android.R.color.system_surface_container_highest_light);
        put(result, UiColor.TEXT, night, android.R.color.system_on_surface_dark, android.R.color.system_on_surface_light);
        put(result, UiColor.MUTED, night, android.R.color.system_on_surface_variant_dark, android.R.color.system_on_surface_variant_light);
        put(result, UiColor.ACCENT, night, android.R.color.system_primary_dark, android.R.color.system_primary_light);
        put(result, UiColor.ON_ACCENT, night, android.R.color.system_on_primary_dark, android.R.color.system_on_primary_light);
        put(result, UiColor.ACCENT_CONTAINER, night, android.R.color.system_primary_container_dark, android.R.color.system_primary_container_light);
        put(result, UiColor.ON_ACCENT_CONTAINER, night, android.R.color.system_on_primary_container_dark, android.R.color.system_on_primary_container_light);
        put(result, UiColor.OUTLINE, night, android.R.color.system_outline_dark, android.R.color.system_outline_light);
        put(result, UiColor.DANGER, night, android.R.color.system_error_dark, android.R.color.system_error_light);
        return Map.copyOf(result);
    }
    private void put(EnumMap<UiColor, Integer> result, UiColor role, boolean night, int darkId, int lightId) {
        result.put(role, context.getColor(night ? darkId : lightId));
    }
    @Override public void onConfigurationChanged(Configuration configuration) {
        synchronized (SystemAppearancePalette.class) { cache.clear(); light = null; dark = null; }
        changed.run();
    }
    @Override public void onLowMemory() {
        synchronized (SystemAppearancePalette.class) { cache.clear(); }
    }
}
