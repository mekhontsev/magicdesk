package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import io.github.mekhontsev.magicdesk.platform.android.GenericAndroidPlatformDriver;

import org.junit.Test;

import java.util.Collections;
import java.util.Set;

public final class PlatformCompositionTest {
    @Test
    public void onlySelectedProviderIsCalledForEachComponent() {
        var android = new GenericAndroidPlatformDriver();
        for (boolean overridden : new boolean[]{false, true}) {
            final var calls = new java.util.ArrayList<String>();
            final var accessors = Set.of("windowing", "pointer", "projection", "phoneUi",
                    "backgroundWork", "diagnostics", "audioCapture", "additionalLaunchTargets");
            final PlatformDriver baseline = (PlatformDriver) java.lang.reflect.Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{PlatformDriver.class}, (proxy, method, args) -> {
                        if (accessors.contains(method.getName())) calls.add("android:" + method.getName());
                        return method.invoke(android, args);
                    });
            final PlatformExtension extension = (PlatformExtension) java.lang.reflect.Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{PlatformExtension.class}, (proxy, method, args) -> {
                        if (accessors.contains(method.getName())) {
                            calls.add("extension:" + method.getName());
                            return PlatformDriver.class.getMethod(method.getName()).invoke(android);
                        }
                        return switch (method.getName()) {
                            case "components" -> overridden ? java.util.EnumSet.allOf(PlatformComponent.class) : Set.of();
                            case "id", "componentEvidence" -> "fixture";
                            case "extendFeatures" -> args[0];
                            default -> throw new AssertionError(method);
                        };
                    });
            var driver = ComposedPlatformDriver.compose(baseline, extension, PlatformMatch.matched("fixture"));
            driver.windowing(); driver.pointer(); driver.projection(); driver.phoneUi(); driver.backgroundWork();
            driver.diagnostics(); driver.audioCapture(); driver.additionalLaunchTargets();
            assertEquals(accessors.size(), calls.size());
            assertEquals(accessors.stream().map(n -> (overridden ? "extension:" : "android:") + n)
                    .collect(java.util.stream.Collectors.toSet()), Set.copyOf(calls));
        }
    }

    @Test
    public void partialExtensionOverridesOnlyDeclaredComponent() {
        final PlatformDriver baseline = new GenericAndroidPlatformDriver();
        final PlatformPointerDriver pointer = new TestPointerDriver();
        final PlatformExtension extension = extension(
                Set.of(PlatformComponent.POINTER), pointer);

        final PlatformDriver composed = ComposedPlatformDriver.compose(
                baseline, extension, PlatformMatch.matched("fixture marker"));

        assertSame(pointer, composed.pointer());
        assertSame(baseline.projection(), composed.projection());
        assertEquals("fixture", composed.selection()
                .provider(PlatformComponent.POINTER).id);
        assertEquals("android", composed.selection()
                .provider(PlatformComponent.PROJECTION).id);
    }

    @Test
    public void undeclaredImplementationDoesNotLeakIntoComposition() {
        final PlatformDriver baseline = new GenericAndroidPlatformDriver();
        final PlatformDriver composed = ComposedPlatformDriver.compose(
                baseline,
                extension(Collections.emptySet(), new TestPointerDriver()),
                PlatformMatch.matched("fixture marker"));

        assertSame(baseline.pointer(), composed.pointer());
    }

    @Test
    public void declaredComponentRequiresImplementation() {
        final PlatformDriver composed = ComposedPlatformDriver.compose(
                new GenericAndroidPlatformDriver(),
                extension(Set.of(PlatformComponent.POINTER), null),
                PlatformMatch.matched("fixture marker"));

        assertThrows(IllegalStateException.class, composed::pointer);
    }

    @Test
    public void capabilityProbeIsolatesBrokenOptionalComponent() {
        final PlatformPointerDriver brokenPointer =
                new TestPointerDriver() {
                    @Override
                    public boolean isAvailable() {
                        throw new IllegalStateException("fixture failure");
                    }
                };
        final PlatformDriver composed = ComposedPlatformDriver.compose(
                new GenericAndroidPlatformDriver(),
                extension(Set.of(PlatformComponent.POINTER), brokenPointer),
                PlatformMatch.matched("fixture marker"));

        final PlatformCapabilitySnapshot.Entry entry =
                PlatformCapabilitySnapshot.capture(null, composed, 35).entry(
                        PlatformCapabilityId.POINTER_OBSERVATION);

        assertEquals(PlatformCapabilityState.BROKEN, entry.state);
        assertEquals("fixture", entry.providerId);
        assertEquals("fixture failure", entry.detail);
    }

    private static PlatformExtension extension(
            final Set<PlatformComponent> components,
            final PlatformPointerDriver pointer) {
        return new PlatformExtension() {
            @Override
            public String id() {
                return "fixture";
            }

            @Override
            public String name() {
                return "Fixture firmware";
            }

            @Override
            public PlatformMatch match(final PlatformDevice device) {
                return PlatformMatch.matched("fixture marker");
            }

            @Override
            public Set<PlatformComponent> components() {
                return components;
            }

            @Override
            public PlatformFeatures extendFeatures(
                    final PlatformFeatures baseline) {
                return baseline;
            }

            @Override
            public PlatformPointerDriver pointer() {
                return pointer;
            }
        };
    }

    private static class TestPointerDriver
            implements PlatformPointerDriver {
        @Override
        public boolean isAvailable() {
            return true;
        }

    }
}
