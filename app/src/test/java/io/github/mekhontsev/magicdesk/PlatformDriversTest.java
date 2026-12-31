package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.platform.nubia.NubiaFirmwareDetector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.EnumMap;

public final class PlatformDriversTest {
    @Test
    public void selectsNubiaDriverFromDeviceFamilyIdentity() {
        final PlatformDriver driver = resolve(device(
                "nubia", "nubia", "NX809J", "NX809J", "NX809J"), true);

        assertEquals("nubia", driver.id());
        assertFalse(driver.windowing().supportsIndependentFreeform());
        assertEquals("android", driver.selection().baselineId());
        assertEquals("nubia", driver.selection().extensionId());
        assertEquals("nubia", driver.selection()
                .provider(PlatformComponent.PROJECTION).id);
        assertTrue(driver.features().wiredDesktop);
        assertTrue(driver.features().wirelessDesktop);
        assertTrue(driver.diagnostics().hasNativeCaptionSnapSelfTest());
        assertFalse(driver.audioCapture().availability()
                == PlatformAudioCaptureDriver.Availability.UNSUPPORTED);
        assertTrue(driver.pointer().isAvailable());
        assertTrue(driver.projection().supportsOutputConfiguration());
        assertEquals("android", driver.selection().provider(PlatformComponent.PHONE_UI).id);
        assertEquals("GenericAndroidPhoneUiDriver", driver.phoneUi().getClass().getSimpleName());
        assertTrue(driver.features().compatibilityDefaults.enabled(DesktopCompatibilityPolicy.Option.FOCUS_REPAIR));
        assertTrue(driver.features().compatibilityDefaults.enabled(DesktopCompatibilityPolicy.Option.CAPTION_REFRESH));
        assertTrue(driver.features().compatibilityDefaults.enabled(DesktopCompatibilityPolicy.Option.ACTIVITY_HANDOFF_REPAIR));
        assertTrue(driver.features().compatibilityDefaults.enabled(DesktopCompatibilityPolicy.Option.PHONE_TASK_RECOVERY));
        assertTrue(driver.features().compatibilityDefaults.enabled(DesktopCompatibilityPolicy.Option.STALE_RECENTS_CLEANUP));
        assertEquals(
                "persist.wm.debug.desktop_mode_enforce_device_restrictions",
                driver.windowing().restrictionsPropertyKey());
        assertEquals(
                "persist.wm.debug.desktop_use_rounded_corners",
                driver.windowing().roundedCornersPropertyKey());
        assertEquals(1, driver.additionalLaunchTargets().size());
    }

    @Test
    public void genericDriverUsesDirectAndroidExternalDisplays() {
        final PlatformDriver driver = resolve(device(
                "Google", "google", "Pixel", "pixel", "pixel"), false);

        assertEquals("android", driver.id());
        assertTrue(driver.windowing().supportsIndependentFreeform());
        assertEquals("", driver.selection().extensionId());
        assertFalse(driver.diagnostics().hasNativeCaptionSnapSelfTest());
        assertEquals("android", driver.selection()
                .provider(PlatformComponent.PROJECTION).id);
        assertTrue(driver.features().supportsDisplay(
                DesktopDisplayOutput.Kind.BUILT_IN));
        assertTrue(driver.features().supportsDisplay(
                DesktopDisplayOutput.Kind.SIMULATED));
        assertTrue(driver.features().supportsDisplay(
                DesktopDisplayOutput.Kind.WIRED));
        assertTrue(driver.features().supportsDisplay(
                DesktopDisplayOutput.Kind.WIRELESS));
        assertFalse(driver.audioCapture().isAvailable());
        assertFalse(driver.pointer().isAvailable());
        assertFalse(driver.projection().supportsOutputConfiguration());
        assertFalse(driver.projection().hasWirelessConnectionUi(null));
        assertFalse(driver.projection().openWirelessConnectionUi(null));
        assertTrue(driver.projection().setDesktopTransports(java.util.Set.of(
                PlatformProjectionDriver.Transport.WIRED, PlatformProjectionDriver.Transport.WIRELESS)));
        assertTrue(driver.projection().setDesktopTransports(java.util.Set.of()));
        assertEquals("GenericAndroidPhoneUiDriver", driver.phoneUi().getClass().getSimpleName());
        assertTrue(driver.features().compatibilityDefaults.enabled(DesktopCompatibilityPolicy.Option.FOCUS_REPAIR));
        assertFalse(driver.features().compatibilityDefaults.enabled(DesktopCompatibilityPolicy.Option.CAPTION_REFRESH));
        assertFalse(driver.features().compatibilityDefaults.enabled(DesktopCompatibilityPolicy.Option.ACTIVITY_HANDOFF_REPAIR));
        assertFalse(driver.features().compatibilityDefaults.enabled(DesktopCompatibilityPolicy.Option.PHONE_TASK_RECOVERY));
        assertFalse(driver.features().compatibilityDefaults.enabled(DesktopCompatibilityPolicy.Option.STALE_RECENTS_CLEANUP));
        assertTrue(driver.additionalLaunchTargets().isEmpty());
        assertNull(driver.windowing().restrictionsPropertyKey());
        assertNull(driver.windowing().roundedCornersPropertyKey());
    }

    @Test
    public void zteBrandedDeviceDoesNotAssumeNubiaFirmware() {
        final PlatformDriver driver = resolve(device(
                "ZTE", "zte", "ZTE A2026", "zte_device", "zte_product"),
                true);

        assertEquals("android", driver.id());
    }

    @Test
    public void nubiaHardwareOnCustomRomUsesGenericAndroid() {
        final PlatformDevice evolutionX = new PlatformDevice(
                "nubia",
                "nubia",
                "NX809J",
                "NX809J",
                "NX809J-UN",
                "google/mustang_beta/mustang:16/build:user/release-keys",
                36);

        assertEquals("android", resolve(evolutionX, false).id());
    }

    @Test
    public void customRomUsesOnlyDetectedNubiaComponents() {
        final PlatformDevice evolutionX = new PlatformDevice(
                "nubia",
                "nubia",
                "NX809J",
                "NX809J",
                "NX809J-UN",
                "google/mustang_beta/mustang:16/build:user/release-keys",
                36);
        final EnumMap<PlatformComponent, String> detected =
                new EnumMap<>(PlatformComponent.class);
        detected.put(PlatformComponent.AUDIO_CAPTURE, "source 80 detected");
        final PlatformDriver driver = PlatformDrivers.resolve(
                evolutionX,
                "",
                NubiaFirmwareDetector.fromDetectedComponents(detected));

        assertEquals("nubia", driver.id());
        assertEquals("nubia", driver.selection()
                .provider(PlatformComponent.AUDIO_CAPTURE).id);
        assertEquals("source 80 detected", driver.selection()
                .provider(PlatformComponent.AUDIO_CAPTURE).evidence);
        assertEquals("android", driver.selection()
                .provider(PlatformComponent.WINDOWING).id);
        assertTrue(driver.windowing().supportsIndependentFreeform());
        assertFalse(driver.diagnostics().hasNativeCaptionSnapSelfTest());
        assertFalse(driver.features().compatibilityDefaults.enabled(
                DesktopCompatibilityPolicy.Option.ACTIVITY_HANDOFF_REPAIR));
        assertTrue(driver.features().compatibilityDefaults.enabled(
                DesktopCompatibilityPolicy.Option.FOCUS_REPAIR));
        assertEquals("android", driver.selection()
                .provider(PlatformComponent.PROJECTION).id);
        assertFalse(driver.projection().supportsOutputConfiguration());
        assertNull(driver.windowing().restrictionsPropertyKey());
    }

    @Test
    public void optionalPointerDoesNotSelectInputRouting() {
        final EnumMap<PlatformComponent, String> detected =
                new EnumMap<>(PlatformComponent.class);
        detected.put(PlatformComponent.POINTER, "pointer API detected");
        final PlatformDriver driver = PlatformDrivers.resolve(
                device("nubia", "nubia", "NX809J", "NX809J", "NX809J"),
                "", NubiaFirmwareDetector.fromDetectedComponents(detected));
        assertTrue(driver.pointer().isAvailable());
        assertEquals(PlatformCapabilityState.AVAILABLE,
                PlatformCapabilitySnapshot.capture(null, driver, 36)
                        .entry(PlatformCapabilityId.EXTERNAL_INPUT_ROUTING).state);
    }

    @Test
    public void platformResolutionStopsProbingAfterAnOwnerIsSelected() {
        var device = device("nubia", "nubia", "NX809J", "NX809J", "NX809J");
        var probes = new java.util.ArrayList<String>();
        java.util.function.Supplier<PlatformExtension> honor = () -> { probes.add("honor"); return null; };
        java.util.function.Function<PlatformDevice,NubiaFirmwareDetector.Result> nubia = ignored -> {
            probes.add("nubia"); return NubiaFirmwareDetector.complete("fixture");
        };
        assertEquals("android", PlatformDrivers.resolve(device, "android", nubia, honor).id());
        assertTrue(probes.isEmpty());
        assertEquals("nubia", PlatformDrivers.resolve(device, "", nubia, honor).id());
        assertEquals(java.util.List.of("nubia"), probes);
        probes.clear();
        assertEquals("android", PlatformDrivers.resolve(device, "",
                ignored -> { probes.add("nubia"); return NubiaFirmwareDetector.unavailable("fixture"); }, honor).id());
        assertEquals(java.util.List.of("nubia","honor"), probes);
    }

    @Test
    public void geometryProbeSkipsUnavailableApiAndReplacesOnlyWindowing() {
        var device = device("Other", "test", "fixture", "fixture", "fixture");
        var extension = new WindowGeometryExtension() {
            @Override public String id() { return "scaled"; }
            @Override public String name() { return "Scaled window fixture"; }
            @Override protected boolean canReadTaskScale() { return true; }
        };
        var driver = PlatformDrivers.resolve(device, "",
                ignored -> NubiaFirmwareDetector.unavailable("fixture"),
                () -> null, () -> extension, () -> { throw new AssertionError("extra probe"); });
        assertEquals(extension, driver.windowing());
        for (var component : PlatformComponent.values()) {
            assertEquals(component == PlatformComponent.WINDOWING ? "scaled" : "android",
                    driver.selection().provider(component).id);
        }
    }

    @Test
    public void debugOverrideSelectsStandardAndroidOnNubiaDevice() {
        final PlatformDevice device = device(
                "nubia", "nubia", "NX809J", "NX809J", "NX809J");

        assertEquals("nubia", resolve(device, true).id());
        assertEquals(
                "android",
                PlatformDrivers.resolve(device, "android", true).id());
        assertFalse(PlatformDrivers.resolve(device, "android", true)
                .diagnostics().hasNativeCaptionSnapSelfTest());
    }

    @Test
    public void android15MeetsPlatformBaseline() {
        final PlatformDevice genericDevice = new PlatformDevice(
                "Google", "google", "Pixel", "pixel", "pixel",
                "fingerprint", 35);
        final PlatformDevice nubiaDevice = new PlatformDevice(
                "nubia", "nubia", "NX769J", "NX769J", "NX769J",
                "fingerprint", 35);

        assertTrue(resolve(genericDevice, false).supports(
                genericDevice));
        assertTrue(resolve(nubiaDevice, true).supports(
                nubiaDevice));
        assertTrue(resolve(genericDevice, false).features().compatibilityDefaults.enabled(
                DesktopCompatibilityPolicy.Option.FOCUS_REPAIR));
        assertEquals("nubia", resolve(nubiaDevice, true).id());
    }

    @Test
    public void android14DoesNotMeetPlatformBaseline() {
        final PlatformDevice device = new PlatformDevice(
                "Google", "google", "Pixel", "pixel", "pixel",
                "fingerprint", 34);
        final PlatformDriver driver = resolve(device, false);

        assertFalse(driver.supports(device));
    }

    @Test public void desktopReportUsesTheRuntimeMinimumWithoutDisablingSharedInput() {
        final PlatformDriver platform = resolve(device("Google", "google", "Pixel", "pixel", "pixel"), false);
        for (int sdk : new int[] {34, 35}) {
            final var snapshot = PlatformCapabilitySnapshot.capture(null, platform, sdk);
            for (var target : new PlatformCapabilityId[] {PlatformCapabilityId.DESKTOP_PHONE,
                    PlatformCapabilityId.DESKTOP_SIMULATED, PlatformCapabilityId.DESKTOP_WIRED,
                    PlatformCapabilityId.DESKTOP_WIRELESS}) {
                final var entry = snapshot.entry(target);
                assertEquals(target.name(), sdk == 34 ? PlatformCapabilityState.UNAVAILABLE
                        : PlatformCapabilityState.AVAILABLE, entry.state);
                if (sdk == 34) assertTrue(entry.detail.contains("API 35"));
            }
            assertEquals(PlatformCapabilityState.AVAILABLE,
                    snapshot.entry(PlatformCapabilityId.EXTERNAL_INPUT_ROUTING).state);
        }
    }

    private static PlatformDevice device(
            final String manufacturer,
            final String brand,
            final String model,
            final String device,
            final String product) {
        return new PlatformDevice(
                manufacturer, brand, model, device, product,
                "fingerprint", 36);
    }

    private static PlatformDriver resolve(
            final PlatformDevice device,
            final boolean nubiaFirmwareAvailable) {
        return PlatformDrivers.resolve(device, "", nubiaFirmwareAvailable);
    }
}
