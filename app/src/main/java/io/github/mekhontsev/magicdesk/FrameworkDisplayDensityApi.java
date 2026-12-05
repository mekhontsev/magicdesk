package io.github.mekhontsev.magicdesk;

import java.lang.reflect.Method;

/** Display-wide WindowManager density, independent from per-task presentation. */
final class FrameworkDisplayDensityApi {
    private static final int USER_CURRENT = -2;
    private final Object windows;
    private final Method base, initial, set, clear;

    FrameworkDisplayDensityApi() throws ReflectiveOperationException {
        this(FrameworkWindowServiceApi.get(), Class.forName("android.view.IWindowManager"));
    }

    FrameworkDisplayDensityApi(Object windows, Class<?> api) throws NoSuchMethodException {
        this.windows = windows;
        base = api.getMethod("getBaseDisplayDensity", int.class);
        initial = api.getMethod("getInitialDisplayDensity", int.class);
        set = api.getMethod("setForcedDisplayDensityForUser", int.class, int.class, int.class);
        clear = api.getMethod("clearForcedDisplayDensityForUser", int.class, int.class);
    }

    int read(int displayId) throws ReflectiveOperationException {
        return density(base, displayId);
    }

    void apply(int displayId, int dpi) throws ReflectiveOperationException {
        if (displayId < 0 || (dpi != DesktopPreferences.SYSTEM_DESKTOP_DPI && dpi < 72))
            throw new IllegalArgumentException("invalid display density request");
        int expected = dpi;
        if (dpi == DesktopPreferences.SYSTEM_DESKTOP_DPI) {
            expected = density(initial, displayId);
            clear.invoke(windows, displayId, USER_CURRENT);
        } else {
            set.invoke(windows, displayId, dpi, USER_CURRENT);
        }
        int actual = read(displayId);
        if (actual != expected)
            throw new IllegalStateException("display " + displayId + ": expected density "
                    + expected + ", observed " + actual);
    }

    private int density(Method getter, int displayId) throws ReflectiveOperationException {
        if (displayId < 0) throw new IllegalArgumentException("invalid display id");
        int value = (int) getter.invoke(windows, displayId);
        if (value <= 0) throw new IllegalStateException("density unavailable for display " + displayId);
        return value;
    }
}
