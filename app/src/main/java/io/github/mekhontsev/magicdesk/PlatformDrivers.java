package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.platform.android.GenericAndroidPlatformDriver;
import io.github.mekhontsev.magicdesk.platform.nubia.NubiaFirmwareDetector;
import io.github.mekhontsev.magicdesk.platform.nubia.NubiaPlatformDriver;
import io.github.mekhontsev.magicdesk.platform.honor.HonorPlatformDriver;
import io.github.mekhontsev.magicdesk.platform.honor.HonorWindowingDriver;

/** Selects one platform driver for the lifetime of the process. */
final class PlatformDrivers {
    private static final PlatformDriver GENERIC =
            new GenericAndroidPlatformDriver();
    private static final PlatformDriver CURRENT = resolve(
            PlatformDevice.current(), BuildConfig.PLATFORM_OVERRIDE, NubiaFirmwareDetector::detect,
            () -> new HonorPlatformDriver(HonorWindowingDriver.inspect(
                    android.app.ActivityManager.RunningTaskInfo.class,
                    FrameworkWindowingApi.TRANSACTION_CLASS, FrameworkWindowingApi.TOKEN_CLASS)));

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
        return resolve(device, platformOverride, ignored -> nubiaCapabilities, () -> null);
    }

    static PlatformDriver resolve(final PlatformDevice device,
            final String platformOverride,
            final java.util.function.Function<PlatformDevice, NubiaFirmwareDetector.Result> detectNubia,
            final java.util.function.Supplier<PlatformExtension> detectHonor) {
        if ("android".equals(platformOverride)) {
            return GENERIC;
        }
        final var capabilities = detectNubia.apply(device);
        if (capabilities.isAvailable()) {
            final var nubia = new NubiaPlatformDriver(capabilities);
            final var match = nubia.match(device);
            if (match.matched) return ComposedPlatformDriver.compose(GENERIC, nubia, match);
        }
        final var honor = detectHonor.get();
        return honor == null ? GENERIC : ComposedPlatformDriver.compose(GENERIC, honor, honor.match(device));
    }

    static String selectionDetail() {
        if (!BuildConfig.PLATFORM_OVERRIDE.isEmpty()) {
            return "debug override=" + BuildConfig.PLATFORM_OVERRIDE;
        }
        return "automatic; " + CURRENT.selection().summary();
    }
}
