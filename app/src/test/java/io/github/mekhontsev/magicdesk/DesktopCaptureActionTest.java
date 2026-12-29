package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopCaptureActionTest {
    @Test public void deferredCaptureCannotToggleAnotherRecordingOrFollowTheActivity() throws Exception {
        RuntimeSourceFixture.verify("""
            static class View {
                ArrayDeque<Runnable> frames=new ArrayDeque<>();boolean attached=true;
                boolean isAttachedToWindow(){return attached;}
                void postOnAnimation(Runnable r){frames.add(r);}
                void drain(){while(!frames.isEmpty())frames.remove().run();}
                View getDecorView(){return this;}
            }
            static class Activity {
                int display=8;View decor=new View();
                boolean isActivityUnavailable(){return false;}int getCurrentDisplayId(){return display;}
                View getWindow(){return decor;}void hideAllPanels(){}
            }
            static class DesktopOperations {
                static List<Integer> shots=new ArrayList<>();
                static void captureScreenshot(int id){shots.add(id);}
            }
            static class DisplayRecordingController {
                static final DisplayRecordingController instance=new DisplayRecordingController();
                static DisplayRecordingController get(){return instance;}
                enum State {IDLE,STARTING,RECORDING,FINALIZING}
                record Snapshot(State state,String message){}
                Snapshot mSnapshot=new Snapshot(State.IDLE,"");long mOperationGeneration;
                static class RecordingOutput {
                    Runnable removed;
                    int display;
                    boolean closed;
                    RecordingOutput(int id){display=id;}
                    void watch(Runnable action){removed=action;}
                    void close(){check(!closed,"double output release");closed=true;}
                }
                RecordingOutput mOutput;
                int starts,stops;
                void dispatchSnapshot(Snapshot s){}
                void start(long n,int d,RecordingOutput owner){
                    check(owner==mOutput && owner.display==d,"wrong recording source");
                    starts++;setSnapshotLocked(State.RECORDING,"");
                }
                void stop(long n,RecordingOutput owner){
                    check(mOutput==owner,"wrong recording owner");
                    stops++;setSnapshotLocked(State.IDLE,"");
                }
            """ + RuntimeSourceFixture.topLevelMethods("DisplayRecordingController",
                "snapshot","toggle","requestStart","requestStop","requestTransition","setSnapshotLocked") + """
            }
            Activity mActivity=new Activity();
            """ + RuntimeSourceFixture.topLevelMethods("DesktopSystemActionsController",
                "toggleRecording","captureScreenshot","afterPanelRemoval") + """
            public static void verify(){
                var f=new Fixture();var record=DisplayRecordingController.get();var view=f.mActivity.decor;
                f.toggleRecording();check(record.requestStart(8),"explicit request refused");view.drain();
                check(record.starts==1 && record.stops==0,"deferred start stopped someone else's recording");
                var old=record.mOutput;
                f.toggleRecording();check(record.stops==1 && old.closed,"current stop not immediate");
                f.toggleRecording();record.requestStart(8);record.requestStop();view.drain();
                check(record.starts==2 && record.stops==2,"stale start survived a whole recording lifetime");
                f.toggleRecording();f.captureScreenshot();f.mActivity.display=9;view.drain();
                check(record.starts==2 && DesktopOperations.shots.isEmpty(),"capture followed host to another display");
                f.captureScreenshot();view.drain();check(DesktopOperations.shots.equals(List.of(9)),"current capture lost");
                record.requestStart(9);
                var current=record.mOutput;
                old.removed.run();
                check(!current.closed && record.stops==2,"stale display removal stopped a new recording");
                current.removed.run();
                check(current.closed && record.stops==3,"source loss left encoder active");
            }
            """);
    }
}
