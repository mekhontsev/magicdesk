package io.github.mekhontsev.magicdesk.guestapp;

import org.junit.Test;
import io.github.mekhontsev.magicdesk.GuestSessionOptions;
import io.github.mekhontsev.magicdesk.LinuxConnectionContract;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class EnvironmentCommandTest {
    @Test public void loginForwardsOnlyGrantedServicesAcrossInit() {
        assertTrue(EnvironmentCommand.login(HostConnection.Grant.NONE, true).isEmpty());
        var x = new HostConnection.Grant(List.of(), false, false, "x11", false);
        assertTrue(EnvironmentCommand.login(x, false).isEmpty());
        String x11 = EnvironmentCommand.login(x, true).get(2);
        assertTrue(x11.contains("XAUTHORITY=" + LinuxConnectionContract.XAUTHORITY));
        assertFalse(x11.contains("--connected-login"));
        assertFalse(x11.contains("WEB_ENDPOINT"));
        var web = new HostConnection.Grant(List.of(), false, true, null, false);
        String internet = EnvironmentCommand.login(web, true).get(2);
        assertTrue(internet.contains("MAGICDESK_WEB_ENDPOINT=" + LinuxConnectionContract.WEB_ENDPOINT));
        assertTrue(internet.contains("--connected-login"));
        assertFalse(internet.contains("XAUTHORITY"));
        var automation = new HostConnection.Grant(List.of(), true, false, null, false);
        assertEquals(EnvironmentCommand.login(web, false), EnvironmentCommand.login(automation, true));
    }

    @Test public void windowsUseTheSelectedClientWithoutRequiringAutomationOrAnInit() {
        for (String protocol : List.of("x11", "wayland")) {
            var windows = new HostConnection.Grant(List.of(), false, false, protocol, true);
            assertTrue(windows.scoped());
            for (boolean boot : new boolean[]{true, false}) {
                var login = EnvironmentCommand.login(windows, boot).get(2);
                assertTrue(login.contains("MAGICDESK_ANDROID=" + LinuxConnectionContract.HELPERS
                        + "/libmagicdesk_window_" + protocol + ".so"));
                assertTrue(login.contains("read -r MAGICDESK_WINDOW_TOKEN"));
                assertTrue(login.contains("--session " + protocol + " -- --login"));
                assertFalse(login.contains("--connected-login"));
                assertEquals(boot && protocol.equals("x11"), login.contains("XAUTHORITY="));
            }
            var combined = new HostConnection.Grant(List.of(), true, true, protocol, true);
            var login = EnvironmentCommand.login(combined, true).get(2);
            assertTrue(login.contains("MAGICDESK_WEB_ENDPOINT="));
            assertTrue(login.contains(LinuxConnectionContract.SESSION_HELPER + " --connected-login \"$SHELL\""));
        }
    }

    @Test public void initUsesGuestRootOnceAndNeverStartsAfterFailedAccountLookup() throws Exception {
        Path directory=Files.createTempDirectory("guest-init-");
        Path helper=directory.resolve("runtime");
        String shell=Files.isExecutable(Path.of("/bin/sh")) ? "/bin/sh" : "/system/bin/sh";
        try {
            Files.writeString(helper, "#!"+shell+"\ncase \"$6\" in\n"
                    + " alice) shift 6; [ \"$1 $2 $3 $4 $5\" = '--network none --cwd / --' ] || exit 9; printf 101:102;;\n"
                    + " 0:0) printf '%s\\n' \"$@\";;\n *) exit 15;;\nesac\n");
            assertTrue(helper.toFile().setExecutable(true));
            for (String user : List.of("alice", "missing")) {
                var command=EnvironmentCommand.terminal(helper.toString(), "/private/linux",
                        List.of("--network", "none"), new GuestSessionOptions(user,true), List.of());
                Process child=new ProcessBuilder(shell, "-c", command).redirectErrorStream(true).start();
                try {
                    assertTrue(child.waitFor(5,TimeUnit.SECONDS));
                    var output=new String(child.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                            .lines().toList();
                    if (user.equals("missing")) {
                        assertEquals(15, child.exitValue());
                        assertTrue(output.isEmpty());
                    } else {
                        assertEquals(0,child.exitValue());
                        assertEquals(List.of("exec","/private/linux","--user","0:0","--cwd","/","--network","none","--"),
                                output.subList(2,11));
                        assertEquals(List.of("sh","101:102",""),output.subList(output.size()-3,output.size()));
                    }
                } finally { child.destroyForcibly(); }
            }
        } finally { Files.deleteIfExists(helper); Files.deleteIfExists(directory); }
    }

    @Test public void ptyChildUsesItsRealParentAndPreservesArguments() throws Exception {
        Path directory=Files.createTempDirectory("guest-command-");
        Path helper=directory.resolve("runtime's entry");
        Path outputFile=directory.resolve("arguments");
        String shell=Files.isExecutable(Path.of("/bin/sh")) ? "/bin/sh" : "/system/bin/sh";
        try {
            Files.writeString(helper,"#!"+shell+"\nprintf '%s\\n' \"$@\"\n");
            assertTrue(helper.toFile().setExecutable(true));
            String store="/private/Linux's data";
            var arguments=List.of("--env","VALUE=has spaces; $(false)","--socket-abstract","/tmp/audio","magicdesk-0123456789abcdef");
            String command=EnvironmentCommand.terminal(helper.toString(),store,arguments,
                    GuestSessionOptions.DIRECT,List.of());
            Process child=new ProcessBuilder(shell,"-c",command).redirectErrorStream(true)
                    .redirectOutput(outputFile.toFile()).start();
            try {
                assertTrue(child.waitFor(5,TimeUnit.SECONDS));
                assertTrue("unexpected fixture output", Files.size(outputFile) <= 4096);
                var output=Files.readAllLines(outputFile);
                assertEquals(0,child.exitValue());
                assertEquals("--parent-pid",output.get(0));
                assertEquals(Files.readSymbolicLink(Path.of("/proc/self")).toString(),output.get(1));
                assertEquals("login",output.get(2)); assertEquals(store,output.get(3));
                assertEquals(arguments,output.subList(4,output.size()));
            } finally { child.destroyForcibly(); }
        } finally { Files.deleteIfExists(outputFile); Files.deleteIfExists(helper); Files.deleteIfExists(directory); }
    }
}
