package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopPanelHostLaunchTest {
    @Test public void registrationSupersedesPendingLaunchResult() throws Exception {
        verify("""
            host.ensureHostAndAttach();
            host.ensureHostAndAttach();
            check(requests.size() == 1, "duplicate pending launch");
            host.attachHost(new DesktopChromeActivity(), new WindowManager(), new IBinder());
            requests.get(0).onComplete(new TaskRepository.ActionResult(false, "old launch"));
            check(host.attaches == 1 && host.failures == 0, "late result invalidated registered host");
            """);
    }

    @Test public void oldResultCannotReleaseNewInFlightRequest() throws Exception {
        verify("""
            host.ensureHostAndAttach();
            host.attachHost(new DesktopChromeActivity(), new WindowManager(), new IBinder());
            host.clearHost();
            host.ensureHostAndAttach();
            requests.get(0).onComplete(new TaskRepository.ActionResult(true, "old launch"));
            host.ensureHostAndAttach();
            check(requests.size() == 2, "old result cleared another request");
            requests.get(1).onComplete(new TaskRepository.ActionResult(false, "current launch"));
            check(host.failures == 1, "current failure lost");
            """);
    }

    @Test public void submissionFailureDoesNotSuppressRetry() throws Exception {
        verify("""
            rejected = new IllegalStateException("submission rejected");
            try { host.ensureHostAndAttach(); throw new AssertionError("lost submission error"); }
            catch (RuntimeException e) { check(e == rejected, "error replaced"); }
            rejected = null;
            host.ensureHostAndAttach();
            check(requests.size() == 1, "rejected submission stranded retry");
            """);
    }

    @Test public void rejectedSiblingWindowDoesNotInvalidateRegisteredHost() throws Exception {
        verify("""
            host.attachHost(new DesktopChromeActivity(), new WindowManager(), new IBinder());
            host.mTransientRequested=true;
            check(host.ensureHostAndAttach() && host.attaches==2 && host.transientFailures==1
                    && !host.mTransientRequested && requests.isEmpty(),
                    "sibling refusal rejected a working host");
            """);
    }

    @Test public void immediateRefusalIsNotReportedAsAnAcceptedPanel() throws Exception {
        verify("""
            refuse = true;
            check(!host.ensureHostAndAttach() && host.failures == 1, "denied host reported as available");
            """);
    }

    private static void verify(String body) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static class android { static class app { static class Activity {} } }
            static class DesktopChromeActivity extends android.app.Activity {}
            boolean mLocal;
            static class WindowManager {}
            static class IBinder {}
            static class Log { static void w(String tag, String message) {} }
            static final String TAG = "fixture";
            static final int mDisplayId = 42;
            static class TaskRepository {
                record ActionResult(boolean success, String message) {}
                interface ActionCallback { void onComplete(ActionResult reply); }
            }
            static List<TaskRepository.ActionCallback> requests = new ArrayList<>();
            static RuntimeException rejected;
            static boolean refuse;
            static class MagicDeskRuntime {
                static void prepareDesktopChromeHost(int id, boolean trust, TaskRepository.ActionCallback reply) {
                    check(id == mDisplayId && !trust, "unexpected capability");
                    if (rejected != null) throw rejected;
                    requests.add(reply);
                    if (refuse) reply.onComplete(new TaskRepository.ActionResult(false, "runtime unavailable"));
                }
            }
            boolean mReleased, mClearingHost;
            HostLaunch mPendingHostLaunch;
            android.app.Activity mHostActivity;
            WindowManager mWindowManager;
            IBinder mWindowToken;
            static class Child { void close() {} }
            static class ShellWindow extends Child {void attach(){} void applyKeyboard(boolean enabled){}}
            final List<ShellWindow> mShellWindows = List.of();
            Child mSurfaceParent;
            static class Gate { void reset() {} }
            final Gate mFocusGate = new Gate();
            int attaches, failures;
            void failHostLaunch(String message) { failures++; clearHost(); }
            ShellWindow mKeyboardShell;
            boolean mVisibleRequested=true,mVisibleAdded,mChildRequested,mChildAdded,mTransientRequested,mTransientAdded;
            Object mDialogFactory,mDialog;
            int transientFailures;
            boolean updateHostFocus(){return true;}
            boolean addVisiblePanel(){attaches++;return true;}
            boolean addChildPanel(){return true;}
            boolean addTransientPanel(){transientFailures++;mTransientRequested=false;return false;}
            boolean createDialog(){return true;}
            public static void verify() { var host = new Fixture();
            """ + body + "}\n" + RuntimeSourceFixture.methods("DesktopPanelWindowController",
                    "ensureHostAndAttach", "attachHost", "clearHost", "attachRequestedWindows")
                + RuntimeSourceFixture.nestedClass("DesktopPanelWindowController", "HostLaunch"), "ResourceCleanup");
    }
}
