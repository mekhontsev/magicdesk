package io.github.mekhontsev.magicdesk;

import org.junit.Test;

import java.nio.file.Path;

public class CapsuleQualificationTest {
    @Test(timeout=15000) public void stalledGuestCanBeStoppedWithoutWaitingForItsReader() throws Exception {
        String source=Path.of("src/debug/java/io/github/mekhontsev/magicdesk/CapsuleQualification.java").toAbsolutePath().toString();
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", RuntimeSourceFixture.nestedClass(source,"ReadyCheck")
                +RuntimeSourceFixture.methods(source,"withReadyGuest","logTail")+"""
                static Process start(String script) throws IOException {
                    String sh=Files.isExecutable(Path.of("/bin/sh")) ? "/bin/sh" : "/system/bin/sh";
                    return new ProcessBuilder(sh,"-c",script).start();
                }
                public static void verify() throws Exception {
                    var waiting=start("read reply");
                    try {
                        withReadyGuest(waiting,100,TimeUnit.MILLISECONDS,()->{throw new AssertionError("unexpected ready");});
                        throw new AssertionError("missing expiry");
                    } catch (TimeoutException expected) {}
                    check(waiting.waitFor(2,TimeUnit.SECONDS),"child survived timeout");
                    var p=start("echo ready; read reply");
                    boolean[] called={false};
                    withReadyGuest(p,5,TimeUnit.SECONDS,()->{called[0]=true; check(p.isAlive(),"guest died early");});
                    check(called[0] && p.waitFor(2,TimeUnit.SECONDS),"ready check or cleanup missing");
                    var log=Files.createTempFile("capsule-test-", ".log");
                    try {
                        Files.writeString(log,"x".repeat(20000)+"EOF");
                        String tail=logTail(log);
                        check(tail.length()==16384 && tail.endsWith("EOF"),"diagnostic tail");
                    } finally { Files.delete(log); }
                }
                """, "ByteStreams");
    }
}
