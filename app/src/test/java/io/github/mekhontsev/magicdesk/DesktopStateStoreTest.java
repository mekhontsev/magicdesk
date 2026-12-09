package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class DesktopStateStoreTest {
    private static AppReference app(final String name) {
        return new AppProfile(0, 0).reference(AppLaunchTarget.packageDefault(name));
    }

    @After
    public void restoreStorage() {
        DesktopStateStore.useStorageForTests(null);
    }

    @Test
    public void resetCompatibilityPersistsWithoutReplacingOtherState() throws Exception {
        final MemoryStorage storage = new MemoryStorage();
        DesktopStateStore.useStorageForTests(storage);
        assertTrue(DesktopStateStore.update(state -> {
            state.taskbarApps.add(app("example.application"));
            state.appPresentations.put(app("example.application").application,
                    new AppPresentationProfile(125));
            state.settings.keepDesktopAwake = true;
            state.settings.systemTheme = DesktopSystemThemeSession.Preference.LIGHT;
            state.settings.compatibility.put(DesktopCompatibilityPolicy.Option.FOCUS_REPAIR, false);
        }));
        assertTrue(MagicDeskSettings.resetCompatibilityOptions());
        DesktopStateStore.useStorageForTests(storage);
        assertTrue(MagicDeskSettings.load().compatibility.isEmpty());
        assertTrue(MagicDeskSettings.load().keepDesktopAwake);
        assertEquals(DesktopSystemThemeSession.Preference.LIGHT, MagicDeskSettings.load().systemTheme);
        assertTrue(DesktopStateStore.isPinned(app("example.application")));
        assertNotNull(DesktopStateStore.presentation(app("example.application").application));
    }

    @Test
    public void stateRoundTripPreservesDesktopConfiguration() throws Exception {
        final DesktopStateStore.State source = new DesktopStateStore.State();
        source.taskbarApps.add(app("example.application"));
        source.desktopPlacements.put(
                "file:Example.desktop",
                new GlobalDesktopPlacement(7500, 2500, 1, 2));
        source.appWindows.put(
                app("example.application"),
                new AppWindowState(
                        AppWindowState.Mode.FULLSCREEN,
                        new RelativeWindowBounds(8000, 1000, 4000, 6000)));
        source.appWindows.put(
                app("example.bounds"),
                new AppWindowState(
                        null,
                        new RelativeWindowBounds(1000, 2000, 3000, 4000)));
        source.appPresentations.put(
                app("example.application").application,
                new AppPresentationProfile(125));
        source.settings.taskbarAutoHide = true;
        source.settings.keepDesktopAwake = true;
        source.settings.keepScreenOn = true;
        source.settings.phoneFullscreenByDefault = true;
        source.settings.disableAdaptiveBrightness = true;
        source.settings.openTouchpadAutomatically = false;
        source.settings.keyboardOnAppDisplay = true;
        source.settings.compatibility.put(DesktopCompatibilityPolicy.Option.FOCUS_REPAIR, true);
        source.settings.openFilesWithSingleClick = true;

        final DisplayProfileStore.Profile profile =
                new DisplayProfileStore.Profile("display:primary");
        profile.dpi = 160;
        profile.dpiExplicit = true;
        profile.outputTiming = "2560x1440@120";
        profile.resetOutputModePending = true;
        profile.originProfileKey = "display:wired:monitor-A";
        profile.width = 2560;
        profile.height = 1440;
        source.displayProfiles.put(profile.key, profile);

        final DesktopStateStore.State decoded = DesktopStateStore.decode(
                DesktopStateStore.encode(source));

        assertEquals(source.taskbarApps, decoded.taskbarApps);
        assertEquals(
                new GlobalDesktopPlacement(7500, 2500, 1, 2),
                decoded.desktopPlacements.get("file:Example.desktop"));
        assertEquals(
                new AppWindowState(
                        AppWindowState.Mode.FULLSCREEN,
                        new RelativeWindowBounds(8000, 1000, 4000, 6000)),
                decoded.appWindows.get(app("example.application")));
        assertEquals(
                new AppWindowState(
                        null,
                        new RelativeWindowBounds(1000, 2000, 3000, 4000)),
                decoded.appWindows.get(app("example.bounds")));
        assertEquals(
                125,
                decoded.appPresentations.get(
                        app("example.application").application).scalePercent);
        assertTrue(decoded.settings.taskbarAutoHide);
        assertTrue(decoded.settings.keepDesktopAwake);
        assertTrue(decoded.settings.keepScreenOn);
        assertTrue(decoded.settings.phoneFullscreenByDefault);
        assertTrue(decoded.settings.copy().keepScreenOn);
        assertTrue(decoded.settings.copy().phoneFullscreenByDefault);
        assertTrue(decoded.settings.disableAdaptiveBrightness);
        assertFalse(decoded.settings.openTouchpadAutomatically);
        assertTrue(decoded.settings.keyboardOnAppDisplay);
        assertTrue(decoded.settings.copy().keyboardOnAppDisplay);
        assertEquals(Boolean.TRUE, decoded.settings.compatibility.get(DesktopCompatibilityPolicy.Option.FOCUS_REPAIR));
        assertTrue(decoded.settings.openFilesWithSingleClick);
        final DisplayProfileStore.Profile decodedProfile =
                decoded.displayProfiles.get("display:primary");
        assertEquals(160, decodedProfile.dpi);
        assertTrue(decodedProfile.dpiExplicit);
        assertEquals("2560x1440@120", decodedProfile.outputTiming);
        assertTrue(decodedProfile.resetOutputModePending);
        assertEquals(profile.originProfileKey, decodedProfile.originProfileKey);
        assertEquals(2560, decodedProfile.width);
        assertEquals(1440, decodedProfile.height);
    }

    @Test
    public void inputRelayPreferencePreservesUnsetAndExplicitOff() throws Exception {
        final MagicDeskSettings.Values defaults = MagicDeskSettings.Values.defaults();
        assertFalse(defaults.keepScreenOn);
        assertFalse(defaults.phoneFullscreenByDefault);
        assertFalse(defaults.disableAdaptiveBrightness);
        assertNull(MagicDeskSettings.Values.fromJson(defaults.toJson()).compatibility.get(DesktopCompatibilityPolicy.Option.FOCUS_REPAIR));
        defaults.compatibility.put(DesktopCompatibilityPolicy.Option.FOCUS_REPAIR, false);
        assertEquals(Boolean.FALSE, defaults.copy().compatibility.get(DesktopCompatibilityPolicy.Option.FOCUS_REPAIR));
        assertEquals(Boolean.FALSE,
                MagicDeskSettings.Values.fromJson(defaults.toJson()).compatibility.get(DesktopCompatibilityPolicy.Option.FOCUS_REPAIR));
    }

    @Test public void homePreferenceDefaultsToAttemptAndPreservesExplicitOff() throws Exception {
        final MagicDeskSettings.Values settings = MagicDeskSettings.Values.defaults();
        assertTrue(settings.requestHomeRole);
        assertTrue(MagicDeskSettings.Values.fromJson(new org.json.JSONObject()).requestHomeRole);
        settings.requestHomeRole = false;
        assertFalse(settings.copy().requestHomeRole);
        assertFalse(MagicDeskSettings.Values.fromJson(settings.toJson()).requestHomeRole);
    }

    @Test
    public void invalidEntriesAreIgnored() throws Exception {
        final DesktopStateStore.State decoded = DesktopStateStore.decode(
                "{\"format\":" + DesktopStateStore.FORMAT + ","
                        + "\"taskbar\":[\"\",\"bad package\"],"
                        + "\"desktopPlacements\":{"
                        + "\"bad\":[-1,0,1,1]},"
                        + "\"appWindows\":{"
                        + "\"bad package\":{\"mode\":\"windowed\"}},"
                        + "\"appPresentations\":{"
                        + "\"bad package\":100,"
                        + "\"" + BuildConfig.APPLICATION_ID + "\":100,"
                        + "\"example.too.small\":49,"
                        + "\"example.too.large\":201},"
                        + "\"displayProfiles\":{\"wrong-key\":{"
                        + "\"key\":\"display:primary\"}}}" );

        assertTrue(decoded.taskbarApps.isEmpty());
        assertTrue(decoded.desktopPlacements.isEmpty());
        assertTrue(decoded.appWindows.isEmpty());
        assertTrue(decoded.appPresentations.isEmpty());
        assertFalse(decoded.displayProfiles.containsKey("wrong-key"));
        assertTrue(decoded.settings.openTouchpadAutomatically);
        assertFalse(decoded.settings.keyboardOnAppDisplay);
        assertFalse(
                decoded.settings.disableAdaptiveBrightness);
        assertFalse(decoded.settings.openFilesWithSingleClick);
    }

    @Test(expected = org.json.JSONException.class)
    public void previousFormatIsRejected() throws Exception {
        DesktopStateStore.decode("{\"format\":1}");
    }

    @Test
    public void concurrentUpdatesDoNotLoseState() throws Exception {
        final MemoryStorage storage = new MemoryStorage();
        DesktopStateStore.useStorageForTests(storage);
        final int workerCount = 8;
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch complete = new CountDownLatch(workerCount);
        final List<Throwable> failures = Collections.synchronizedList(
                new ArrayList<>());
        for (int index = 0; index < workerCount; index++) {
            final String packageName = "example.application" + index;
            new Thread(() -> {
                try {
                    assertTrue(start.await(5L, TimeUnit.SECONDS));
                    assertTrue(DesktopStateStore.update(state ->
                            state.taskbarApps.add(app(packageName))));
                } catch (Throwable error) {
                    failures.add(error);
                } finally {
                    complete.countDown();
                }
            }).start();
        }

        start.countDown();
        assertTrue(complete.await(10L, TimeUnit.SECONDS));

        assertTrue(failures.toString(), failures.isEmpty());
        final List<AppReference> packages = DesktopStateStore.pins();
        assertEquals(workerCount, packages.size());
    }

    @Test
    public void failedWriteRollsBackInMemoryState() {
        final MemoryStorage storage = new MemoryStorage();
        DesktopStateStore.useStorageForTests(storage);
        assertTrue(DesktopStateStore.update(state ->
                state.taskbarApps.add(app("example.before"))));
        storage.failWrites = true;

        assertFalse(DesktopStateStore.update(state -> {
            state.taskbarApps.clear();
            state.taskbarApps.add(app("example.after"));
        }));

        assertEquals(
                Collections.singletonList(app("example.before")),
                DesktopStateStore.pins());
    }

    @Test
    public void reloadSerializesReadAndPublicationWithLocalSave() throws Exception {
        final MemoryStorage storage = new MemoryStorage();
        final AtomicBoolean holdNextRead = new AtomicBoolean();
        final CountDownLatch reading = new CountDownLatch(1);
        final CountDownLatch releaseRead = new CountDownLatch(1);
        DesktopStateStore.useStorageForTests(new DesktopStateStore.Storage() {
            @Override
            public String read() throws IOException {
                final String encoded = storage.read();
                if (holdNextRead.compareAndSet(true, false)) {
                    reading.countDown();
                    try {
                        if (!releaseRead.await(2L, TimeUnit.SECONDS)) {
                            throw new IOException("test read was not released");
                        }
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        throw new IOException(error);
                    }
                }
                return encoded;
            }

            @Override
            public void write(final String encoded) throws IOException {
                storage.write(encoded);
            }
        });
        assertTrue(DesktopStateStore.update(state ->
                state.taskbarApps.add(app("example.before"))));
        holdNextRead.set(true);
        final ExecutorService worker = Executors.newFixedThreadPool(2);
        final CountDownLatch updating = new CountDownLatch(1);
        final CountDownLatch mutated = new CountDownLatch(1);
        try {
            final var before = DesktopStateStore.publication();
            final Future<DesktopStateStore.Publication> reload = worker.submit(DesktopStateStore::reload);
            assertTrue(reading.await(2L, TimeUnit.SECONDS));
            final Future<Boolean> update = worker.submit(() -> {
                updating.countDown();
                return DesktopStateStore.update(state -> {
                    mutated.countDown();
                    state.taskbarApps.add(app("example.after"));
                });
            });
            assertTrue(updating.await(2L, TimeUnit.SECONDS));
            assertFalse(mutated.await(100L, TimeUnit.MILLISECONDS));
            releaseRead.countDown();
            assertEquals(before, reload.get(2L, TimeUnit.SECONDS));
            assertTrue(update.get(2L, TimeUnit.SECONDS));

            final List<AppReference> expected = List.of(app("example.before"), app("example.after"));
            assertEquals(expected, DesktopStateStore.pins());
            assertEquals(expected, DesktopStateStore.decode(storage.read()).taskbarApps);
        } finally {
            releaseRead.countDown();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(2L, TimeUnit.SECONDS));
        }
    }

    @Test
    public void uncommittedMutationDoesNotChangePublishedState() {
        DesktopStateStore.useStorageForTests(new MemoryStorage());
        assertTrue(DesktopStateStore.update(state ->
                state.taskbarApps.add(app("example.before"))));

        assertTrue(DesktopStateStore.update(state -> {
            state.taskbarApps.add(app("example.after"));
            assertEquals(List.of(app("example.before")), DesktopStateStore.pins());
        }));
        assertEquals(List.of(app("example.before"), app("example.after")), DesktopStateStore.pins());
    }

    @Test
    public void failedMutationAndEncodingLeavePublishedStateUnchanged() {
        DesktopStateStore.useStorageForTests(new MemoryStorage());
        assertTrue(DesktopStateStore.update(state ->
                state.taskbarApps.add(app("example.before"))));

        assertFalse(DesktopStateStore.update(state -> {
            state.taskbarApps.clear();
            throw new IllegalArgumentException("invalid mutation");
        }));
        assertFalse(DesktopStateStore.update(state -> {
            state.taskbarApps.clear();
            state.settings = null;
        }));
        assertEquals(List.of(app("example.before")), DesktopStateStore.pins());
    }

    @Test
    public void reloadPublishesValidExternalStateButKeepsStateOnInvalidInput() throws Exception {
        final MemoryStorage storage = new MemoryStorage();
        DesktopStateStore.useStorageForTests(storage);
        assertTrue(DesktopStateStore.update(state ->
                state.taskbarApps.add(app("example.before"))));
        final DesktopStateStore.State external = new DesktopStateStore.State();
        external.taskbarApps.add(app("example.external"));
        storage.write(DesktopStateStore.encode(external));

        final var local = DesktopStateStore.publication();
        final var imported = DesktopStateStore.reload();
        assertEquals(local.external() + 1, imported.external());
        assertEquals(imported, DesktopStateStore.reload());
        storage.write("{invalid");
        assertEquals(imported, DesktopStateStore.reload());
        assertEquals(List.of(app("example.external")), DesktopStateStore.pins());
    }

    @Test
    public void everyConsumerSeesTheSameCommittedWorkspaceChanges() throws Exception {
        final MemoryStorage storage = new MemoryStorage();
        storage.write("{ \"format\" : " + DesktopStateStore.FORMAT + " }");
        DesktopStateStore.useStorageForTests(storage);
        final var initial = DesktopStateStore.publication();
        final String original = storage.read();
        assertTrue(DesktopStateStore.update(state -> {}));
        assertEquals(original, storage.read());
        assertTrue(DesktopPreferences.setPinned(app("example.pin"), true));
        final var pins = DesktopStateStore.reload();
        assertEquals(new DesktopStateStore.Publication(initial.external(), initial.pins()+1, initial.placements()), pins);
        assertEquals(pins, DesktopStateStore.reload());
        storage.failWrites = true;
        assertFalse(DesktopPreferences.setPinned(app("example.pin"), false));
        assertEquals(pins, DesktopStateStore.publication());
        storage.failWrites = false;
        assertTrue(DesktopLayoutStore.put("widget:3", new GlobalDesktopPlacement(0,0,1,1)));
        assertEquals(new DesktopStateStore.Publication(pins.external(), pins.pins(), pins.placements()+1),
                DesktopStateStore.reload());
    }

    @Test
    public void profileCopiesDoNotExposeStoredMutableState() {
        final DisplayProfileStore.Profile source =
                new DisplayProfileStore.Profile("display:copy");
        source.dpi = 160;
        source.outputTiming = "1920x1080@60";
        source.resetOutputModePending = true;

        final DisplayProfileStore.Profile copy = DisplayProfileStore.copy(source);
        copy.dpi = 240;
        copy.outputTiming = null;
        copy.resetOutputModePending = false;

        assertEquals(160, source.dpi);
        assertEquals("1920x1080@60", source.outputTiming);
        assertTrue(source.resetOutputModePending);
    }

    @Test
    public void systemOutputResetRemainsPendingUntilConsumed() {
        final DisplayProfileStore.Profile profile =
                new DisplayProfileStore.Profile("display:one");
        profile.outputTiming = "1920x1080@60";

        DisplayProfileStore.setOutputTiming(profile, null);
        DisplayProfileStore.setOutputTiming(profile, null);

        assertNull(profile.outputTiming);
        assertTrue(profile.resetOutputModePending);

        DisplayProfileStore.setOutputTiming(profile, "2560x1440@60");

        assertEquals("2560x1440@60", profile.outputTiming);
        assertFalse(profile.resetOutputModePending);
    }

    @Test
    public void readsCannotMutateStoredState() {
        DesktopStateStore.useStorageForTests(new MemoryStorage());
        final var profile = new DisplayProfileStore.Profile("display");
        profile.dpi = 180;
        assertTrue(DesktopStateStore.update(state -> {
            state.taskbarApps.add(app("example.saved"));
            state.desktopPlacements.put("file:a", new GlobalDesktopPlacement(0, 0, 1, 1));
            state.displayProfiles.put(profile.key, profile);
            state.settings.keepDesktopAwake = true;
        }));

        DesktopStateStore.pins().clear();
        DesktopStateStore.placements().clear();
        DesktopStateStore.settings().keepDesktopAwake = false;
        DesktopStateStore.displayProfile("display").dpi = 90;
        assertTrue(DesktopStateStore.placements().containsKey("file:a"));
        assertTrue(DesktopStateStore.settings().keepDesktopAwake);
        assertEquals(180, DesktopStateStore.displayProfile("display").dpi);

        assertEquals(
                Collections.singletonList(app("example.saved")),
                DesktopStateStore.pins());
    }

    @Test
    public void loadingDefaultProfileDoesNotPersistIt() {
        final MemoryStorage storage = new MemoryStorage();
        DesktopStateStore.useStorageForTests(storage);

        final DisplayProfileStore.Profile profile =
                DisplayProfileStore.load("display:test", 160);

        assertEquals("display:test", profile.key);
        assertEquals(160, profile.dpi);
        assertTrue(storage.encoded.isEmpty());
        assertTrue(DisplayProfileStore.save(profile));
        assertFalse(storage.encoded.isEmpty());
    }

    private static RecentApplicationStore.Entry recipe(final String name) {
        return new RecentApplicationStore.Entry(new DesktopApplicationShortcut(name, "", name.toLowerCase(),
                null, "", DesktopLaunchMode.AUTO, false, DesktopExecBackend.TERMUX, false,
                "/data/data/com.termux/files/home").withGraphics(new GraphicalLaunchOptions(false, "")),
                "/termux/" + name + ".desktop", "com.termux", 100);
    }

    private static AppReference hosted(final RecentApplicationStore.Entry recipe) {
        return AppReference.hosted(new AppProfile(0, 0).reference(AppLaunchTarget.explicit(
                BuildConfig.APPLICATION_ID, X11Activity.class.getName(), "")), recipe.key());
    }

    @Test
    public void taskbarRecipesRoundTripOnlyUnderTheirOwnIdentity() throws Exception {
        final RecentApplicationStore.Entry gimp = recipe("GIMP");
        final DesktopStateStore.State source = new DesktopStateStore.State();
        source.taskbarApps.add(hosted(gimp));
        source.taskbarRecipes.put(gimp.key(), gimp);

        final DesktopStateStore.State decoded = DesktopStateStore.decode(DesktopStateStore.encode(source));
        assertEquals(source.taskbarApps, decoded.taskbarApps);
        assertEquals(gimp.key(), decoded.taskbarRecipes.get(gimp.key()).key());
        assertEquals("gimp", decoded.taskbarRecipes.get(gimp.key()).shortcut().exec);
        assertEquals("/termux/GIMP.desktop", decoded.taskbarRecipes.get(gimp.key()).sourcePath());

        // A recipe under another key would start a different command than the pin names.
        final String misfiled = DesktopStateStore.encode(source)
                .replace("\"" + gimp.key() + "\":", "\"" + "0".repeat(64) + "\":");
        assertTrue(DesktopStateStore.decode(misfiled).taskbarRecipes.isEmpty());
        assertEquals(source.taskbarApps, DesktopStateStore.decode(misfiled).taskbarApps);
    }

    @Test
    public void hostedApplicationsArePinnedWithTheirRecipeUntilUnpinned() throws Exception {
        final MemoryStorage storage = new MemoryStorage();
        DesktopStateStore.useStorageForTests(storage);
        final RecentApplicationStore.Entry gimp = recipe("GIMP");
        final RecentApplicationStore.Entry editor = recipe("Editor");
        final AppReference android = app("example.application");

        assertTrue(DesktopPreferences.setPinned(android, true));
        assertTrue(DesktopPreferences.setPinned(hosted(gimp), gimp, true));
        // A hosted application without its recipe cannot be pinned.
        assertFalse(DesktopPreferences.setPinned(hosted(editor), true));
        assertEquals(List.of(android, hosted(gimp)), DesktopPreferences.taskbarApps());
        assertEquals(gimp.key(), DesktopPreferences.taskbarRecipe(hosted(gimp)).key());
        assertNull(DesktopPreferences.taskbarRecipe(hosted(editor)));
        assertNull(DesktopPreferences.taskbarRecipe(android));

        // A retained recipe also allows unpinning without supplying it again, after a restart.
        DesktopStateStore.useStorageForTests(storage);
        assertEquals(List.of(android, hosted(gimp)), DesktopPreferences.taskbarApps());
        assertTrue(DesktopPreferences.canPin(hosted(gimp)));
        assertEquals(gimp.key(), DesktopPreferences.taskbarRecipe(hosted(gimp)).key());

        // Unpinning forgets the recipe; pinning again needs it.
        assertTrue(DesktopPreferences.setPinned(hosted(gimp), false));
        assertTrue(DesktopPreferences.taskbarRecipes().isEmpty());
        assertFalse(DesktopPreferences.setPinned(hosted(gimp), true));
        assertEquals(List.of(android), DesktopPreferences.taskbarApps());
    }

    private static final class MemoryStorage
            implements DesktopStateStore.Storage {
        String encoded = "";
        boolean failWrites;

        @Override
        public synchronized String read() {
            return encoded;
        }

        @Override
        public synchronized void write(final String value) throws IOException {
            if (failWrites) {
                throw new IOException("write failed");
            }
            encoded = value;
        }
    }
}
