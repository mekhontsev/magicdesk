package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;
import android.os.Bundle;

import org.junit.Test;

public final class FrameworkWindowingApiTest {
    @Test public void tokenIdentitySurvivesNewParcelableWrappers() throws Exception {
        final FrameworkWindowingApi api = FrameworkWindowingApi.inspect(FakeToken.class, FakeTransaction.class);
        FakeToken first = new FakeToken(), second = new FakeToken();
        second.binder = first.binder;
        org.junit.Assert.assertNotSame(first, second);
        org.junit.Assert.assertSame(api.tokenIdentity(first), api.tokenIdentity(second));
        org.junit.Assert.assertNotSame(api.tokenIdentity(first), api.tokenIdentity(new FakeToken()));
    }
    @Test
    public void resolvesAndInvokesPrimitiveOperations() throws Exception {
        final FrameworkWindowingApi api = FrameworkWindowingApi.inspect(
                FakeToken.class, FakeTransaction.class);
        final FakeTransaction transaction = new FakeTransaction();
        final FakeToken token = new FakeToken();
        final FakeToken parent = new FakeToken();

        assertTrue(api.available());
        api.setWindowingMode(transaction, token, 5);
        api.reparent(transaction, token, parent, true);
        api.reorder(transaction, token, true, true);
        api.setHidden(transaction, token, true);
        api.setAlwaysOnTop(transaction, token, true);

        assertEquals(5, transaction.mode);
        assertEquals(token, transaction.token);
        assertEquals(parent, transaction.parent);
        assertTrue(transaction.onTop);
        assertTrue(transaction.includingParents);
        assertTrue(transaction.hidden);
        assertTrue(transaction.alwaysOnTop);
    }

    @Test
    public void missingRequiredPrimitiveRejectsProfile() {
        final FrameworkWindowingApi api = FrameworkWindowingApi.inspect(
                FakeToken.class, IncompleteTransaction.class);

        assertFalse(api.available());
        assertFalse(api.error().isEmpty());
    }

    @Test
    public void optionalDensityPrimitiveIsCapabilityGated() throws Exception {
        final FrameworkWindowingApi unavailable =
                FrameworkWindowingApi.inspect(
                        FakeToken.class, FakeTransaction.class);
        final FakeToken token = new FakeToken();

        assertFalse(unavailable.supportsDensityOverride());
        DesktopTaskDensity.apply(
                unavailable,
                new FakeTransaction(),
                token,
                DesktopTaskDensity.INHERIT);
        assertThrows(
                NoSuchMethodException.class,
                () -> DesktopTaskDensity.apply(
                        unavailable,
                        new FakeTransaction(),
                        token,
                        200));

        final FrameworkWindowingApi available =
                FrameworkWindowingApi.inspect(
                        FakeToken.class, DensityTransaction.class);
        final DensityTransaction transaction = new DensityTransaction();
        DesktopTaskDensity.apply(available, transaction, token, 200);

        assertTrue(available.supportsDensityOverride());
        assertEquals(200, transaction.densityDpi);
    }

    @Test
    public void recentsTrimExemptionIsCapabilityGated() throws Exception {
        final FrameworkWindowingApi older = FrameworkWindowingApi.inspect(
                FakeToken.class, FakeTransaction.class);
        assertFalse(older.supportsRecentsTrimExemption());
        assertThrows(NoSuchMethodException.class,
                () -> older.setTaskTrimmableFromRecents(
                        new FakeTransaction(), new FakeToken(), false));

        final FrameworkWindowingApi newer = FrameworkWindowingApi.inspect(
                FakeToken.class, TrimmableTransaction.class);
        final TrimmableTransaction transaction = new TrimmableTransaction();
        final FakeToken token = new FakeToken();
        newer.setTaskTrimmableFromRecents(transaction, token, false);

        assertTrue(newer.supportsRecentsTrimExemption());
        assertEquals(token, transaction.token);
        assertFalse(transaction.trimmable);
    }

    public static final class FakeToken {
        android.os.IBinder binder = new android.os.Binder();
        public android.os.IBinder asBinder() { return binder; }
    }

    public static class FakeTransaction {
        int mode;
        FakeToken token;
        FakeToken parent;
        boolean onTop;
        boolean includingParents;
        boolean hidden;
        boolean alwaysOnTop;

        public void setWindowingMode(final FakeToken value, final int newMode) {
            token = value;
            mode = newMode;
        }

        public void setBounds(final FakeToken value, final Rect bounds) {
            token = value;
        }

        public void reorder(final FakeToken value, final boolean top) {
            token = value;
            onTop = top;
        }

        public void reorder(
                final FakeToken value,
                final boolean top,
                final boolean parents) {
            token = value;
            onTop = top;
            includingParents = parents;
        }

        public void reparent(
                final FakeToken value,
                final FakeToken newParent,
                final boolean top) {
            token = value;
            parent = newParent;
            onTop = top;
        }

        public void setFocusable(final FakeToken value, final boolean focusable) {
            token = value;
        }

        public void setAlwaysOnTop(
                final FakeToken value, final boolean enabled) {
            token = value;
            alwaysOnTop = enabled;
        }

        public void setForceTranslucent(
                final FakeToken value, final boolean translucent) {
            token = value;
        }

        public void setHidden(final FakeToken value, final boolean newHidden) {
            token = value;
            hidden = newHidden;
        }

        public void removeTask(final FakeToken value) {
            token = value;
        }

        public void startTask(final int taskId, final Bundle options) {
            mode = taskId;
        }
    }

    public static final class DensityTransaction extends FakeTransaction {
        int densityDpi;

        public void setDensityDpi(
                final FakeToken value,
                final int density) {
            token = value;
            densityDpi = density;
        }
    }

    public static final class TrimmableTransaction extends FakeTransaction {
        boolean trimmable = true;

        public void setTaskTrimmableFromRecents(
                final FakeToken value,
                final boolean newTrimmable) {
            token = value;
            trimmable = newTrimmable;
        }
    }

    public static final class IncompleteTransaction {
        public void setWindowingMode(final FakeToken token, final int mode) {
        }
    }
}
