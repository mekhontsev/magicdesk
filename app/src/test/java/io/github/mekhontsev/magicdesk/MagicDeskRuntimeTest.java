package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;


import java.util.concurrent.CompletableFuture;
import org.junit.After;
import org.junit.Test;

public final class MagicDeskRuntimeTest {
    private FakeBackend mAttached;
    private final DesktopWorkspaceRuntime workspace =
            new DesktopWorkspaceRuntime(DesktopDisplayTarget.wired(7));

    @After
    public void detachBackend() {
        MagicDeskRuntime.detach(mAttached);
    }

    @Test
    public void missingBackendUsesSafeDefaults() {
        final boolean[] parkingResult = {true};

        MagicDeskRuntime.parkDesktopTasks(
                DesktopDisplayTarget.wired(7), true, () -> { },
                success -> parkingResult[0] = success);
        final var released = MagicDeskRuntime.releaseDesktopWorkspace(workspace);

        assertFalse(MagicDeskRuntime.isSessionWakeLockHeld());
        assertFalse(MagicDeskRuntime.isPointerTransportReady(7));
        assertFalse(MagicDeskRuntime.isFullKeyboardShortcutMode());
        assertFalse(MagicDeskRuntime.showStart(7));
        assertFalse(MagicDeskRuntime.toggleDesktopWorkspace(7));
        assertFalse(MagicDeskRuntime.restoreLastVisibleWindows(7));
        assertFalse(MagicDeskRuntime.advanceAltTab(7, false));
        assertFalse(MagicDeskRuntime.finishAltTab(7));
        assertFalse(MagicDeskRuntime.cancelAltTab(7));
        assertFalse(MagicDeskRuntime.toggleShortcutHelp(7));
        assertFalse(MagicDeskRuntime.toggleStart(7));
        assertFalse(MagicDeskRuntime.toggleNotificationCenter(7));
        assertFalse(MagicDeskRuntime.toggleSystemPanel(7));
        assertFalse(MagicDeskRuntime.openSettings(7));
        assertFalse(parkingResult[0]);
        assertTrue(released.isDone() && !released.isCompletedExceptionally());
    }

    @Test
    public void activeBackendReceivesRuntimeOperations() {
        mAttached = new FakeBackend(true);
        MagicDeskRuntime.attach(mAttached);

        MagicDeskRuntime.refreshDesktopTasks();
        MagicDeskRuntime.refreshPlatformState();
        MagicDeskRuntime.refreshSettings(
                () -> mAttached.settingsRefreshCompleted = true);
        MagicDeskRuntime.releaseDesktopWorkspace(workspace)
                .thenRun(() -> mAttached.desktopReleaseCompleted = true);
        MagicDeskRuntime.releaseDisplayInput(7,
                ok -> mAttached.inputReleaseCompleted = ok);
        MagicDeskRuntime.preserveDesktopTasks(7);
        MagicDeskRuntime.clearParkedDesktopTasks();

        assertTrue(MagicDeskRuntime.isFullKeyboardShortcutMode());
        assertTrue(MagicDeskRuntime.showStart(7));
        assertTrue(MagicDeskRuntime.toggleDesktopWorkspace(7));
        assertTrue(MagicDeskRuntime.restoreLastVisibleWindows(7));
        assertTrue(MagicDeskRuntime.advanceAltTab(7, true));
        assertTrue(MagicDeskRuntime.finishAltTab(7));
        assertTrue(MagicDeskRuntime.cancelAltTab(7));
        assertTrue(MagicDeskRuntime.toggleShortcutHelp(7));
        assertTrue(MagicDeskRuntime.toggleStart(7));
        assertTrue(MagicDeskRuntime.toggleNotificationCenter(7));
        assertTrue(MagicDeskRuntime.toggleSystemPanel(7));
        assertTrue(MagicDeskRuntime.openSettings(7));
        assertTrue(mAttached.desktopTasksRefreshed);
        assertTrue(mAttached.platformStateRefreshed);
        assertTrue(mAttached.settingsRefreshed);
        assertTrue(mAttached.settingsRefreshCompleted);
        assertTrue(mAttached.desktopSessionReleased);
        assertTrue(mAttached.desktopReleaseCompleted);
        assertEquals(7, mAttached.inputReleaseDisplayId);
        assertTrue(mAttached.inputReleaseCompleted);
        assertEquals(7, mAttached.preservedDesktopDisplayId);
        assertTrue(mAttached.parkingCleared);
        assertTrue(mAttached.startShown);
        assertEquals(0x3ff, mAttached.uiCommands);
    }

    @Test
    public void inactiveBackendIsNotUsed() {
        mAttached = new FakeBackend(false);
        MagicDeskRuntime.attach(mAttached);

        MagicDeskRuntime.refreshDesktopTasks();

        assertFalse(MagicDeskRuntime.showStart(7));
        assertFalse(mAttached.desktopTasksRefreshed);
        assertFalse(mAttached.startShown);
    }

    @Test
    public void availableBackendWithoutTaskControllerUsesSafeDefaults() {
        mAttached = new FakeBackend(true);
        MagicDeskRuntime.attach(mAttached);
        final android.os.IBinder token = (android.os.IBinder)
                java.lang.reflect.Proxy.newProxyInstance(
                        android.os.IBinder.class.getClassLoader(),
                        new Class<?>[] {android.os.IBinder.class},
                        (proxy, method, args) -> null);
        final int[] callbacks = {0};

        MagicDeskRuntime.configureDesktopActivityInput(7, token);
        MagicDeskRuntime.prepareDesktopChromeHost(7, false, result -> {
            callbacks[0]++;
            assertFalse(result.success);
        });

        assertEquals(1, callbacks[0]);
    }

    @Test
    public void staleDetachDoesNotRemoveReplacementBackend() {
        final FakeBackend stale = new FakeBackend(true);
        mAttached = new FakeBackend(true);
        MagicDeskRuntime.attach(stale);
        MagicDeskRuntime.attach(mAttached);

        MagicDeskRuntime.detach(stale);

        assertTrue(MagicDeskRuntime.showStart(7));
        assertTrue(mAttached.startShown);
        assertFalse(stale.startShown);
    }

    @Test public void synchronousReleaseFailureIsDeliveredToAllWaiters() {
        var primary = new AssertionError("release");
        mAttached = new FakeBackend(true) {
            @Override public CompletableFuture<Void> releaseDesktopWorkspace(DesktopWorkspaceRuntime owner) {
                throw primary;
            }
        };
        MagicDeskRuntime.attach(mAttached);
        var released = MagicDeskRuntime.releaseDesktopWorkspace(workspace);
        var secondary = new IllegalStateException("cleanup");
        org.junit.Assert.assertSame(secondary, released.handle((unused, failure) -> {
            org.junit.Assert.assertSame(primary, failure);
            throw secondary;
        }).handle((unused, failure) -> failure.getCause()).join());
        org.junit.Assert.assertSame(primary, released.handle((unused, failure) -> failure).join());
    }

    private static class FakeBackend
            implements MagicDeskRuntimeBackend {
        private static final int workspaceDisplayId = 7;
        private final boolean mAvailable;
        private boolean desktopTasksRefreshed;
        private boolean platformStateRefreshed;
        private boolean settingsRefreshed;
        private boolean settingsRefreshCompleted;
        private boolean desktopSessionReleased;
        private boolean desktopReleaseCompleted;
        private int inputReleaseDisplayId = -1;
        private boolean inputReleaseCompleted;
        private int preservedDesktopDisplayId = -1;
        private boolean parkingCleared;
        private boolean startShown;
        private int uiCommands;
        private final DesktopTaskParkingRuntime mParking =
                new DesktopTaskParkingRuntime() {
                    @Override
                    public void park(
                            final DesktopDisplayTarget source,
                            final boolean remember,
                            final ReleasePreparation preparation,
                            final ResultCallback callback) {
                        if (callback != null) {
                            callback.onComplete(true);
                        }
                    }

                    @Override
                    public void preserve(final int displayId) {
                        preservedDesktopDisplayId = displayId;
                    }

                    @Override
                    public void onDesktopHostReady(final int displayId) {
                    }

                    @Override
                    public void clear() {
                        parkingCleared = true;
                    }
                };

        FakeBackend(final boolean available) {
            mAvailable = available;
        }

        @Override
        public boolean isAvailable() {
            return mAvailable;
        }

        @Override
        public boolean isDesktopRuntimeInitialized() {
            return true;
        }

        @Override
        public void prepareForStop(final Runnable completion) {
            completion.run();
        }

        @Override public void releaseDesktopRuntime() { desktopSessionReleased = true; }

        @Override
        public CompletableFuture<Void> releaseDesktopWorkspace(final DesktopWorkspaceRuntime owner) {
            assertEquals(workspaceDisplayId, owner.displayId);
            desktopSessionReleased = true;
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void refreshNotification() {
        }

        @Override
        public void setOperationStatus(final String status) {
        }

        @Override
        public void refreshDesktopTasks() {
            desktopTasksRefreshed = true;
        }

        @Override
        public void refreshPlatformState() {
            platformStateRefreshed = true;
        }

        @Override
        public void refreshSettings(final Runnable completion) {
            settingsRefreshed = true;
            if (completion != null) {
                completion.run();
            }
        }

        @Override
        public boolean isSessionWakeLockHeld() {
            return true;
        }

        @Override
        public void reconcileFailedDesktopLaunch(final int displayId) {
        }

        @Override
        public void scheduleLocalDesktopCleanup() {
        }

        @Override
        public boolean isPointerTransportReady(int displayId) {
            return true;
        }

        @Override
        public boolean isFullKeyboardShortcutMode() {
            return true;
        }

        @Override
        public DesktopPointerState getPointerState(
                final int displayId) {
            return new DesktopPointerState(
                    displayId, "test", true, true, true,
                    new PointerPosition(displayId, 10, 20));
        }

        @Override
        public DesktopInputDiagnostics.Snapshot
                captureInputDiagnostics() {
            return DesktopInputDiagnostics.Snapshot.unavailable();
        }

        @Override public int inputDisplayId() { return -1; }
        @Override public int readyInputDisplayId() { return -1; }
        @Override public boolean inputTransitioning() { return false; }
        @Override public String inputError() { return ""; }
        @Override public String inputKeyboardPlacementError() { return ""; }
        @Override public void showInputKeyboard(int id, TaskRepository.ActionCallback callback) {
            callback.onComplete(new TaskRepository.ActionResult(true, "keyboard show requested"));
        }
        @Override public long inputSelectionVersion() { return 0; }
        @Override public void releaseSelectedInput(int id, TaskRepository.ActionCallback callback) {
            callback.onComplete(new TaskRepository.ActionResult(true, "requested"));
        }
        @Override public DisplayInputRequests.Request selectInputDisplay(int id, long expectedVersion,
                TaskRepository.ActionCallback callback) {
            callback.onComplete(new TaskRepository.ActionResult(true, "requested"));
            return new DisplayInputRequests().begin(id, -1);
        }

        @Override
        public void releaseDisplayInput(
                final int displayId, final java.util.function.Consumer<Boolean> completion) {
            inputReleaseDisplayId = displayId;
            completion.accept(true);
        }

        @Override
        public boolean movePointer(
                final int displayId,
                final float deltaX,
                final float deltaY) {
            return true;
        }

        @Override
        public boolean setPointerButtonPressed(
                final int displayId,
                final int button,
                final boolean pressed) {
            return true;
        }

        @Override
        public boolean clickPointer(
                final int displayId, final int button) {
            return true;
        }

        @Override
        public boolean scrollPointer(
                final int displayId, final float amount) {
            return true;
        }

        @Override
        public boolean showStart(final int displayId) {
            assertEquals(7, displayId);
            startShown = true;
            return true;
        }

        @Override
        public boolean toggleDesktopWorkspace(final int displayId) {
            assertEquals(7, displayId);
            uiCommands |= 1;
            return true;
        }

        @Override
        public boolean toggleDesktopWorkspace(
                final int displayId,
                final TaskRepository.ActionCallback callback) {
            uiCommands |= 1;
            if (callback != null) {
                callback.onComplete(
                        new TaskRepository.ActionResult(true, "completed"));
            }
            return true;
        }

        @Override
        public boolean restoreLastVisibleWindows(final int displayId) {
            assertEquals(7, displayId);
            uiCommands |= 256;
            return true;
        }

        @Override
        public boolean advanceAltTab(final int displayId, final boolean reverse) {
            assertEquals(7, displayId);
            if (reverse) {
                uiCommands |= 2;
            }
            return true;
        }

        @Override
        public boolean finishAltTab(final int displayId) {
            assertEquals(7, displayId);
            uiCommands |= 4;
            return true;
        }

        @Override
        public boolean cancelAltTab(final int displayId) {
            assertEquals(7, displayId);
            uiCommands |= 8;
            return true;
        }

        @Override
        public boolean toggleShortcutHelp(final int displayId) {
            assertEquals(7, displayId);
            uiCommands |= 16;
            return true;
        }

        @Override
        public boolean toggleStart(final int displayId) {
            assertEquals(7, displayId);
            uiCommands |= 512;
            return true;
        }

        @Override
        public boolean toggleNotificationCenter(final int displayId) {
            assertEquals(7, displayId);
            uiCommands |= 32;
            return true;
        }

        @Override
        public boolean toggleSystemPanel(final int displayId) {
            assertEquals(7, displayId);
            uiCommands |= 64;
            return true;
        }

        @Override
        public boolean openSettings(final int displayId) {
            assertEquals(7, displayId);
            uiCommands |= 128;
            return true;
        }

        @Override
        public DesktopTaskRuntime desktopTasks(final int displayId) {
            return null;
        }

        @Override
        public void desktopTransitionFinished() { }

        @Override
        public DesktopTaskParkingRuntime desktopTaskParking() {
            return mParking;
        }
    }
}
