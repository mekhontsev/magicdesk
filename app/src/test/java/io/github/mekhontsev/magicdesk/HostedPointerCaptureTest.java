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

    @Test public void unavailableHostDeclinesWithoutRequestingAndroid() throws Exception {
        verify("""
            var host=new Host(); var c=new HostedPointerCapture(host); var out=new HostedSurfaceOutput();
            c.bind(out); out.listener.accept(1);
            check(host.requests==0 && host.releases==0 && out.events.equals(List.of("1:false")),"hidden host touched Android capture");
            c.eligible(true); out.listener.accept(2); c.changed(false);
            check(out.events.equals(List.of("1:false","2:false")),"platform refusal propagates");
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
