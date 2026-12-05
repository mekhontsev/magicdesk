package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class RedmagicHardwareOwnershipTest {
    private static final String CONTROLLER = "platform/nubia/RedmagicHardwareController";

    @Test public void refusalAndConcurrentStopResolveEveryControlRequest() throws Exception {
        RuntimeSourceFixture.verify("""
            interface BooleanSupplier extends java.util.function.BooleanSupplier {}
            interface ResultCallback {void onComplete(boolean ok);}
            static ScheduledExecutorService sExecutor; static boolean sStopping;
            static final Object CONTROL_LOCK=new Object(); static String TAG="hardware";
            static class Log {static void w(String tag,String message,Throwable error){}}
            static void complete(ResultCallback cb,boolean result){cb.onComplete(result);}
            """ + RuntimeSourceFixture.topLevelMethods(CONTROLLER, "submitControl") + """
            public static void verify() throws Exception {
                var work=new ArrayDeque<Runnable>();
                var pool=new ScheduledThreadPoolExecutor(1){
                    public void execute(Runnable r){if(isShutdown())throw new RejectedExecutionException();work.add(r);}
                };
                sExecutor=pool;
                try {
                    var results=new ArrayList<Boolean>(); BooleanSupplier unexpected=()->{throw new AssertionError();};
                    submitControl(()->{throw new SecurityException();},results::add);work.remove().run();
                    submitControl(()->true,results::add);work.remove().run();
                    submitControl(unexpected,results::add);sStopping=true;work.remove().run();
                    sStopping=false;pool.shutdown();submitControl(unexpected,results::add);
                    check(results.equals(List.of(false,true,false,false)) && work.isEmpty(),"lost or duplicate callback");
                } finally {pool.shutdownNow();}
            }
            """);
    }

    @Test public void restorationDistinguishesUnownedFromInaccessibleHardware() throws Exception {
        RuntimeSourceFixture.verify("""
            static class ShellAccess {static boolean ready; static boolean isReady(){return ready;}}
            static boolean owned,fan,pump;static int fanRequests,pumpRequests;
            static boolean hasOwnedState(){return owned;}
            static boolean restoreVendorFanState(){fanRequests++;return fan;}
            static boolean restoreVendorPumpState(){pumpRequests++;return pump;}
            """ + RuntimeSourceFixture.topLevelMethods(CONTROLLER,"restoreBaselineIfOwned") + """
            public static void verify(){
                check(restoreBaselineIfOwned(),"absent baseline reported as owned");
                owned=true;check(!restoreBaselineIfOwned() && fanRequests+pumpRequests==0,"inaccessible reported restored");
                ShellAccess.ready=true;pump=true;check(!restoreBaselineIfOwned() && pumpRequests==1,"fan refusal skipped pump");
                fan=true;check(restoreBaselineIfOwned() && fanRequests==2 && pumpRequests==2,"restore did not retry");
            }
            """);
    }
}
