package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class PointerSpeedWriteTest {
    @Test public void failedOrRejectedWriteReenablesTheSliderAndCanRetry() throws Exception {
        RuntimeSourceFixture.verify("""
            static class ShellAccess {
                static boolean fail;static int writes;
                static boolean isReady(){return true;}
                static void run(String command)throws IOException{writes++;if(fail)throw new SecurityException("denied");}
                static String usefulMessage(Throwable e){return e.getMessage();}
            }
            static class DesktopOperations {
                static Runnable worker;static boolean reject;
                static void executeSerialized(Runnable r){if(reject)throw new RejectedExecutionException("rejected");worker=r;}
            }
            static class R {static class string {static int status_pointer_speed_failed;}}
            static class Activity {
                int errors;Runnable reply;void runOnUiThread(Runnable r){reply=r;}
                boolean isActivityUnavailable(){return false;}String getString(int id){return "failed";}
                void setErrorStatus(String code,String detail){errors++;}
            }
            static class UiSubscriptions {static class Scope {boolean active=true;boolean isActive(){return active;}}}
            boolean mWritePending;UiSubscriptions.Scope mScope=new UiSubscriptions.Scope();
            Activity mActivity=new Activity();void refresh(){}int readSpeed(){return 0;}
            """ + RuntimeSourceFixture.methods("PointerSpeedPanelController","apply","finishWrite","clamp")
                + """
            static final int MIN_SPEED=-7,MAX_SPEED=7;static final String POINTER_SPEED="pointer_speed";
            public static void verify(){
                var f=new Fixture();ShellAccess.fail=true;f.apply(1);DesktopOperations.worker.run();f.mActivity.reply.run();
                check(!f.mWritePending && f.mActivity.errors==1,"worker lost refusal");
                DesktopOperations.reject=true;f.apply(1);
                check(!f.mWritePending && f.mActivity.errors==2,"rejected submission stranded slider");
                DesktopOperations.reject=false;f.apply(1);DesktopOperations.worker.run();
                var old=f.mScope;old.active=false;f.mScope=new UiSubscriptions.Scope();f.mActivity.reply.run();
                check(!f.mWritePending && f.mActivity.errors==2,"retired failure reached new panel");
                ShellAccess.fail=false;f.apply(1);DesktopOperations.worker.run();f.mActivity.reply.run();
                check(!f.mWritePending && f.mActivity.errors==2 && ShellAccess.writes==3,"retry lost");
            }
            """);
    }
}
