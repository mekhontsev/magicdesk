package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

public final class ShellDisplayRecordingSessionContractTest {
    private static String source() throws Exception {
        return Files.readString(Path.of("src/main/java/io/github/mekhontsev/magicdesk/"
                + "ShellDisplayRecordingSession.java"));
    }

    @Test
    public void stopRequiresTheRecordingOwnerButShutdownCanAlwaysFinalize() throws Exception {
        RuntimeSourceFixture.verify("""
            enum State {IDLE, RECORDING, FINALIZING}
            static class IBinder {
                void unlinkToDeath(Object recipient,int flags){throw new NoSuchElementException();}
            }
            static class ErrnoException extends Exception {}
            static class Log {
                static void w(String tag,String m,Throwable t){} static void i(String tag,String m){}
            }
            String TAG="",mAudioKind="",mOutputPath="saved.mp4"; boolean mAudioUsable;
            State mState=State.RECORDING; IBinder mOwnerToken=new IBinder(); Object mOwnerDeath=new Object();
            int stopped;
            void stopCapture() throws IOException {stopped++;}
            void validateCaptureFiles(){} void publishCapture() throws ErrnoException{}
            String usefulMessage(Throwable e){return e.toString();}
            void reset(){unlinkOwner();mState=State.IDLE;}
            """ + RuntimeSourceFixture.topLevelMethods("ShellDisplayRecordingSession",
                    "stop","close","unlinkOwner") + """
            public static void verify(){
                Fixture f=new Fixture();
                for(IBinder other:new IBinder[]{null,new IBinder()}) {
                    try {f.stop(other);throw new AssertionError("non-owner stopped capture");}
                    catch(SecurityException expected){}
                }
                check(f.stopped==0 && f.mState==State.RECORDING,"recording disturbed");
                f.close();f.close();check(f.stopped==1 && f.mState==State.IDLE &&
                        f.mOwnerToken==null && f.mOwnerDeath==null,"shutdown did not release owner");
            }
            """);
    }

    @Test
    public void onlyCleanRecorderExitCanPublishAndBrokenWaitsReleaseTheProcess() throws Exception {
        RuntimeSourceFixture.verify("""
            static class Recorder {void stop(){}}
            static class Log {static void w(String t,String m,Throwable e){}}
            static class Child {
                boolean alive=true, closed, killed, interrupt, timeout;
                int code;
                OutputStream getOutputStream(){return new ByteArrayOutputStream(){
                    public void close(){closed=true;}
                };}
                boolean waitFor(long n, TimeUnit unit) throws InterruptedException {
                    check(closed,"waiting without releasing owner pipe");
                    if(interrupt)throw new InterruptedException();
                    if(timeout)return false;
                    alive=false;return true;
                }
                boolean isAlive(){return alive;}
                int exitValue(){check(!alive,"exit value before exit");return code;}
                void destroyForcibly(){alive=false;killed=true;}
            }
            static class Process extends Child {}
            String TAG="";boolean mAudioUsable;Recorder mAudioRecorder;
            long HELPER_EXIT_TIMEOUT_SECONDS=10;Process mVideoProcess=new Process();
            class Video { boolean stopped; void stop() {stopped=true;} }
            Video mLogicalVideo;
            String readVideoLog(){return "codec failed";}
            """ + RuntimeSourceFixture.topLevelMethods("ShellDisplayRecordingSession","stopCapture") + """
            public static void verify() throws Exception {
                var f=new Fixture();f.stopCapture();
                check(f.mVideoProcess.closed && !f.mVideoProcess.killed,"clean completion");
                var logical = new Fixture();
                logical.mVideoProcess=null;logical.mLogicalVideo=logical.new Video();logical.stopCapture();
                check(logical.mLogicalVideo.stopped,"logical display detaches without a helper");
                for(int i=0;i<3;i++){
                    Process p=f.mVideoProcess=new Process();p.code=37;p.alive=i!=0;
                    p.timeout=i==1;p.interrupt=i==2;
                    try{f.stopCapture();throw new AssertionError("failed recording accepted");}
                    catch(IOException expected){
                        if(i==0)check(expected.getMessage().contains("37"),"exit status lost");
                    }
                    check(p.closed && p.killed==(i!=0),"wrong teardown");
                    check(Thread.interrupted()==(i==2),"interrupt not preserved");
                }
            }
            """);
    }

    @Test
    public void startupUsesBoundedStateObservation() throws Exception {
        final String source = source();
        assertTrue(source.contains("BoundedStateAwaiter.awaitIo("));
        assertTrue(source.contains("BoundedStateAwaiter.Reason.RECORDING_STARTUP"));
        assertFalse(source.contains("RuntimeDelays.pause("));
    }

    @Test
    public void diagnosticFileReadsAreBoundedBeforeAllocation() throws Exception {
        final String source = source();
        assertFalse(source.contains("Files.readAllBytes("));
        assertTrue(source.contains("ByteStreams.readUpTo(input, 2_048)"));
    }
}
