package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class DesktopHomeRoleLeaseTest {
    private static final String MAGICDESK =
            "io.github.mekhontsev.magicdesk";
    private static final String LAUNCHER = "com.example.launcher";
    private static final String SECONDARY = LAUNCHER + "/.SecondaryHome";

    private MemoryStorage mStorage;
    private FakeBackend mBackend;

    @Before
    public void setUp() {
        mStorage = new MemoryStorage();
        mBackend = new FakeBackend(LAUNCHER);
        DesktopHomeRoleLease.useForTests(mStorage, mBackend);
    }

    @After
    public void tearDown() {
        DesktopHomeRoleLease.useForTests(null, null);
    }

    @Test
    public void foreignHomeRequiresExactUserComponentAndActivePhoneLease() throws Exception {
        final DesktopDisplayTarget phone = DesktopDisplayTarget.phone();
        final String component = LAUNCHER + "/.Launcher";
        final var lease = acquire(phone).state;
        assertSame(phone, lease.phoneHomeForLauncher(lease.userId, component));
        assertNull(lease.phoneHomeForLauncher(lease.userId + 1, component));
        assertNull(lease.phoneHomeForLauncher(lease.userId, SECONDARY));
        assertNull(lease.withPhase(DesktopHomeRoleLease.Phase.PREPARED)
                .phoneHomeForLauncher(lease.userId, component));
        assertNull(lease.withTargets(lease.targets, 0).phoneHomeForLauncher(lease.userId, component));
        assertNull(lease.withTargets(List.of(DesktopDisplayTarget.simulated(7)), -1)
                .phoneHomeForLauncher(lease.userId, component));
        var independent = new DesktopHomeRoleLease.State(lease.userId, lease.previousHome, "",
                lease.targets, lease.policy, lease.compatibility, lease.phase, -1, false);
        assertNull(independent.phoneHomeForLauncher(lease.userId, component));
    }

    @Test
    public void chromeHomeRequiresPositivePlacementEvidence() {
        String launcher = LAUNCHER + "/.Launcher";
        assertTrue(ShellPhoneChromeHome.matches(42, 42, 0, 2, 0, launcher, launcher));
        assertFalse(ShellPhoneChromeHome.matches(42, 1, 0, 2, 0, launcher, launcher));
        assertFalse(ShellPhoneChromeHome.matches(-1, -1, 0, 2, 0, launcher, launcher));
        assertFalse(ShellPhoneChromeHome.matches(42, 42, 7, 2, 0, launcher, launcher));
        assertFalse(ShellPhoneChromeHome.matches(42, 42, 0, 1, 0, launcher, launcher));
        assertFalse(ShellPhoneChromeHome.matches(42, 42, 0, 2, -1, launcher, launcher));
        assertFalse(ShellPhoneChromeHome.matches(42, 42, 0, 2, 0, launcher, SECONDARY));
    }

    @Test
    public void stateRetainsCompleteBindingAcrossPhaseChanges() throws Exception {
        final DesktopDisplayTarget original = DesktopDisplayTarget.simulated(7)
                .withProfile("display:simulated:workspace");
        final DesktopHomeRoleLease.AcquireResult result = acquire(original);
        assertSame(original, result.state.targetForDisplay(original.workspaceDisplayId));
        final DesktopHomeRoleLease.State releasing = result.state.withPhase(
                DesktopHomeRoleLease.Phase.RELEASING);
        assertSame(original, releasing.targetForDisplay(original.workspaceDisplayId));
        final DesktopDisplayTarget differentOutput = DesktopDisplayTarget.restore(
                DesktopDisplayOutput.Kind.SIMULATED, 7, 8,
                "display:simulated:workspace",
                DesktopDisplayOutput.ActivationSource.MAGICDESK_REQUESTED);
        assertFalse(releasing.matches(differentOutput));
        assertTrue(releasing.matches(original.withProfile("display:simulated:updated")));
    }

    @Test
    public void preparationEnablesSurfacesWithoutTakingHome() throws Exception {
        final DesktopHomeRoleLease.AcquireResult preparation =
                DesktopHomeRoleLease.prepare(
                        DesktopDisplayTarget.simulated(7), DesktopSessionPolicy.USER,
                        DesktopCompatibilityPolicy.NONE);
        assertEquals(LAUNCHER, mBackend.homePackage);
        assertEquals(DesktopHomeSurfaceRouter.Surface.LAUNCHER, mBackend.homeSurface);
        assertEquals(DesktopHomeRoleLease.Phase.PREPARED, mStorage.state.phase);
        assertFalse(DesktopHomeRoleLease.isPhoneOverviewRoutingActive());
        assertFalse(mBackend.primaryHomePresented);
        final int selections = mBackend.surfaceSelections;

        DesktopHomeRoleLease.activate(preparation);

        assertEquals(MAGICDESK, mBackend.homePackage);
        assertEquals(selections, mBackend.surfaceSelections);
        assertEquals(DesktopHomeRoleLease.Phase.ACTIVE, mStorage.state.phase);
    }

    @Test
    public void compatibilityIsLatchedThroughReuseAndRelease() throws Exception {
        final DesktopDisplayTarget target = DesktopDisplayTarget.simulated(7);
        final DesktopCompatibilityPolicy selected = DesktopCompatibilityPolicy.NONE
                .with(DesktopCompatibilityPolicy.Option.FOCUS_REPAIR, true)
                .with(DesktopCompatibilityPolicy.Option.PHONE_TASK_RECOVERY, true);
        final DesktopHomeRoleLease.AcquireResult preparation = DesktopHomeRoleLease.prepare(
                target, DesktopSessionPolicy.USER, selected);
        assertSame(selected, preparation.state.compatibility);
        DesktopHomeRoleLease.activate(preparation);
        assertSame(selected, mStorage.state.compatibility);
        final DesktopHomeRoleLease.AcquireResult reused = DesktopHomeRoleLease.prepare(
                target, DesktopSessionPolicy.USER, DesktopCompatibilityPolicy.NONE);
        assertSame(selected, reused.state.compatibility);
        DesktopHomeRoleLease.releaseForSessionClose(target);
        assertSame(selected, mStorage.state.compatibility);
        assertEquals(DesktopHomeRoleLease.Phase.RELEASING, mStorage.state.phase);
    }

    @Test
    public void abandonedPreparationDisablesComponentsWithoutClaimingHome() throws Exception {
        final DesktopHomeRoleLease.AcquireResult preparation =
                DesktopHomeRoleLease.prepare(
                        DesktopDisplayTarget.simulated(7), DesktopSessionPolicy.USER,
                        DesktopCompatibilityPolicy.NONE);
        DesktopHomeRoleLease.releaseAfterFailedStart(preparation);
        assertEquals(0, mBackend.setCalls);
        assertNull(mBackend.homeSurface);
        assertNull(mStorage.state);
    }

    @Test
    public void acquirePersistsPreviousHomeBeforeClaimingRole()
            throws Exception {
        final DesktopHomeRoleLease.AcquireResult result =
                acquire(
                        DesktopDisplayTarget.simulated(7));

        assertTrue(result.created);
        assertEquals(MAGICDESK, mBackend.homePackage);
        assertEquals(LAUNCHER, mStorage.state.previousHome.packageName);
        assertEquals(
                LAUNCHER + "/.Launcher",
                mStorage.state.previousHome.componentName);
        assertEquals(
                AndroidHomeSelection.Availability.DECLARED,
                mStorage.state.previousHome.availability);
        assertEquals(42, mStorage.state.previousHome.packageVersionCode);
        assertEquals(DesktopHomeRoleLease.Phase.ACTIVE, mStorage.state.phase);
        assertTrue(DesktopHomeRoleLease.isPhoneOverviewRoutingActive());
        assertTrue(mBackend.stateWasPreparedBeforeSet);
        assertEquals(
                DesktopHomeSurfaceRouter.Surface.LAUNCHER,
                mBackend.homeSurface);
        assertFalse(mBackend.primaryHomePresented);
    }

    @Test
    public void phoneTargetMakesDesktopThePrimaryHome() throws Exception {
        acquire(DesktopDisplayTarget.phone());

        assertEquals(
                DesktopHomeSurfaceRouter.Surface.DESKTOP,
                mBackend.homeSurface);
        assertTrue(DesktopHomeRoleLease.isActiveForDisplay(0));
        assertFalse(DesktopHomeRoleLease.isActiveForDisplay(7));
        assertEquals(
                DesktopHomeSurfaceRouter.Surface.DESKTOP,
                mBackend.presentedSurface);
    }

    @Test
    public void isolatedPhoneTargetStillPresentsDesktopHome()
            throws Exception {
        final DesktopDisplayTarget target = DesktopDisplayTarget.phone();
        acquire(
                target,
                DesktopSessionPolicy.ISOLATED_SELF_TEST);

        assertTrue(mBackend.primaryHomePresented);
        assertEquals(
                DesktopHomeSurfaceRouter.Surface.DESKTOP,
                mBackend.presentedSurface);

        assertTrue(DesktopHomeRoleLease.release(target));

        assertEquals(LAUNCHER, mBackend.homePackage);
        assertEquals(LAUNCHER, mBackend.presentedHomePackage);
        assertEquals(
                List.of(
                        "home:" + LAUNCHER,
                        "surface:disabled",
                        "present:" + LAUNCHER),
                mBackend.releaseCalls);
    }

    @Test
    public void acquireIsIdempotentForSameTarget() throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));

        final DesktopHomeRoleLease.AcquireResult result =
                acquire(
                        DesktopDisplayTarget.simulated(7));

        assertFalse(result.created);
        assertEquals(1, mBackend.setCalls);
    }

    @Test
    public void acquirePersistsSessionPolicy() throws Exception {
        acquire(
                DesktopDisplayTarget.simulated(7),
                DesktopSessionPolicy.ISOLATED_SELF_TEST);

        assertTrue(DesktopHomeRoleLease.isActiveForDisplay(7));
        assertFalse(DesktopHomeRoleLease.isActiveForDisplay(8));
        assertEquals(
                DesktopSessionPolicy.ISOLATED_SELF_TEST,
                mStorage.state.policy);
        assertEquals(
                DesktopSessionPolicy.ISOLATED_SELF_TEST,
                mStorage.state.withPhase(
                        DesktopHomeRoleLease.Phase.RELEASING).policy);
        assertFalse(mBackend.primaryHomePresented);
    }

    @Test
    public void resumedPreparedClaimIsOwnedByCurrentAcquisition()
            throws Exception {
        mStorage.state = new DesktopHomeRoleLease.State(
                0,
                homeSelection(LAUNCHER),
                SECONDARY,
                DesktopDisplayTarget.simulated(7),
                DesktopSessionPolicy.USER,
                DesktopCompatibilityPolicy.NONE,
                DesktopHomeRoleLease.Phase.PREPARED);

        final DesktopHomeRoleLease.AcquireResult result =
                acquire(
                        DesktopDisplayTarget.simulated(7));

        assertTrue(result.created);
        DesktopHomeRoleLease.releaseAfterFailedStart(result);
        assertEquals(LAUNCHER, mBackend.homePackage);
        assertNull(mBackend.homeSurface);
        assertNull(mStorage.state);
    }

    @Test
    public void homeIsSharedUntilTheLastWorkspaceCloses() throws Exception {
        final var first = DesktopDisplayTarget.simulated(7);
        final var second = DesktopDisplayTarget.phone();
        acquire(first);
        acquire(second);
        assertEquals(1, mBackend.setCalls);
        assertEquals(List.of(first, second), mStorage.state.targets);
        DesktopHomeRoleLease.releaseForSessionClose(first);
        assertEquals(MAGICDESK, mBackend.homePackage);
        assertTrue(DesktopHomeRoleLease.isActiveForDisplay(0));
        assertFalse(DesktopHomeRoleLease.isActiveForDisplay(7));
        assertNull(DesktopHomeRoleLease.finishSessionClose(first));
        assertEquals(List.of(second), mStorage.state.targets);
        DesktopHomeRoleLease.releaseForSessionClose(second);
        assertEquals(LAUNCHER, mBackend.homePackage);
        DesktopHomeRoleLease.finishSessionClose(second);
        assertNull(mStorage.state);
    }

    @Test
    public void failedClaimRestoresPreviousHomeAndRetainsIndependentSession() throws Exception {
        mBackend.failMagicDeskClaim = true;
        final var result = acquire(DesktopDisplayTarget.simulated(7));
        assertFalse(result.state.homeRole);
        assertEquals(DesktopHomeRoleLease.Phase.ACTIVE, mStorage.state.phase);
        assertEquals(LAUNCHER, mBackend.homePackage);
        assertEquals(SECONDARY, mBackend.secondaryHome);
        assertNull(mBackend.homeSurface);
        assertFalse(mBackend.primaryHomePresented);
        assertFalse(DesktopHomeRoleLease.isPhoneOverviewRoutingActive());
    }

    @Test
    public void releaseTransfersHomeAndClearsLease() throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));

        assertTrue(DesktopHomeRoleLease.release(
                DesktopDisplayTarget.simulated(7)));

        assertEquals(LAUNCHER, mBackend.homePackage);
        assertEquals(LAUNCHER, mBackend.presentedHomePackage);
        assertNull(mStorage.state);
        assertEquals(
                List.of(
                        "home:" + LAUNCHER,
                        "surface:disabled",
                        "present:" + LAUNCHER),
                mBackend.releaseCalls);
    }

    @Test
    public void sessionClosePresentsRestoredHomeOnlyAfterTeardown()
            throws Exception {
        acquire(DesktopDisplayTarget.phone());

        DesktopHomeRoleLease.releaseForSessionClose(DesktopDisplayTarget.phone());

        assertEquals(LAUNCHER, mBackend.homePackage);
        assertEquals(MAGICDESK, mBackend.presentedHomePackage);
        assertEquals(List.of("home:" + LAUNCHER), mBackend.releaseCalls);
        assertEquals(DesktopHomeRoleLease.Phase.RELEASING, mStorage.state.phase);
        assertEquals(DesktopHomeSurfaceRouter.Surface.DESKTOP, mBackend.homeSurface);
        assertFalse(DesktopHomeRoleLease.isPhoneOverviewRoutingActive());
        assertTrue(DesktopHomeRoleLease.isReleasingForDisplay(0));
        assertFalse(DesktopHomeRoleLease.isActiveForDisplay(0));

        final DesktopHomeRoleLease.RestoredHomePresentation presentation =
                DesktopHomeRoleLease.finishSessionClose(DesktopDisplayTarget.phone());
        assertNull(mStorage.state);
        assertNull(mBackend.homeSurface);

        DesktopHomeRoleLease.presentRestoredHome(presentation);

        assertEquals(LAUNCHER, mBackend.presentedHomePackage);
        assertEquals("present:" + LAUNCHER,
                mBackend.releaseCalls.get(mBackend.releaseCalls.size() - 1));
    }

    @Test
    public void acquireAndReleasePreserveMissingRoleHolder()
            throws Exception {
        mBackend.homePackage = "";

        final DesktopHomeRoleLease.AcquireResult result =
                acquire(
                        DesktopDisplayTarget.phone());

        assertTrue(result.created);
        assertEquals("", result.state.previousHome.packageName);
        assertEquals(
                AndroidHomeSelection.Availability.NONE,
                result.state.previousHome.availability);
        assertEquals(MAGICDESK, mBackend.homePackage);

        assertTrue(DesktopHomeRoleLease.release(
                DesktopDisplayTarget.phone()));
        assertEquals("", mBackend.homePackage);
        assertEquals(List.of(
                        "home:<none>",
                        "surface:disabled",
                        "present:<none>"),
                mBackend.releaseCalls);
        assertNull(mStorage.state);
    }

    @Test
    public void isolatedExternalClosePresentsHomeAfterTeardown()
            throws Exception {
        final DesktopDisplayTarget target =
                DesktopDisplayTarget.simulated(7);
        acquire(
                target,
                DesktopSessionPolicy.ISOLATED_SELF_TEST);

        DesktopHomeRoleLease.releaseForSessionClose(target);

        assertNull(mBackend.presentedHomePackage);
        assertTrue(DesktopHomeRoleLease.isReleasingForDisplay(7));
        assertFalse(DesktopHomeRoleLease.isReleasingForDisplay(0));
        assertFalse(DesktopHomeRoleLease.isActiveForDisplay(7));
        assertEquals(DesktopHomeRoleLease.Phase.RELEASING, mStorage.state.phase);
        assertEquals(List.of("home:" + LAUNCHER), mBackend.releaseCalls);
        final DesktopHomeRoleLease.RestoredHomePresentation presentation =
                DesktopHomeRoleLease.finishSessionClose(target);
        DesktopHomeRoleLease.presentRestoredHome(presentation);
        assertEquals(LAUNCHER, mBackend.presentedHomePackage);
        assertFalse(DesktopHomeRoleLease.isReleasingForDisplay(7));
        assertEquals(List.of("home:" + LAUNCHER, "surface:disabled",
                "present:" + LAUNCHER), mBackend.releaseCalls);
    }

    @Test
    public void releaseRejectsDifferentTarget() throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));

        try {
            DesktopHomeRoleLease.release(
                    DesktopDisplayTarget.wired(8));
            fail("mismatched release must be rejected");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("target mismatch"));
        }

        assertEquals(MAGICDESK, mBackend.homePackage);
        assertEquals(DesktopHomeRoleLease.Phase.ACTIVE, mStorage.state.phase);
    }

    @Test
    public void releaseRestoresPreviousRoleHolder() throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));

        DesktopHomeRoleLease.release(
                DesktopDisplayTarget.simulated(7));

        assertEquals(LAUNCHER, mBackend.homePackage);
        assertNull(mBackend.homeSurface);
        assertNull(mStorage.state);
    }

    @Test
    public void releaseRestoresHomeWhenSurfaceQuiesceFails()
            throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));
        mBackend.failHomeSurfaceDisable = true;

        try {
            DesktopHomeRoleLease.release(DesktopDisplayTarget.simulated(7));
            fail("disabling our HOME surfaces is required");
        } catch (IOException expected) {
            assertEquals(LAUNCHER, mBackend.homePackage);
            assertEquals(DesktopHomeRoleLease.Phase.RELEASING, mStorage.state.phase);
        }
    }

    @Test
    public void interruptedReleaseRemainsRecoverableWithoutReclaimingHome()
            throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));
        mBackend.failHomeSurfaceDisable = true;

        try {
            DesktopHomeRoleLease.release(
                    DesktopDisplayTarget.simulated(7));
            fail("HOME surface disable failure expected");
        } catch (IOException expected) {
            assertEquals(LAUNCHER, mBackend.homePackage);
            assertEquals(
                    DesktopHomeRoleLease.Phase.RELEASING,
                    mStorage.state.phase);
        }

        mBackend.failHomeSurfaceDisable = false;
        assertTrue(DesktopHomeRoleLease.reconcile(false));
        assertEquals(LAUNCHER, mBackend.homePackage);
        assertNull(mStorage.state);
    }

    @Test
    public void releasePreservesAUserSelectedThirdPartyHome()
            throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));
        mBackend.homePackage = "com.example.otherhome";

        assertTrue(DesktopHomeRoleLease.release(
                DesktopDisplayTarget.simulated(7)));

        assertEquals("com.example.otherhome", mBackend.homePackage);
        assertEquals("com.example.otherhome", mBackend.presentedHomePackage);
        assertNull(mBackend.homeSurface);
        assertNull(mStorage.state);
    }

    @Test
    public void sessionLossRestoresOwnedHomeLease() throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));

        assertTrue(DesktopHomeRoleLease.releaseAfterSessionLoss(7));

        assertFalse(DesktopHomeRoleLease.isPhoneOverviewRoutingActive());
        assertEquals(
                DesktopHomeRoleLease.Phase.RELEASING,
                mStorage.lastWrittenPhase);
        assertEquals(LAUNCHER, mBackend.homePackage);
        assertNull(mBackend.homeSurface);
        assertNull(mStorage.state);
    }

    @Test
    public void startupReconciliationRetainsLiveActiveLease()
            throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));

        assertFalse(DesktopHomeRoleLease.reconcile(true));

        assertEquals(MAGICDESK, mBackend.homePackage);
        assertEquals(DesktopHomeRoleLease.Phase.ACTIVE, mStorage.state.phase);
    }

    @Test
    public void startupReconciliationRestoresStaleActiveLease()
            throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));

        assertTrue(DesktopHomeRoleLease.reconcile(false));

        assertEquals(LAUNCHER, mBackend.homePackage);
        assertNull(mBackend.homeSurface);
        assertNull(mStorage.state);
    }

    @Test
    public void startupRelinquishRetainsSecondaryRecoveryWithoutChangingRole()
            throws Exception {
        acquire(DesktopDisplayTarget.phone());

        assertTrue(DesktopHomeRoleLease.markStartupRelinquished());

        assertEquals(MAGICDESK, mBackend.homePackage);
        assertEquals(DesktopHomeRoleLease.Phase.STARTUP_RELINQUISHED, mStorage.state.phase);
        assertEquals(SECONDARY, mStorage.state.previousSecondaryHome);
        assertTrue(mBackend.releaseCalls.isEmpty());
    }

    @Test
    public void startupRelinquishDoesNotRequireStoredLease()
            throws Exception {
        assertFalse(DesktopHomeRoleLease.markStartupRelinquished());
        assertNull(mStorage.state);
    }

    @Test
    public void newSessionCanAcquireHomeAfterStartupRecovery() throws Exception {
        acquire(DesktopDisplayTarget.phone());
        DesktopHomeRoleLease.markStartupRelinquished();
        assertFalse(DesktopHomeRoleLease.isActiveForDisplay(0));
        // Disabling our components returns HOME to the system outside the
        // shell-backed lease. A later explicit start owns a new lease.
        mBackend.homePackage = LAUNCHER;
        DesktopHomeRoleLease.reconcile(false);
        final DesktopHomeRoleLease.AcquireResult prepared = DesktopHomeRoleLease.prepare(
                DesktopDisplayTarget.phone(), DesktopSessionPolicy.USER,
                DesktopCompatibilityPolicy.NONE);
        assertFalse(DesktopHomeRoleLease.isActiveForDisplay(0));
        DesktopHomeRoleLease.activate(prepared);
        assertTrue(DesktopHomeRoleLease.isActiveForDisplay(0));
        assertEquals(LAUNCHER, DesktopHomeRoleLease.snapshot().previousHome.packageName);
    }

    @Test
    public void startAfterRestartFinishesTheEarlierProcessLease() throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));
        DesktopHomeRoleLease.markStartupRelinquished();
        // Disabling our components returned primary HOME at startup; no reconciliation ran yet.
        mBackend.homePackage = LAUNCHER;
        final DesktopHomeRoleLease.AcquireResult prepared = DesktopHomeRoleLease.prepare(
                DesktopDisplayTarget.simulated(7), DesktopSessionPolicy.USER,
                DesktopCompatibilityPolicy.NONE);
        assertTrue(prepared.created);
        assertFalse(mBackend.primaryHomePresented);
        DesktopHomeRoleLease.activate(prepared);
        assertTrue(DesktopHomeRoleLease.isActiveForDisplay(7));
        // The new lease records the restored holders, not the earlier process's claim.
        assertEquals(LAUNCHER, DesktopHomeRoleLease.snapshot().previousHome.packageName);
        assertEquals(SECONDARY, DesktopHomeRoleLease.snapshot().previousSecondaryHome);
    }

    @Test
    public void startAfterRestartKeepsTheEarlierLeaseWhenItCannotBeRestored() throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));
        DesktopHomeRoleLease.markStartupRelinquished();
        mBackend.homePackage = LAUNCHER;
        mBackend.failSecondaryRestore = true;
        assertThrows(IOException.class, () -> DesktopHomeRoleLease.prepare(
                DesktopDisplayTarget.phone(), DesktopSessionPolicy.USER,
                DesktopCompatibilityPolicy.NONE));
        assertEquals(DesktopHomeRoleLease.Phase.STARTUP_RELINQUISHED, mStorage.state.phase);
        assertNull(DesktopHomeRoleLease.snapshot().targetForDisplay(0));
    }

    @Test
    public void unavailableHomeMetadataDoesNotBlockLeaseAcquisition()
            throws Exception {
        mBackend.failHomeResolution = true;

        final DesktopHomeRoleLease.AcquireResult result =
                acquire(
                        DesktopDisplayTarget.simulated(7));

        assertTrue(result.created);
        assertEquals(MAGICDESK, mBackend.homePackage);
        assertEquals(LAUNCHER, result.state.previousHome.packageName);
        assertEquals("", result.state.previousHome.componentName);
        assertEquals(
                AndroidHomeSelection.Availability.UNRESOLVED,
                result.state.previousHome.availability);
    }

    @Test
    public void deferredCloseWithoutDefaultHomeCannotSelectMagicDeskAgain()
            throws Exception {
        mBackend.homePackage = "";
        final DesktopDisplayTarget target = DesktopDisplayTarget.simulated(7);
        acquire(target);
        DesktopHomeRoleLease.releaseForSessionClose(target);
        assertEquals("", mBackend.homePackage);
        assertEquals(DesktopHomeRoleLease.Phase.RELEASING, mStorage.state.phase);

        final DesktopHomeRoleLease.RestoredHomePresentation presentation =
                DesktopHomeRoleLease.finishSessionClose(target);
        assertNull(mStorage.state);
        assertNull(mBackend.homeSurface);
        DesktopHomeRoleLease.presentRestoredHome(presentation);
        assertEquals("", mBackend.resolvedHomePackage);
    }

    @Test
    public void splitCloseRemainsRecoverableAfterSurfaceFailure() throws Exception {
        final DesktopDisplayTarget target = DesktopDisplayTarget.simulated(7);
        acquire(target);
        DesktopHomeRoleLease.releaseForSessionClose(target);
        mBackend.failHomeSurfaceDisable = true;
        try {
            DesktopHomeRoleLease.finishSessionClose(target);
            fail("surface cleanup failure expected");
        } catch (IOException expected) {
            assertEquals(LAUNCHER, mBackend.homePackage);
            assertEquals(DesktopHomeRoleLease.Phase.RELEASING, mStorage.state.phase);
        }
        mBackend.failHomeSurfaceDisable = false;
        assertTrue(DesktopHomeRoleLease.reconcile(false));
        assertNull(mStorage.state);
        assertNull(mBackend.homeSurface);
    }

    @Test
    public void finalizationDoesNotReplaceHomeSelectedDuringTeardown() throws Exception {
        final DesktopDisplayTarget target = DesktopDisplayTarget.simulated(7);
        acquire(target);
        DesktopHomeRoleLease.releaseForSessionClose(target);
        mBackend.homePackage = "com.example.otherhome";
        DesktopHomeRoleLease.presentRestoredHome(
                DesktopHomeRoleLease.finishSessionClose(target));
        assertEquals("com.example.otherhome", mBackend.homePackage);
        assertEquals("com.example.otherhome", mBackend.presentedHomePackage);
    }

    @Test
    public void failedRoleReturnStillDisablesSurfacesAtEndOfClose() throws Exception {
        final DesktopDisplayTarget target = DesktopDisplayTarget.simulated(7);
        acquire(target);
        mBackend.failHomeRestore = true;
        try {
            DesktopHomeRoleLease.releaseForSessionClose(target);
            fail("role return failure expected");
        } catch (IOException expected) {
            assertEquals(DesktopHomeRoleLease.Phase.RELEASING, mStorage.state.phase);
            assertEquals(DesktopHomeSurfaceRouter.Surface.LAUNCHER, mBackend.homeSurface);
        }
        try {
            DesktopHomeRoleLease.finishSessionClose(target);
            fail("role return still fails");
        } catch (IOException expected) {
            assertNull(mBackend.homeSurface);
            assertEquals(DesktopHomeRoleLease.Phase.RELEASING, mStorage.state.phase);
        }
        mBackend.failHomeRestore = false;
        DesktopHomeRoleLease.finishSessionClose(target);
        assertEquals(LAUNCHER, mBackend.homePackage);
        assertNull(mStorage.state);
    }

    @Test
    public void idleReconciliationDoesNotEnableHomeSurfaces() throws Exception {
        assertFalse(DesktopHomeRoleLease.reconcile(false));
        assertNull(mBackend.homeSurface);
        assertEquals(List.of("surface:disabled"), mBackend.releaseCalls);
    }

    @Test public void failedWorkspaceJoinRetainsTheExistingHomeAndResidency() throws Exception {
        final var external = DesktopDisplayTarget.simulated(7);
        acquire(external);
        mBackend.failHomeSelection = true;
        assertThrows(IOException.class, () -> DesktopHomeRoleLease.prepare(
                DesktopDisplayTarget.phone(), DesktopSessionPolicy.USER, DesktopCompatibilityPolicy.NONE));
        assertEquals(List.of(external), mStorage.state.targets);
        assertEquals(MAGICDESK, mBackend.homePackage);
        assertEquals(1, mBackend.setCalls);
    }

    @Test public void failedPartialCloseRetainsItsReleaseBoundaryForRetry() throws Exception {
        final var external = DesktopDisplayTarget.simulated(7);
        final var phone = DesktopDisplayTarget.phone();
        acquire(external);
        acquire(phone);
        DesktopHomeRoleLease.releaseForSessionClose(phone);
        mBackend.failHomeSelection = true;
        assertThrows(IOException.class, () -> DesktopHomeRoleLease.finishSessionClose(phone));
        assertEquals(0, mStorage.state.closingDisplayId);
        assertTrue(DesktopHomeRoleLease.isActiveForDisplay(7));
        assertFalse(DesktopHomeRoleLease.isActiveForDisplay(0));
        assertEquals(MAGICDESK, mBackend.homePackage);
        mBackend.failHomeSelection = false;
        assertNull(DesktopHomeRoleLease.finishSessionClose(phone));
        assertEquals(List.of(external), mStorage.state.targets);
        assertEquals(-1, mStorage.state.closingDisplayId);
        assertEquals(MAGICDESK, mBackend.homePackage);
    }

    @Test
    public void secondaryIsCapturedBeforeEnableAndClaimedOnlyForFirstWorkspace() throws Exception {
        final DesktopDisplayTarget external = DesktopDisplayTarget.simulated(7);
        final DesktopDisplayTarget phone = DesktopDisplayTarget.phone();
        final DesktopHomeRoleLease.AcquireResult prepared = DesktopHomeRoleLease.prepare(
                external, DesktopSessionPolicy.USER, DesktopCompatibilityPolicy.NONE);
        assertEquals(List.of("capture"), mBackend.secondaryCalls);
        assertEquals(SECONDARY, prepared.state.previousSecondaryHome);
        DesktopHomeRoleLease.activate(prepared);
        acquire(phone);
        acquire(phone);
        assertEquals(List.of("capture", "claim"), mBackend.secondaryCalls);
        DesktopHomeRoleLease.releaseForSessionClose(phone);
        DesktopHomeRoleLease.finishSessionClose(phone);
        assertEquals(1, mBackend.secondaryClaims);
        assertEquals(MAGICDESK + "/.DesktopActivity", mBackend.secondaryHome);
        DesktopHomeRoleLease.releaseForSessionClose(external);
        assertEquals(SECONDARY, mBackend.secondaryHome);
        assertEquals(LAUNCHER, mBackend.homePackage);
        assertTrue(mBackend.homeSurface != null);
        DesktopHomeRoleLease.finishSessionClose(external);
        assertNull(mStorage.state);
    }

    @Test
    public void noSecondaryPreferenceUsesSystemFallback() throws Exception {
        mBackend.secondaryHome = "";
        acquire(DesktopDisplayTarget.phone());
        assertEquals(SECONDARY, mStorage.state.previousSecondaryHome);
        DesktopHomeRoleLease.release(DesktopDisplayTarget.phone());
        assertEquals(SECONDARY, mBackend.secondaryHome);
    }

    @Test
    public void noSystemFallbackStartsIndependentWithoutChangingHomeOrComponents() throws Exception {
        mBackend.failSecondaryCapture = true;
        assertFalse(acquire(DesktopDisplayTarget.phone()).state.homeRole);
        assertEquals(0, mBackend.surfaceSelections);
        assertEquals(0, mBackend.setCalls);
        assertTrue(DesktopHomeRoleLease.isActiveForDisplay(0));
    }

    @Test
    public void failedSecondaryVerificationRollsBackBothHomesBeforeFallback() throws Exception {
        mBackend.failSecondaryClaim = true;
        assertFalse(acquire(DesktopDisplayTarget.phone()).state.homeRole);
        assertEquals(SECONDARY, mBackend.secondaryHome);
        assertEquals(LAUNCHER, mBackend.homePackage);
        assertNull(mBackend.homeSurface);
        assertTrue(DesktopHomeRoleLease.isActiveForDisplay(0));
    }

    @Test public void disabledHomeDoesNotAcquireRolesAndClosePresentsPrimaryHome() throws Exception {
        final var external = DesktopDisplayTarget.wired(7);
        final var phone = DesktopDisplayTarget.phone();
        final var prepared = DesktopHomeRoleLease.prepare(external, DesktopSessionPolicy.USER,
                DesktopCompatibilityPolicy.NONE, false);
        assertFalse(DesktopHomeRoleLease.activate(prepared).state.homeRole);
        assertFalse(acquire(phone).state.homeRole);
        assertFalse(DesktopHomeRoleLease.reconcile(true));
        assertTrue(DesktopHomeRoleLease.isActiveForDisplay(0));
        assertFalse(DesktopHomeRoleLease.usesHomeRole(0));
        assertFalse(DesktopHomeRoleLease.isPhoneOverviewRoutingActive());
        DesktopHomeRoleLease.releaseForSessionClose(phone);
        assertNull(DesktopHomeRoleLease.finishSessionClose(phone));
        assertTrue(DesktopHomeRoleLease.isActiveForDisplay(7));
        DesktopHomeRoleLease.releaseForSessionClose(external);
        final DesktopHomeRoleLease.RestoredHomePresentation presentation =
                DesktopHomeRoleLease.finishSessionClose(external);
        assertNotNull(presentation);
        assertNull(mStorage.state);
        assertEquals(0, mBackend.homeReads);
        assertEquals(0, mBackend.setCalls);
        assertEquals(0, mBackend.surfaceSelections);
        assertTrue(mBackend.secondaryCalls.isEmpty());
        assertTrue(mBackend.releaseCalls.isEmpty());
        DesktopHomeRoleLease.presentRestoredHome(presentation);
        assertEquals(List.of("present:<none>"), mBackend.releaseCalls);
        assertEquals(LAUNCHER, mBackend.resolvedHomePackage);
        assertEquals(0, mBackend.homeReads);
        assertEquals(0, mBackend.setCalls);
        assertEquals(0, mBackend.surfaceSelections);
        assertTrue(mBackend.secondaryCalls.isEmpty());
    }

    @Test public void roleServiceUnavailableFromStartDoesNotBlockReturnToHome() throws Exception {
        mBackend.failHomeRead = true;
        final var target = DesktopDisplayTarget.simulated(7);
        assertFalse(acquire(target).state.homeRole);
        assertEquals(1, mBackend.homeReads);
        DesktopHomeRoleLease.releaseForSessionClose(target);
        final var presentation = DesktopHomeRoleLease.finishSessionClose(target);
        mBackend.homePackage = "com.example.newlauncher";
        DesktopHomeRoleLease.presentRestoredHome(presentation);
        assertEquals("com.example.newlauncher", mBackend.resolvedHomePackage);
        assertEquals(1, mBackend.homeReads);
        assertTrue(mBackend.secondaryCalls.isEmpty());
        assertNull(mStorage.state);
    }

    @Test public void alreadyRelinquishedPrimaryIsNotReadToRecoverSecondary() throws Exception {
        acquire(DesktopDisplayTarget.phone());
        DesktopHomeRoleLease.markStartupRelinquished();
        final int previousReads = mBackend.homeReads;
        mBackend.failHomeRead = true;
        assertTrue(DesktopHomeRoleLease.reconcile(false));
        assertEquals(previousReads, mBackend.homeReads);
        assertEquals(SECONDARY, mBackend.secondaryHome);
        assertNull(mStorage.state);
    }

    @Test public void fallbackCannotHideIncompleteRoleRestoration() {
        mBackend.failSecondaryClaim = true;
        mBackend.failSecondaryRestore = true;
        assertThrows(IOException.class, () -> acquire(DesktopDisplayTarget.phone()));
        assertTrue(mStorage.state.homeRole);
        assertEquals(DesktopHomeRoleLease.Phase.RELEASING, mStorage.state.phase);
        assertFalse(DesktopHomeRoleLease.isActiveForDisplay(0));
    }

    @Test public void unavailableSecondaryCannotHideOrphanedPrimaryRole() {
        mBackend.homePackage = MAGICDESK;
        mBackend.failSecondaryCapture = true;
        assertThrows(IOException.class, () -> acquire(DesktopDisplayTarget.phone()));
        assertNull(mStorage.state);
        assertEquals(0, mBackend.surfaceSelections);
    }

    @Test public void launcherRegistrationLeavesSelectionToAndroidRegardlessOfHolder() throws Exception {
        mBackend.registered = true;
        for (final String holder : List.of(LAUNCHER, MAGICDESK)) {
            mBackend.homePackage = holder;
            final var target = DesktopDisplayTarget.phone();
            assertFalse(acquire(target).state.homeRole);
            DesktopHomeRoleLease.releaseForSessionClose(target);
            DesktopHomeRoleLease.finishSessionClose(target);
            assertEquals(holder, mBackend.homePackage);
            assertNull(mStorage.state);
        }
        assertEquals(0, mBackend.homeReads);
        assertEquals(0, mBackend.setCalls);
        assertEquals(0, mBackend.surfaceSelections);
        assertTrue(mBackend.secondaryCalls.isEmpty());
    }

    @Test public void homeSettingChangeDoesNotSwitchAnExistingSessionStrategy() throws Exception {
        acquire(DesktopDisplayTarget.wired(7));
        final var joined = DesktopHomeRoleLease.prepare(DesktopDisplayTarget.phone(),
                DesktopSessionPolicy.USER, DesktopCompatibilityPolicy.NONE, false);
        assertTrue(DesktopHomeRoleLease.activate(joined).state.homeRole);
        assertEquals(1, mBackend.setCalls);
    }

    @Test public void lostIndependentSessionDoesNotPresentOrRestoreHome() throws Exception {
        final var prepared = DesktopHomeRoleLease.prepare(DesktopDisplayTarget.phone(),
                DesktopSessionPolicy.USER, DesktopCompatibilityPolicy.NONE, false);
        DesktopHomeRoleLease.activate(prepared);
        mBackend.homePackage = "com.example.changed";
        assertTrue(DesktopHomeRoleLease.reconcile(false));
        assertNull(mStorage.state);
        assertEquals("com.example.changed", mBackend.homePackage);
        assertEquals(0, mBackend.homeReads);
        assertTrue(mBackend.releaseCalls.isEmpty());
    }

    @Test public void failedIndependentStartReleasesOnlyItsMembership() throws Exception {
        final var prepared = DesktopHomeRoleLease.prepare(DesktopDisplayTarget.simulated(7),
                DesktopSessionPolicy.USER, DesktopCompatibilityPolicy.NONE, false);
        DesktopHomeRoleLease.releaseAfterFailedStart(prepared);
        assertNull(mStorage.state);
        assertTrue(mBackend.releaseCalls.isEmpty());
        assertTrue(mBackend.secondaryCalls.isEmpty());
    }

    @Test
    public void secondaryRestoreFailureDoesNotPreventPrimaryReleaseAndCanBeRetried() throws Exception {
        final DesktopDisplayTarget target = DesktopDisplayTarget.phone();
        acquire(target);
        mBackend.failSecondaryRestore = true;
        assertThrows(IOException.class, () -> DesktopHomeRoleLease.release(target));
        assertEquals(LAUNCHER, mBackend.homePackage);
        assertNull(mBackend.homeSurface);
        assertEquals(DesktopHomeRoleLease.Phase.RELEASING, mStorage.state.phase);
        mBackend.failSecondaryRestore = false;
        assertTrue(DesktopHomeRoleLease.reconcile(false));
        assertEquals(SECONDARY, mBackend.secondaryHome);
        assertNull(mStorage.state);
    }

    @Test
    public void startupRecoveryDoesNotReclaimPrimaryHomeOrPresentItAgain() throws Exception {
        acquire(DesktopDisplayTarget.simulated(7));
        DesktopHomeRoleLease.markStartupRelinquished();
        mBackend.homePackage = "";
        mBackend.failSecondaryRestore = true;
        assertThrows(IOException.class, () -> DesktopHomeRoleLease.reconcile(false));
        assertEquals(DesktopHomeRoleLease.Phase.STARTUP_RELINQUISHED, mStorage.state.phase);
        assertEquals("", mBackend.homePackage);
        mBackend.failSecondaryRestore = false;
        assertTrue(DesktopHomeRoleLease.reconcile(false));
        assertEquals("", mBackend.homePackage);
        assertFalse(mBackend.primaryHomePresented);
        assertEquals(SECONDARY, mBackend.secondaryHome);
        assertNull(mStorage.state);
    }

    private final class FakeBackend implements DesktopHomeRoleLease.Backend {
        boolean registered;
        @Override public boolean launcherRegistered() { return registered; }
        String homePackage;
        String secondaryHome = SECONDARY;
        int secondaryClaims;
        boolean failSecondaryClaim;
        boolean failSecondaryRestore;
        boolean failSecondaryCapture;
        final List<String> secondaryCalls = new ArrayList<>();
        int setCalls;
        int homeReads;
        int surfaceSelections;
        boolean failMagicDeskClaim;
        boolean failHomeRead;
        boolean failHomeRestore;
        boolean stateWasPreparedBeforeSet;
        boolean primaryHomePresented;
        boolean failHomeSurfaceDisable;
        boolean failHomeResolution;
        boolean failHomeSelection;
        int presentedUserId = -1;
        String presentedHomePackage;
        String resolvedHomePackage;
        DesktopHomeSurfaceRouter.Surface homeSurface;
        DesktopHomeSurfaceRouter.Surface presentedSurface;
        final List<String> releaseCalls = new ArrayList<>();

        FakeBackend(final String homePackage) {
            this.homePackage = homePackage;
        }

        @Override
        public int currentUserId() {
            return 0;
        }

        @Override
        public String getHomePackage(final int userId) throws IOException {
            homeReads++;
            if (failHomeRead) { throw new IOException("HOME role service unavailable"); }
            return homePackage;
        }

        @Override
        public String captureSecondaryHome(final int userId) throws IOException {
            if (failSecondaryCapture) { throw new IOException("no system secondary HOME"); }
            secondaryCalls.add("capture");
            return secondaryHome.isEmpty() ? SECONDARY : secondaryHome;
        }

        @Override
        public void claimSecondaryHome(final int userId) throws IOException {
            assertEquals(DesktopHomeRoleLease.Phase.PREPARED, mStorage.state.phase);
            assertEquals(secondaryHome.isEmpty() ? SECONDARY : secondaryHome, mStorage.state.previousSecondaryHome);
            secondaryCalls.add("claim");
            secondaryClaims++;
            secondaryHome = MAGICDESK + "/.DesktopActivity";
            if (failSecondaryClaim) { throw new IOException("secondary claim verification failed"); }
        }

        @Override
        public void restoreSecondaryHome(final int userId, final String componentName) throws IOException {
            secondaryCalls.add("restore");
            if (failSecondaryRestore) { throw new IOException("secondary restore failed"); }
            secondaryHome = componentName;
        }

        @Override
        public AndroidHomeSelection resolveHomeSelection(
                final int userId,
                final String packageName) throws IOException {
            if (failHomeResolution) {
                throw new IOException("HOME resolution unavailable");
            }
            return homeSelection(packageName);
        }

        @Override
        public void selectHomeSurface(
                final DesktopHomeSurfaceRouter.Selection selection) throws IOException {
            if (failHomeSelection) { throw new IOException("HOME selection unavailable"); }
            surfaceSelections++;
            homeSurface = selection.primary;
        }

        @Override
        public void disableHomeSurfaces() throws IOException {
            if (failHomeSurfaceDisable) {
                throw new IOException("HOME surface disable rejected");
            }
            homeSurface = null;
            releaseCalls.add("surface:disabled");
        }

        @Override
        public void setHomePackage(
                final int userId,
                final String packageName) throws IOException {
            setCalls++;
            if (failHomeRestore && LAUNCHER.equals(packageName)) {
                throw new IOException("HOME restore rejected");
            }
            if (MAGICDESK.equals(packageName)) {
                stateWasPreparedBeforeSet = mStorage.state != null
                        && mStorage.state.phase
                                == DesktopHomeRoleLease.Phase.PREPARED;
                if (failMagicDeskClaim) {
                    throw new IOException("claim rejected");
                }
            }
            homePackage = packageName;
            if (!MAGICDESK.equals(packageName)) {
                releaseCalls.add("home:" + packageName);
            }
        }

        @Override
        public void clearHomePackage(
                final int userId,
                final String packageName) {
            if (packageName.equals(homePackage)) {
                homePackage = "";
            }
            releaseCalls.add("home:<none>");
        }

        @Override
        public void presentHome(
                final int userId,
                final String packageName) {
            primaryHomePresented = true;
            presentedUserId = userId;
            presentedHomePackage = packageName;
            resolvedHomePackage = packageName == null || packageName.isEmpty()
                    ? homeSurface == null ? homePackage : MAGICDESK : packageName;
            presentedSurface = homeSurface;
            if (!MAGICDESK.equals(packageName)) {
                releaseCalls.add("present:"
                        + (packageName == null || packageName.isEmpty()
                                ? "<none>" : packageName));
            }
        }
    }

    private static DesktopHomeRoleLease.AcquireResult acquire(
            final DesktopDisplayTarget target) throws IOException {
        return acquire(target, DesktopSessionPolicy.USER);
    }

    private static DesktopHomeRoleLease.AcquireResult acquire(
            final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy) throws IOException {
        return DesktopHomeRoleLease.activate(DesktopHomeRoleLease.prepare(
                target, policy, DesktopCompatibilityPolicy.NONE));
    }

    private static final class MemoryStorage
            implements DesktopHomeRoleLease.Storage {
        DesktopHomeRoleLease.State state;
        DesktopHomeRoleLease.Phase lastWrittenPhase;

        @Override
        public DesktopHomeRoleLease.State read() {
            return state;
        }

        @Override
        public void write(final DesktopHomeRoleLease.State value) {
            state = value;
            lastWrittenPhase = value.phase;
        }

        @Override
        public void clear() {
            state = null;
        }
    }

    private static AndroidHomeSelection homeSelection(
            final String packageName) {
        return AndroidHomeSelection.fromPersisted(
                packageName,
                packageName + "/.Launcher",
                42,
                AndroidHomeSelection.Availability.DECLARED.name());
    }
}
