package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class HostedPointerCaptureTest {
    @Test public void captureNeedsConfirmationAndReleasesOnFocusLoss() throws Exception {
        verify("""
            var host=new Host(); var c=new HostedPointerCapture(host); var out=new HostedSurfaceOutput();
            c.bind(out); c.eligible(true); out.listener.accept(12);
            check(host.requests==1 && c.serial()==0 && out.events.isEmpty(),"request is not capture");
            c.changed(true); c.changed(true);
            check(c.serial()==12 && out.events.equals(List.of("12:true")),"exactly one acknowledgement");
            c.eligible(false); c.changed(false); c.changed(true);
            check(c.serial()==0 && out.events.equals(List.of("12:true","12:false")),"focus loss and late confirmation");
            int requested=host.requests; c.eligible(true);
            check(host.requests==requested,"focus return cannot resurrect a revoked request");
            out.listener.accept(13); c.changed(true); out.listener.accept(0);
            check(c.serial()==0 && host.releases>=2,"client release frees Android capture");
            """);
    }

    @Test public void replacementCannotBeCapturedByOldOutputCallbacks() throws Exception {
        verify("""
            var host=new Host(); var c=new HostedPointerCapture(host); var old=new HostedSurfaceOutput();
            c.bind(old); c.eligible(true); var callback=old.listener; callback.accept(1); c.changed(true);
            var next=new HostedSurfaceOutput(); c.bind(next); callback.accept(2);
            check(c.serial()==0 && host.requests==1 && old.listener==null,"old callback is detached and guarded");
            next.listener.accept(3); c.changed(true); c.bind(null);
            check(next.events.equals(List.of("3:true","3:false")) && c.serial()==0,"replacement owns its cleanup");
            """);
    }

    @Test public void pendingCaptureWaitsForReadinessButNotForASecondGuestRequest() throws Exception {
        verify("""
            var host=new Host(); var c=new HostedPointerCapture(host); var out=new HostedSurfaceOutput();
            c.bind(out); out.listener.accept(1);
            c.eligible(false); c.changed(false);
            check(host.requests==0 && host.releases==0 && out.events.isEmpty(),"unready is not refusal");
            c.eligible(true); c.eligible(true);
            check(host.requests==1 && c.serial()==0 && out.events.isEmpty(),"missed or duplicate submission");
            c.changed(false); c.eligible(true);
            check(host.requests==1 && out.events.equals(List.of("1:false")),"platform refusal propagates once");
            out.listener.accept(2); c.changed(true);
            check(host.requests==2 && c.serial()==2,"fresh request must be confirmed");
            """);
    }

    @Test public void cancellationWhileWaitingForReadinessNeverCaptures() throws Exception {
        verify("""
            var host=new Host(); var c=new HostedPointerCapture(host); var out=new HostedSurfaceOutput();
            c.bind(out); out.listener.accept(1); out.listener.accept(0);
            out.listener.accept(2); c.bind(null);
            c.eligible(true);
            check(host.requests==0 && host.releases==0 && out.events.equals(List.of("1:false","2:false")),
                    "pending request survived withdrawal or replacement");
            """);
    }

    @Test public void rebindDoesNotReplayARefusalOrEchoAWithdrawal() throws Exception {
        var session = java.nio.file.Path.of("../wayland-runtime", RuntimeSourceFixture.MAIN,
                "wayland/WaylandSession.java").toAbsolutePath();
        String output = RuntimeSourceFixture.nestedClass(session.toString(), "Output");
        String capture = output.substring(output.indexOf("public void captureListener("),
                output.indexOf("public void relative("));
        RuntimeSourceFixture.verify("""
            long id=1, captureSerial;
            java.util.function.LongConsumer captureListener;
            java.util.concurrent.atomic.AtomicBoolean released=new java.util.concurrent.atomic.AtomicBoolean();
            List<Long> replies=new ArrayList<>();
            void command(Runnable work){work.run();}
            class Server {
                void pointerCapture(long id,long serial,boolean captured){replies.add(captured ? serial : -serial);}
            }
            Server server=new Server();
            """ + capture + """
            public static void verify() {
                Fixture f=new Fixture(); List<Long> seen=new ArrayList<>();
                f.captureRequested(11); f.captureListener(seen::add);
                f.pointerCapture(11,false); f.captureListener(null); f.captureListener(seen::add);
                check(seen.equals(List.of(11L,0L)), "replayed declined capture");
                f.captureRequested(12); f.pointerCapture(11,false); f.pointerCapture(12,true);
                f.captureRequested(0); f.pointerCapture(12,false);
                check(f.replies.equals(List.of(-11L,12L)), "stale or redundant reply");
            }
            """);
    }

    @Test public void oldCaptureLossDoesNotDenyReplacementOrReviveAnOldBinding() throws Exception {
        verify("""
            var host=new Host(); var c=new HostedPointerCapture(host); var a=new HostedSurfaceOutput();
            var b=new HostedSurfaceOutput();
            c.eligible(true); c.bind(a); var old=a.listener; old.accept(11); host.held=true; c.changed(true);
            c.bind(b); b.listener.accept(22);
            check(host.requests==1 && b.events.isEmpty(), "requested while previous capture still held");
            host.held=false; c.changed(false);
            check(host.requests==2 && b.events.isEmpty(), "old loss refused replacement");
            host.held=true; c.changed(true);
            check(b.events.equals(List.of("22:true")) && a.events.equals(List.of("11:true","11:false")), "wrong receipt");
            c.bind(a); old.accept(33); host.held=false; c.changed(false);
            check(c.serial()==0 && host.requests==2,"stale listener reused same output");
            """);
    }

    @Test public void failedOrReentrantReleaseNotifiesOnlyOriginalOwner() throws Exception {
        verify("""
            var host=new Host(); var c=new HostedPointerCapture(host); var a=new HostedSurfaceOutput();
            var b=new HostedSurfaceOutput();
            c.bind(a); c.eligible(true); a.listener.accept(1); c.changed(true);
            host.onRelease=()->c.bind(b);
            c.cancel();
            check(a.events.equals(List.of("1:true","1:false")) && b.events.isEmpty(), "decline sent to replacement");
            var failure=new IllegalStateException("release rejected");
            host.onRelease=()->{throw failure;};
            b.listener.accept(2);
            try { c.cancel(); throw new AssertionError("lost failure"); }
            catch (IllegalStateException error) {check(error==failure,"original error lost");}
            check(b.events.equals(List.of("2:false")) && c.serial()==0, "release failure stranded guest");
            """);
    }

    private static void verify(String body) throws Exception {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(RuntimeSourceFixture.MAIN + "HostedPointerCapture.java"));
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
            "static " + source.substring(source.indexOf("final class HostedPointerCapture")) + """
            static class HostedSurfaceOutput {
                java.util.function.LongConsumer listener;
                List<String> events=new ArrayList<>();
                void captureListener(java.util.function.LongConsumer value){listener=value;}
                void pointerCapture(long serial,boolean active){events.add(serial+":"+active);}
            }
            static class Host implements HostedPointerCapture.Host {
                int requests,releases; boolean held; Runnable onRelease=()->{};
                public boolean captured(){return held;}
                public void request(){requests++;} public void release(){releases++;onRelease.run();}
            }
            """ + "public static void verify() {" + body + "}", "ResourceCleanup");
    }
}
