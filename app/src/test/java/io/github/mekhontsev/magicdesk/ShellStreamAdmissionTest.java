package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ShellStreamAdmissionTest {
    @Test public void ownerDeathAndFailedAdmissionAffectOnlyTheirOwnResources() throws Exception {
        var file = "ShellCommandService";
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", RuntimeSourceFixture.methods(file, "openStream", "openPtyStream",
                "admitStream", "startReservedStream", "closeStream", "closeQuietly", "usefulMessage")
                + RuntimeSourceFixture.nestedClass(file, "OwnedStreamSession") + """
            static final String TAG="test"; static final long STREAM_STOP_GRACE_MILLIS=10;
            final Object mContext=new Object();
            final Map<Long,OwnedStreamSession> mStreams=new ConcurrentHashMap<>();
            final Set<Long> mOpeningStreams=ConcurrentHashMap.newKeySet();
            static class Log { static void i(String tag,String m){} static void w(String tag,String m,Throwable t){} }
            static class RemoteException extends Exception { }
            static class IBinder {
                interface DeathRecipient { void binderDied(); }
                void linkToDeath(DeathRecipient r,int flags) throws RemoteException { throw new IllegalStateException("rejected"); }
                void unlinkToDeath(DeathRecipient r,int flags){ throw new NoSuchElementException("unlink"); }
            }
            static final class ParcelFileDescriptor implements Closeable {
                static int retained; boolean closed;
                ParcelFileDescriptor(){ retained++; }
                static ParcelFileDescriptor[] createPipe() throws IOException {
                    return new ParcelFileDescriptor[]{new ParcelFileDescriptor(),new ParcelFileDescriptor()};
                }
                public void close(){ if(!closed) retained--; closed=true; }
                static class AutoCloseOutputStream extends ByteArrayOutputStream {
                    AutoCloseOutputStream(ParcelFileDescriptor fd){ }
                }
            }
            static final class Process {
                static int active, spawned; boolean alive=true;
                Process(){ active++; spawned++; }
                void destroyForcibly(){ destroy(); }
                void destroy(){ if(alive) active--; alive=false; }
                boolean isAlive(){ return alive; }
                boolean waitFor(long t,TimeUnit u) throws InterruptedException { return !alive; }
                InputStream getInputStream(){ return InputStream.nullInputStream(); }
            }
            static final class ProcessBuilder {
                ProcessBuilder redirectErrorStream(boolean b){ return this; }
                Process start() throws IOException { return new Process(); }
            }
            record CommandInputProcess(Process process, ParcelFileDescriptor input) {
                static CommandInputProcess start(ProcessBuilder b) throws IOException {
                    return new CommandInputProcess(b.start(),new ParcelFileDescriptor());
                }
            }
            static final class ShellExecutionEnvironment {
                static ProcessBuilder command(Object c,String cmd) throws IOException { return new ProcessBuilder(); }
            }
            static final class ProcessPtyTransport {
                static ProcessBuilder builder(Object c,String dir,int r,int cols,Map<String,String> env) throws IOException {
                    if(dir.indexOf(0)>=0) throw new IllegalArgumentException("bad directory");
                    return new ProcessBuilder();
                }
            }
            static final class TerminalLaunchEnvironment {
                static Map<String,String> decode(String[] env){ if(env==null) throw new IllegalArgumentException(); return Map.of(); }
            }
            class PtyStreamSession extends OwnedStreamSession {
                PtyStreamSession(long id,CommandInputProcess p,ParcelFileDescriptor w,IBinder b){ super(id,p,w,b,"fixture"); }
            }
            class StreamSession extends PtyStreamSession {
                StreamSession(long id,CommandInputProcess p,ParcelFileDescriptor w,IBinder b,boolean heartbeat){ super(id,p,w,b); }
            }
            static void verifyAdmissions(Fixture f, IBinder binder) {
                for(int route=0;route<3;route++){
                    try {
                        if(route==0) f.openStream("cmd",3,binder,true);
                        else f.openPtyStream("/",24,80,route==1?null:new String[0],3,binder);
                        throw new AssertionError("rejected startup succeeded");
                    } catch(IllegalArgumentException | IllegalStateException expected){ }
                    check(f.mStreams.isEmpty(),"failed stream still reachable; route="+route);
                    check(ParcelFileDescriptor.retained==0 && Process.active==0,"leaked admission; route="+route);
                }
            }
            public static void verify(){
                var f=new Fixture(); var binder=new IBinder();
                var old=f.new PtyStreamSession(7,new CommandInputProcess(new Process(),new ParcelFileDescriptor()),new ParcelFileDescriptor(),binder);
                var current=f.new PtyStreamSession(7,new CommandInputProcess(new Process(),new ParcelFileDescriptor()),new ParcelFileDescriptor(),binder);
                f.mStreams.put(7L,current);
                old.ownerDeathRecipient.binderDied();
                check(f.mStreams.get(7L)==current && !current.stopped && old.stopped,"stale Binder death closed replacement");
                int spawned = Process.spawned;
                try { f.openStream("cmd",7,binder,false); throw new AssertionError("duplicate opened"); }
                catch(IllegalStateException expected) {}
                check(f.mStreams.get(7L)==current && !current.stopped && Process.spawned==spawned,
                        "duplicate ran command or evicted active client");
                current.ownerLinked=true;
                try { f.closeStream(7); } catch(NoSuchElementException expected) {}
                check(Process.active==0 && ParcelFileDescriptor.retained==0,"unlink stranded process or pipes");
                verifyAdmissions(f,binder);
            }
            """, "ResourceCleanup");
    }
}
