package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/** The queued production methods run against deterministic Binder and pointer doubles. */
public final class DisplayInputSessionLifecycleTest {
    @Test public void onlyExplicitSelectionRetriesFailedTarget() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    ShellAccess.failOpen = true;
                    ShellAccess.proceed.countDown();
                    f.reconcile(7, false);
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(!f.isRoutingReady(7) && !f.mError.isEmpty(), "failed route became ready");
                    f.reconcile(7, false);
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(ShellAccess.opens == 1, "reconcile automatically retried failed input");
                    ShellAccess.failOpen = false;
                    f.retryFailedSelection();
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(ShellAccess.opens == 2 && f.isRoutingReady(7) && f.mError.isEmpty(),
                            "explicit selection did not recover input");
                    f.retryFailedSelection();
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(ShellAccess.opens == 2, "retry restarted ready input");
                    f.stop(ignored -> {});
                    f.mWorker.shutdown();
                    check(f.mWorker.awaitTermination(2, TimeUnit.SECONDS), "worker leaked");
                }
                """);
    }

    @Test public void retryDoesNotSupersedePendingAcquisitionOrAcquireReleasedTarget() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    f.reconcile(7, false);
                    check(ShellAccess.entered.await(2, TimeUnit.SECONDS), "acquisition not reached");
                    f.retryFailedSelection();
                    ShellAccess.proceed.countDown();
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(ShellAccess.opens == 1 && f.isRoutingReady(7), "retry replaced pending input");
                    f.stop(ignored -> {});
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    f.retryFailedSelection();
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(ShellAccess.opens == 1 && !ShellAccess.route.active, "retry reacquired released input");
                    f.mWorker.shutdown();
                    check(f.mWorker.awaitTermination(2, TimeUnit.SECONDS), "worker leaked");
                }
                """);
    }

    @Test public void closeCompletesAfterInFlightAcquisitionAndRestoration() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    f.reconcile(7, true);
                    check(ShellAccess.entered.await(2, TimeUnit.SECONDS), "acquisition not reached");
                    CountDownLatch complete = new CountDownLatch(1);
                    f.stop(ok -> complete.countDown());
                    check(complete.getCount() == 1, "Close overtook acquisition");
                    ShellAccess.proceed.countDown();
                    check(complete.await(2, TimeUnit.SECONDS), "Close did not complete");
                    check(!f.isRoutingReady(7) && !ShellAccess.route.active,
                            "late startup acquired a closing display");
                    check(!f.mMouse.active, "pointer survived Close");
                    f.mWorker.shutdown();
                    check(f.mWorker.awaitTermination(2, TimeUnit.SECONDS), "worker leaked");
                }
                """);
    }

    @Test public void reopenSameDisplayCannotPublishAnOldReadyCallback() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    f.reconcile(7, true);
                    check(ShellAccess.entered.await(2, TimeUnit.SECONDS), "acquisition not reached");
                    f.stop(ignored -> {});
                    f.reconcile(7, true);
                    ShellAccess.proceed.countDown();
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(f.isRoutingReady(7) && f.mMouse.starts == 1,
                            "old generation started the pointer");
                    CountDownLatch complete = new CountDownLatch(1);
                    f.stop(ok -> complete.countDown());
                    check(complete.await(2, TimeUnit.SECONDS), "Close did not complete");
                    f.mWorker.shutdown();
                    check(f.mWorker.awaitTermination(2, TimeUnit.SECONDS), "worker leaked");
                }
                """);
    }

    @Test public void failedRestorationCannotBeReplacedByAnotherLease() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    f.mRouting = new ShellInputRoutingHandle(7);
                    f.mRouting.fail = true;
                    ShellAccess.proceed.countDown();
                    f.reconcile(8, false);
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(ShellAccess.opens == 0 && !f.isRoutingReady(8),
                            "new lease overwrote failed cleanup");
                    var first = new java.util.concurrent.CompletableFuture<Boolean>();
                    f.stop(first::complete);
                    check(!first.get(2, TimeUnit.SECONDS), "failed stop acknowledged success");
                    f.mRouting.fail = false;
                    CountDownLatch complete = new CountDownLatch(1);
                    f.stop(ok -> { if (ok) complete.countDown(); });
                    check(complete.await(2, TimeUnit.SECONDS), "cleanup retry failed");
                    f.mWorker.shutdown();
                    check(f.mWorker.awaitTermination(2, TimeUnit.SECONDS), "worker leaked");
                }
                """);
    }

    @Test public void keyboardPlacementDoesNotRestartInputAndUsesLatestPreference() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    f.reconcile(7, true);
                    check(ShellAccess.entered.await(2, TimeUnit.SECONDS), "acquisition not reached");
                    f.setKeyboardOnAppDisplay(true, null);
                    ShellAccess.proceed.countDown();
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(ShellAccess.route.keyboardOnAppDisplay, "queued mode was lost");
                    f.setKeyboardOnAppDisplay(false, null);
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(!ShellAccess.route.keyboardOnAppDisplay, "live switch ignored");
                    check(ShellAccess.opens == 1 && f.mMouse.starts == 1 && f.isRoutingReady(7),
                            "keyboard mode restarted input");
                    f.stop(ignored -> {});
                    f.mWorker.shutdown();
                    check(f.mWorker.awaitTermination(2, TimeUnit.SECONDS), "worker leaked");
                }
                """);
    }

    @Test public void failedKeyboardSwitchRetainsWorkingPointer() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    ShellAccess.proceed.countDown();
                    f.reconcile(7, true);
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    ShellAccess.route.fail = true;
                    CountDownLatch failed = new CountDownLatch(1);
                    CountDownLatch completed = new CountDownLatch(1);
                    f.mKeyboardFailure = failed::countDown;
                    f.setKeyboardOnAppDisplay(true, completed::countDown);
                    check(failed.await(2, TimeUnit.SECONDS), "failure not reported");
                    check(completed.await(2, TimeUnit.SECONDS), "failed switch retained the menu");
                    check(f.isRoutingReady(7) && f.mMouse.active && ShellAccess.route.active,
                            "keyboard failure dropped working input");
                    check(f.mError.isEmpty() && !f.keyboardPlacement().error().isEmpty(),
                            "optional keyboard error contaminated routing state");
                    ShellAccess.route.fail = false;
                    f.stop(ignored -> {});
                    f.mWorker.shutdown();
                    check(f.mWorker.awaitTermination(2, TimeUnit.SECONDS), "worker leaked");
                }
                """);
    }

    @Test public void keyboardCompletionWaitsForThePolicyIncludingAnUnchangedRefresh() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    ShellAccess.proceed.countDown();
                    f.reconcile(7, true);
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    CountDownLatch entered = new CountDownLatch(1);
                    CountDownLatch release = new CountDownLatch(1);
                    CountDownLatch completed = new CountDownLatch(2);
                    f.mWorker.execute(() -> {
                        entered.countDown();
                        try { check(release.await(2, TimeUnit.SECONDS), "fixture gate timed out"); }
                        catch (InterruptedException e) { throw new AssertionError(e); }
                    });
                    check(entered.await(2, TimeUnit.SECONDS), "worker gate not reached");
                    Runnable completion = () -> {
                        check(ShellAccess.route.keyboardOnAppDisplay, "completion preceded policy write");
                        completed.countDown();
                    };
                    f.setKeyboardOnAppDisplay(true, completion);
                    f.setKeyboardOnAppDisplay(true, completion);
                    check(completed.getCount() == 2, "refresh returned before the queued policy");
                    release.countDown();
                    check(completed.await(2, TimeUnit.SECONDS), "refresh did not finish");
                    check(ShellAccess.opens == 1 && f.mMouse.starts == 1, "refresh restarted input");
                    f.stop(ignored -> {});
                    f.mWorker.shutdown();
                    check(f.mWorker.awaitTermination(2, TimeUnit.SECONDS), "worker leaked");
                }
                """);
    }

    @Test public void keyboardCompletionIsDeliveredWithoutAnActiveRoute() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    CountDownLatch completed = new CountDownLatch(1);
                    f.setKeyboardOnAppDisplay(true, completed::countDown);
                    check(completed.await(2, TimeUnit.SECONDS), "inactive refresh did not finish");
                    check(ShellAccess.opens == 0, "refresh acquired input");
                    f.mDestroyed = true;
                    CountDownLatch destroyed = new CountDownLatch(1);
                    f.setKeyboardOnAppDisplay(false, destroyed::countDown);
                    check(destroyed.getCount() == 0, "destroyed refresh lost completion");
                    f.mWorker.shutdown();
                    check(f.mWorker.awaitTermination(2, TimeUnit.SECONDS), "worker leaked");
                }
                """);
    }

    @Test public void initialKeyboardFailureRetainsInputAndLiveRecoveryDoesNotRestartIt() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    ShellAccess.failInitialKeyboard = true;
                    CountDownLatch failed = new CountDownLatch(1);
                    f.mKeyboardFailure = failed::countDown;
                    ShellAccess.proceed.countDown();
                    f.reconcile(7, false);
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(failed.getCount() == 0 && !f.keyboardPlacement().error().isEmpty(), "initial warning lost");
                    check(f.isRoutingReady(7) && f.mError.isEmpty() && !f.mTransitioning
                            && f.mMouse.active && ShellAccess.route.active, "IME failure aborted input");
                    ShellAccess.route.failIme = false;
                    f.setKeyboardOnAppDisplay(true, null);
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(f.keyboardPlacement().error().isEmpty() && ShellAccess.route.keyboardOnAppDisplay,
                            "successful live switch did not clear warning");
                    check(ShellAccess.opens == 1 && f.mMouse.starts == 1, "live switch restarted input");
                    ShellAccess.route.failIme = true;
                    f.setKeyboardOnAppDisplay(false, null);
                    f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                    check(!f.keyboardPlacement().error().isEmpty(), "live failure lost");
                    f.stop(ignored -> {});
                    f.mWorker.shutdown();
                    check(f.mWorker.awaitTermination(2, TimeUnit.SECONDS), "worker leaked");
                    check(f.keyboardPlacement().error().isEmpty() && f.mError.isEmpty()
                            && !ShellAccess.route.active && !f.mMouse.active, "release retained optional error");
                }
                """);
    }

    @Test public void staleKeyboardWarningCannotOutliveReleaseOrSuccessfulSwitch() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    for (boolean release : new boolean[] {false, true}) {
                        Fixture f = new Fixture();
                        f.mHandler.defer = true;
                        ShellAccess.failInitialKeyboard = true;
                        ShellAccess.proceed.countDown();
                        f.reconcile(7, false);
                        f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                        check(!f.keyboardPlacement().error().isEmpty(), "failure not reached");
                        if (release) f.stop(ignored -> {});
                        else {
                            ShellAccess.route.failIme = false;
                            f.setKeyboardOnAppDisplay(true, null);
                        }
                        f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                        f.mHandler.drain();
                        check(f.keyboardPlacement().error().isEmpty(), "obsolete warning survived");
                        f.stop(ignored -> {});
                        f.mWorker.shutdown();
                        check(f.mWorker.awaitTermination(2, TimeUnit.SECONDS), "worker leaked");
                        f.mHandler.drain();
                    }
                }
                """);
    }

    @Test public void failedDeviceRefreshEndsOnlyTheExplicitKeyboardOverride() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    var f = new Fixture();
                    try {
                        f.mRouting = new ShellInputRoutingHandle(7);
                        f.mReadyDisplay = f.mRequestedDisplay = 7;
                        RuntimeInputCoordinator.physical = true;
                        f.showKeyboard(7, result -> check(result.success(), "initial request failed"));
                        f.refreshDevices();
                        f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                        check(f.mKeyboard.borrowed, "healthy refresh dropped the override");
                        f.mRouting.fail = true;
                        f.refreshDevices();
                        f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                        check(!f.isRoutingReady(7) && !f.mKeyboard.borrowed, "invalid route kept the override");
                        f.mRouting.fail = false;
                        f.refreshDevices();
                        f.mWorker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                        check(f.isRoutingReady(7) && !f.mKeyboard.borrowed, "refresh replayed the request");
                    } finally { f.mWorker.shutdownNow(); }
                }
                """);
    }

    @Test public void serviceCallbackPurgeCannotDiscardCompletedWorkerReplies() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    var f=new Fixture();
                    try {
                        f.mHandler.defer=true;f.mRouting=new ShellInputRoutingHandle(7);
                        f.mReadyDisplay=f.mRequestedDisplay=7;
                        var answers=new ArrayList<String>();
                        var main=new ConcurrentLinkedQueue<Runnable>(); f.mReplies=main::add;
                        f.showKeyboard(7,r->answers.add("keyboard:"+r.success()));
                        f.setKeyboardOnAppDisplay(true,()->answers.add("settings"));
                        f.mWorker.submit(()->{}).get(2,TimeUnit.SECONDS);
                        f.stop(ok->answers.add("release:"+ok));
                        f.mWorker.submit(()->{}).get(2,TimeUnit.SECONDS);
                        check(answers.isEmpty(),"reply ran on the worker");
                        f.mHandler.pending.clear();
                        main.forEach(Runnable::run);
                        check(answers.equals(List.of("keyboard:true","settings","release:true")),"lost worker reply: "+answers);
                    } finally { f.mWorker.shutdownNow(); }
                }
                """);
    }

    @Test public void actualPolicySurvivesTheWorkerWithoutWarningOrRerouting() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    var f = new Fixture();
                    var warnings = new java.util.concurrent.atomic.AtomicInteger();
                    f.mKeyboardFailure = warnings::incrementAndGet;
                    try {
                        ShellAccess.proceed.countDown();
                        f.reconcile(7,false);
                        f.mWorker.submit(() -> {}).get(2,TimeUnit.SECONDS);
                        check(f.keyboardPlacement().status()==KeyboardPlacement.Status.APPLIED, "missing initial state");
                        ShellAccess.route.enforced=2;
                        f.setKeyboardOnAppDisplay(true,null);
                        f.mWorker.submit(() -> {}).get(2,TimeUnit.SECONDS);
                        var result=f.keyboardPlacement();
                        check(result.requested()==KeyboardPlacement.Policy.LOCAL
                                && result.observed()==KeyboardPlacement.Policy.HIDE
                                && result.status()==KeyboardPlacement.Status.DIFFERENT, "inferred opposite policy");
                        ShellAccess.route.enforced=17;
                        f.setKeyboardOnAppDisplay(false,null);
                        f.mWorker.submit(() -> {}).get(2,TimeUnit.SECONDS);
                        check(f.keyboardPlacement().status()==KeyboardPlacement.Status.UNKNOWN
                                && f.keyboardPlacement().observedCode()==17, "lost unknown policy");
                        check(f.isRoutingReady(7) && f.mMouse.starts==1 && ShellAccess.opens==1, "input changed");
                        check(warnings.get()==0 && f.keyboardPlacement().error().isEmpty(), "spurious failure");
                        f.reconcile(0,false);
                        f.mWorker.submit(() -> {}).get(2,TimeUnit.SECONDS);
                        check(f.keyboardPlacement()==KeyboardPlacement.INACTIVE && ShellAccess.route.writes==0,
                                "default display acquired a policy or retained an old observation");
                    } finally { f.mWorker.shutdownNow(); }
                }
                """);
    }

    @Test public void aLatePolicyReplyCannotReplaceTheNextTargetsInactiveState() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    for (boolean failure : new boolean[]{false,true}) {
                        var f = new Fixture();
                        var entered = new CountDownLatch(1);
                        var resume = new CountDownLatch(1);
                        var warnings = new java.util.concurrent.atomic.AtomicInteger();
                        f.mKeyboardFailure = warnings::incrementAndGet;
                        try {
                            ShellAccess.proceed.countDown();
                            f.reconcile(7,false);
                            f.mWorker.submit(() -> {}).get(2,TimeUnit.SECONDS);
                            var old = ShellAccess.route;
                            old.failIme = failure;
                            old.enforced = 2;
                            old.beforeReply = () -> {
                                entered.countDown();
                                try { check(resume.await(2,TimeUnit.SECONDS), "reply gate timed out"); }
                                catch (InterruptedException e) { throw new AssertionError(e); }
                            };
                            f.setKeyboardOnAppDisplay(true,null);
                            check(entered.await(2,TimeUnit.SECONDS), "policy request never started");
                            f.reconcile(0,false);
                            resume.countDown();
                            f.mWorker.submit(() -> {}).get(2,TimeUnit.SECONDS);
                            check(f.isRoutingReady(0) && !old.active, "route replacement failed");
                            check(f.keyboardPlacement()==KeyboardPlacement.INACTIVE && warnings.get()==0,
                                    "old result leaked into replacement route");
                        } finally { resume.countDown(); f.mWorker.shutdownNow(); }
                    }
                }
                """);
    }

    @Test public void repeatedErrorsAreReportedOnceUntilRecovery() throws Exception {
        verify("""
                public static void verify() throws Exception {
                    var f=new Fixture();
                    var warnings=new java.util.concurrent.atomic.AtomicInteger();
                    f.mKeyboardFailure=warnings::incrementAndGet;
                    try {
                        ShellAccess.proceed.countDown();
                        ShellAccess.failInitialKeyboard=true;
                        f.reconcile(7,true);
                        f.mWorker.submit(() -> {}).get(2,TimeUnit.SECONDS);
                        f.setKeyboardOnAppDisplay(false,()->{});
                        f.mWorker.submit(() -> {}).get(2,TimeUnit.SECONDS);
                        check(warnings.get()==1 && f.keyboardPlacement().status()==KeyboardPlacement.Status.FAILED
                                && f.keyboardPlacement().observedCode()==null, "duplicate error or fabricated observation");
                        ShellAccess.route.failIme=false;
                        f.setKeyboardOnAppDisplay(false,()->{});
                        f.mWorker.submit(() -> {}).get(2,TimeUnit.SECONDS);
                        check(f.keyboardPlacement().status()==KeyboardPlacement.Status.APPLIED, "retry failed");
                        ShellAccess.route.failIme=true;
                        f.setKeyboardOnAppDisplay(true,null);
                        f.mWorker.submit(() -> {}).get(2,TimeUnit.SECONDS);
                        check(warnings.get()==2, "fresh failure suppressed");
                    } finally { f.mWorker.shutdownNow(); }
                }
                """);
    }

    private static void verify(String test) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", fixture() + test, "KeyboardPlacement");
    }

    private static String fixture() throws Exception {
        return RoutedKeyboardTest.SESSION + """
                static class Display { static final int INVALID_DISPLAY = -1, DEFAULT_DISPLAY = 0; }
                static class Handler {
                    boolean defer;
                    final java.util.Queue<Runnable> pending = new java.util.concurrent.ConcurrentLinkedQueue<>();
                    void post(Runnable action) { if (defer) pending.add(action); else action.run(); }
                    void drain() { Runnable action; while ((action = pending.poll()) != null) action.run(); }
                }
                final Handler mHandler = new Handler();
                Executor mReplies=Runnable::run;
                static class TaskRepository {
                    record ActionResult(boolean success,String message){}
                    interface ActionCallback{void onComplete(ActionResult result);}
                }
                final Runnable mChanged = () -> {};
                Runnable mKeyboardFailure = () -> { throw new AssertionError("unexpected keyboard failure"); };
                final Mouse mMouse = new Mouse();
                final ExecutorService mWorker = Executors.newSingleThreadExecutor();
                final java.util.concurrent.atomic.AtomicBoolean mRefreshQueued = new java.util.concurrent.atomic.AtomicBoolean();
                volatile int mRequestedDisplay = -1, mReadyDisplay = -1;
                volatile long mGeneration;
                boolean mDestroyed, mDesktopShortcuts, mTransitioning;
                volatile boolean mKeyboardOnAppDisplay;
                String mError = "";
                volatile KeyboardPlacement mKeyboardPlacement = KeyboardPlacement.INACTIVE;
                ShellInputRoutingHandle mRouting;
                static class Mouse {
                    volatile boolean active;
                    int starts;
                    void start() { active = true; starts++; }
                    void stop() { active = false; }
                }
                static class DesktopShortcutService {
                    static void setTargetDisplay(int id) {}
                    static void setTargetDisplay(int id, boolean desktop) {}
                }
                static class CompatibilityDiagnostics {
                    static void record(String code, String title, String detail, Throwable error) {}
                }
                static class InputSessionDiagnostics {
                    static void noteAttempt(int id) {}
                    static void noteReady() {}
                    static void noteSourceRefreshFailure(Exception error) {}
                }
                static class ShellInputRoutingHandle {
                    final int id;
                    volatile boolean active = true, fail, failIme;
                    boolean keyboardOnAppDisplay;
                    int enforced=-1, writes;
                    Runnable beforeReply=()->{};
                    ShellInputRoutingHandle(int id) { this.id = id; }
                    int displayId() { return id; }
                    void requestKeyboard() throws IOException {}
                    void refresh() throws IOException { if (fail) throw new IOException("refresh failed"); }
                    int setKeyboardPlacement(boolean enabled) throws IOException {
                        writes++;
                        beforeReply.run();
                        if (fail || failIme) throw new IOException("policy failed");
                        keyboardOnAppDisplay = enabled;
                        return enforced>=0 ? enforced : enabled ? 0 : 1;
                    }
                    void close() throws IOException {
                        if (fail) throw new IOException("restore failed");
                        active = false;
                    }
                }
                static class ShellAccess {
                    static final CountDownLatch entered = new CountDownLatch(1);
                    static final CountDownLatch proceed = new CountDownLatch(1);
                    static ShellInputRoutingHandle route;
                    static int opens;
                    static boolean failOpen, failInitialKeyboard;
                    static ShellInputRoutingHandle openInputRouting(int id, boolean shortcuts) throws IOException {
                        opens++;
                        entered.countDown();
                        try { check(proceed.await(2, TimeUnit.SECONDS), "fixture gate timed out"); }
                        catch (InterruptedException e) { throw new IOException(e); }
                        if (failOpen) throw new IOException("wrong pointer display");
                        route = new ShellInputRoutingHandle(id);
                        route.failIme = failInitialKeyboard;
                        return route;
                    }
                    static void cleanupInputRouting() throws IOException {}
                    static boolean isReady() { return true; }
                    static String usefulMessage(Throwable error) { return error.getMessage(); }
                }
                void report(String code, String title, Exception error) { mError = error.getMessage(); }
                """ + RuntimeSourceFixture.methods("DisplayInputSession",
                        "reconcile", "retryFailedSelection", "stop", "release", "releaseKeyboard", "isRoutingReady",
                        "nextGeneration", "setKeyboardOnAppDisplay", "applyKeyboardPlacement", "keyboardPlacement",
                        "showKeyboard", "refreshDevices");
    }
}
