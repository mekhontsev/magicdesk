package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.app.ActivityManager.RunningAppProcessInfo;
import android.graphics.Rect;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public final class FrameworkTaskObservationSourceTest {
    @Test public void immersiveProcessReadIsSharedAndOnlyRequestedForMatchableClients() {
        final var calls = new AtomicInteger();
        final var process = new RunningAppProcessInfo();
        process.uid = 10023;
        process.pid = 123;
        process.processName = "example.app";
        final var previous = new RunningAppProcessInfo();
        previous.uid = process.uid;
        previous.pid = 57;
        previous.processName = process.processName;
        final var otherProfile = new RunningAppProcessInfo();
        otherProfile.uid = 1010023;
        otherProfile.pid = 901;
        otherProfile.processName = process.processName;
        final Supplier<List<RunningAppProcessInfo>> reader =
                () -> { calls.incrementAndGet(); return Arrays.asList(process, null, previous, otherProfile); };
        assertEquals(Map.of(), FrameworkTaskObservationSource.immersiveProcessIds(List.of(), reader));
        assertEquals(Map.of(), FrameworkTaskObservationSource.immersiveProcessIds(List.of(
                client(1, false, 0, 10023, "example.app"),
                client(2, true, null, 10023, "example.app"),
                client(3, true, 0, -1, "example.app"),
                client(4, true, 0, 10023, null)), reader));
        assertEquals(0, calls.get());
        assertEquals(Map.of(5, 123, 6, 123, 9, 901), FrameworkTaskObservationSource.immersiveProcessIds(List.of(
                client(5, true, 0, 10023, "example.app"),
                client(6, true, 2, 10023, "example.app"),
                client(7, true, 0, 10099, "example.app"),
                client(8, true, 0, 10023, "example.app:other"),
                client(9, true, 0, 1010023, "example.app")), reader));
        assertEquals(1, calls.get());
    }

    private static FrameworkTaskSnapshot client(int id, boolean visible, Integer types, int uid, String process) {
        return new FrameworkTaskSnapshot(null, id, id, 2, 1, 5, 1, null, null, "", "",
                "example.app", "example.app", uid, process, new Rect(), visible, true, types);
    }

    @Test
    public void taskStackFingerprintIsStableForUnchangedSamples() {
        final List<FrameworkTaskSnapshot> first =
                Arrays.asList(
                        task(10, true, true, 1),
                        task(11, true, false, 5));
        final List<FrameworkTaskSnapshot> second =
                Arrays.asList(
                        task(10, true, true, 1),
                        task(11, true, false, 5));

        assertEquals(
                FrameworkTaskObservationSource.taskStackFingerprint(first),
                FrameworkTaskObservationSource.taskStackFingerprint(second));
    }

    @Test
    public void taskStackFingerprintDetectsUnreportedForegroundChange() {
        final List<Long> freeformForeground =
                FrameworkTaskObservationSource.taskStackFingerprint(Arrays.asList(
                        task(11, true, true, 5),
                        task(10, true, false, 1)));
        final List<Long> fullscreenForeground =
                FrameworkTaskObservationSource.taskStackFingerprint(Arrays.asList(
                        task(10, true, true, 1),
                        task(11, true, false, 5)));

        assertNotEquals(freeformForeground, fullscreenForeground);
    }

    @Test
    public void taskStackFingerprintDetectsModeAndVisibilityChanges() {
        final List<Long> original =
                FrameworkTaskObservationSource.taskStackFingerprint(
                        Collections.singletonList(
                                task(10, true, true, 5)));

        assertNotEquals(original,
                FrameworkTaskObservationSource.taskStackFingerprint(
                        Collections.singletonList(
                                task(10, true, true, 1))));
        assertNotEquals(original,
                FrameworkTaskObservationSource.taskStackFingerprint(
                        Collections.singletonList(
                                task(10, false, true, 5))));
    }

    @Test
    public void freeformBoundsAreObservedPerTaskNotPerSavedIdentity() {
        final Map<Integer, FrameworkTaskObservationSource.FreeformBoundsState>
                bounds = FrameworkTaskObservationSource.collectFreeformBounds(
                        Arrays.asList(
                                task(10, true, true, 5),
                                task(11, true, false, 5)));

        assertEquals(2, bounds.size());
        assertTrue(bounds.containsKey(Integer.valueOf(10)));
        assertTrue(bounds.containsKey(Integer.valueOf(11)));
        assertEquals("example.app",
                bounds.get(Integer.valueOf(10)).task.packageName);
    }

    @Test
    public void transientTopActivityDoesNotSuppressBoundsObservation() {
        final FrameworkTaskSnapshot task = task(
                10,
                "example.app",
                "android",
                "example.app/.MainActivity");
        final Map<Integer, FrameworkTaskObservationSource.FreeformBoundsState>
                bounds = FrameworkTaskObservationSource.collectFreeformBounds(
                        Collections.singletonList(task));

        assertTrue(bounds.containsKey(Integer.valueOf(10)));
        assertEquals(task, bounds.get(Integer.valueOf(10)).task);
    }

    @Test
    public void magicDeskInfrastructureIsNotAWindowBoundsSource() {
        final FrameworkTaskSnapshot task = task(
                10,
                BuildConfig.APPLICATION_ID,
                BuildConfig.APPLICATION_ID,
                BuildConfig.APPLICATION_ID + "/.DesktopShellActivity");

        assertFalse(FrameworkTaskObservationSource.collectFreeformBounds(
                Collections.singletonList(task)).containsKey(
                        Integer.valueOf(10)));
        assertFalse(FrameworkTaskObservationSource.isObservedApplication(task));
    }

    @Test
    public void fixturesShareApplicationModeAndBoundsObservation() {
        for (final String component : List.of(
                DesktopSelfTestComponents.FIXTURE_CLASS,
                DesktopSelfTestComponents.BROWSER_FIXTURE_CLASS)) {
            final FrameworkTaskSnapshot fixture = task(10,
                    BuildConfig.APPLICATION_ID, BuildConfig.APPLICATION_ID,
                    BuildConfig.APPLICATION_ID + "/" + component);
            assertTrue(FrameworkTaskObservationSource.isObservedApplication(fixture));
            assertTrue(FrameworkTaskObservationSource.collectFreeformBounds(
                    List.of(fixture)).containsKey(10));
        }
    }

    private static FrameworkTaskSnapshot task(
            final int taskId,
            final boolean visible,
            final boolean focused,
            final int windowingMode) {
        final FrameworkTaskSnapshot snapshot = new FrameworkTaskSnapshot(
                null,
                taskId,
                taskId,
                2,
                1,
                windowingMode,
                1,
                null,
                null,
                "",
                "",
                "example.app",
                "example.app",
                -1,
                null,
                new Rect(0, 0, 100, 100),
                visible,
                focused,
                Integer.valueOf(0));
        setBounds(snapshot.bounds, 0, 0, 100, 100);
        return snapshot;
    }

    private static FrameworkTaskSnapshot task(
            final int taskId,
            final String packageName,
            final String topPackage,
            final String componentName) {
        final FrameworkTaskSnapshot snapshot = new FrameworkTaskSnapshot(
                null,
                taskId,
                taskId,
                0,
                1,
                5,
                1,
                null,
                null,
                componentName,
                componentName,
                packageName,
                topPackage,
                -1,
                null,
                new Rect(0, 80, 600, 2300),
                true,
                true,
                Integer.valueOf(0));
        setBounds(snapshot.bounds, 0, 80, 600, 2300);
        return snapshot;
    }

    private static void setBounds(
            final Rect bounds,
            final int left,
            final int top,
            final int right,
            final int bottom) {
        bounds.left = left;
        bounds.top = top;
        bounds.right = right;
        bounds.bottom = bottom;
    }
}
