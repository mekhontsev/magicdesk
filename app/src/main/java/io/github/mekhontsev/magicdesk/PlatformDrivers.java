package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.platform.android.GenericAndroidPlatformDriver;
import io.github.mekhontsev.magicdesk.platform.nubia.NubiaFirmwareDetector;
import io.github.mekhontsev.magicdesk.platform.nubia.NubiaPlatformDriver;
import io.github.mekhontsev.magicdesk.platform.honor.HonorWindowingDriver;
import io.github.mekhontsev.magicdesk.platform.xiaomi.XiaomiWindowingDriver;

/** Selects one platform driver for the lifetime of the process. */
final class PlatformDrivers {
    private static final PlatformDriver GENERIC =
            new GenericAndroidPlatformDriver();
    private static final PlatformDriver CURRENT = resolve(
            PlatformDevice.current(), BuildConfig.PLATFORM_OVERRIDE, NubiaFirmwareDetector::detect,
            () -> HonorWindowingDriver.inspect(
                    android.app.ActivityManager.RunningTaskInfo.class,
                    FrameworkWindowingApi.TRANSACTION_CLASS, FrameworkWindowingApi.TOKEN_CLASS),
            () -> XiaomiWindowingDriver.inspect(
                    android.app.ActivityManager.RunningTaskInfo.class,
                    FrameworkWindowingApi.TRANSACTION_CLASS, FrameworkWindowingApi.TOKEN_CLASS));

    private PlatformDrivers() {
    }

    static PlatformDriver current() {
        return CURRENT;
    }

    static PlatformDriver resolve(
            final PlatformDevice device,
            final String platformOverride,
            final boolean nubiaFirmwareAvailable) {
        return resolve(
                device,
                platformOverride,
                nubiaFirmwareAvailable
                        ? NubiaFirmwareDetector.complete(
                                "Nubia/REDMAGIC firmware fixture")
                        : NubiaFirmwareDetector.unavailable(
                                "Nubia firmware fixture unavailable"));
    }

    static PlatformDriver resolve(
            final PlatformDevice device,
            final String platformOverride,
            final NubiaFirmwareDetector.Result nubiaCapabilities) {
        return resolve(device, platformOverride, ignored -> nubiaCapabilities);
    }

    @SafeVarargs
    static PlatformDriver resolve(final PlatformDevice device,
            final String platformOverride,
            final java.util.function.Function<PlatformDevice, NubiaFirmwareDetector.Result> detectNubia,
            final java.util.function.Supplier<PlatformExtension>... windowingExtensions) {
        if ("android".equals(platformOverride)) {
            return GENERIC;
        }
        final var capabilities = detectNubia.apply(device);
        if (capabilities.isAvailable()) {
            final var nubia = new NubiaPlatformDriver(capabilities);
            final var match = nubia.match(device);
            if (match.matched) return ComposedPlatformDriver.compose(GENERIC, nubia, match);
        }
        for (var detector : windowingExtensions) {
            var extension = detector.get();
            if (extension == null) continue;
            var match = extension.match(device);
            if (match.matched) return ComposedPlatformDriver.compose(GENERIC, extension, match);
        }
        return GENERIC;
    }

    static String selectionDetail() {
        if (!BuildConfig.PLATFORM_OVERRIDE.isEmpty()) {
            return "debug override=" + BuildConfig.PLATFORM_OVERRIDE;
        }
        return "automatic; " + CURRENT.selection().summary();
    }
}
