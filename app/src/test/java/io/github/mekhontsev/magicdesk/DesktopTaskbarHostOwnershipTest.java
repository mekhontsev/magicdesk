package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopTaskbarHostOwnershipTest {
    @Test
    public void oldHostCannotDetachOrReplaceNewTaskbar() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static final Object REGISTRY_LOCK = new Object();
                static final Map<Integer, Fixture> HOSTS = new HashMap<>();
                static final Map<Integer, DesktopChromePanels> ACTIVITIES = new HashMap<>();
                final int mDisplayId = 4;
                List<Object> mPanels = List.of(new Object());
                Object mEdgeInputListener;
                boolean mReleased, mPresented = true, mEdgeHidden, mLayoutPending, mPresentationPending;
                boolean mBoundsPending;
                interface BoundsListener { void onBoundsChanged(List<Object> bounds); }
                BoundsListener mBoundsListener;
                List<Object> boundsList() { return List.of(); }
                DesktopChromePanels mLocal;
                int mEdgeHeight = 1;
                String mPointerPanel;
                static class Display { static final int INVALID_DISPLAY = -1; }
                static final class DesktopChromePanels {
                    int attached, detached;
                    void retireChromeHost() { detachPanels(); }
                    void attachPanels(List<Object> panels) { attached++; }
                    void detachPanels() { detached++; }
                    void setPresentation(boolean shown, boolean edge, int height, String panel) {}
                }
                public static void verify() {
                    Fixture oldHost = new Fixture(), replacement = new Fixture();
                    DesktopChromePanels activity = new DesktopChromePanels();
                    ACTIVITIES.put(4, activity);
                    HOSTS.put(4, oldHost);
                    oldHost.apply(activity);
                    HOSTS.put(4, replacement);
                    replacement.apply(activity);
                    check(activity.attached == 2, "initial hosts did not attach");
                    check(oldHost.currentActivity() == null, "old host retained chrome ownership");
                    oldHost.apply(activity);
                    check(activity.attached == 2, "old host replaced the new taskbar");
                    oldHost.release();
                    check(activity.detached == 0, "old host detached the new taskbar");
                    check(HOSTS.get(4) == replacement, "old release removed new registration");
                    replacement.release();
                    check(activity.detached == 1, "current host did not detach");
                    check(!HOSTS.containsKey(4), "released host remained registered");
                    replacement.release();
                    check(activity.detached == 1, "release was not idempotent");
                    Fixture live = new Fixture();
                    HOSTS.put(4, live);
                    DesktopChromePanels next = new DesktopChromePanels();
                    registerActivity(4,next);
                    check(activity.detached==2 && next.attached==1,"old chrome survived replacement");
                    unregisterActivity(4,activity);
                    check(live.currentActivity()==next,"late destruction unregistered replacement");
                    registerActivity(4,next);
                    check(next.detached==0,"same chrome was retired");
                }
                """ + RuntimeSourceFixture.methods(
                "DesktopTaskbarHost", "release", "currentActivity", "apply", "flush",
                "registerActivity","unregisterActivity").replace("DesktopTaskbarHost host", "Fixture host"), "ResourceCleanup");
    }
}
