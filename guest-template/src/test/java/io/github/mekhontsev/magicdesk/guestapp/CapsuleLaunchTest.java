package io.github.mekhontsev.magicdesk.guestapp;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

public class CapsuleLaunchTest {
    @Test public void onlyGuestShellReceivesTheGraphicalCommand() {
        String program = "echo \"$HOME\"; printf '%s' 'a b' && run --title \"$(id)\"";
        for (var mode : List.of(CapsuleLaunch.Mode.DESKTOP, CapsuleLaunch.Mode.APPLICATION)) {
            for (String protocol : List.of("x11", "wayland")) {
                var plan=new CapsuleLaunch(mode,protocol,program);
                var grant=new HostConnection.Grant(List.of(),false,false,protocol,false);
                for (boolean boot : new boolean[]{true,false}) {
                    var args=EnvironmentCommand.login(grant,boot,plan);
                    assertEquals(program,args.get(args.size()-1));
                    assertTrue(args.get(2).contains("--session "+protocol+" -- --login"));
                    assertFalse(args.get(2).contains("MAGICDESK_WINDOW_TOKEN"));
                    assertFalse(args.get(2).contains(program));
                    assertFalse(args.get(2).contains("--connected-login"));
                    assertThrows(IllegalArgumentException.class,
                            () -> EnvironmentCommand.login(HostConnection.Grant.NONE,boot,plan));
                }
            }
        }
    }

    @Test public void terminalDoesNotRememberAnExecutableOrDisplay() {
        assertEquals(CapsuleLaunch.TERMINAL,new CapsuleLaunch(CapsuleLaunch.Mode.TERMINAL,"x11","old"));
        assertThrows(IllegalArgumentException.class,() -> new CapsuleLaunch(CapsuleLaunch.Mode.DESKTOP,"auto","start"));
        for (String command : List.of("", " ", "s\0x", "a".repeat(4097)))
            assertThrows(IllegalArgumentException.class,() -> new CapsuleLaunch(CapsuleLaunch.Mode.APPLICATION,"x11",command));
    }

    @Test public void eofNeverConfirmsAReplacementAndOnlyMediaSurvivesItsOwnTerminal() {
        var request=CapsuleConnection.REQUESTING;
        assertFalse(request.canStart());
        assertEquals(CapsuleConnection.OFFERED,request.accepted(true));
        assertEquals(CapsuleConnection.NEXT,request.accepted(false));
        for (boolean scoped : new boolean[]{true,false}) {
            assertEquals(CapsuleConnection.NONE,CapsuleConnection.OFFERED.ended(scoped));
            assertEquals(CapsuleConnection.NEXT,CapsuleConnection.REPLACING.ended(scoped));
            assertEquals(CapsuleConnection.NONE,CapsuleConnection.NONE.ended(scoped));
            assertEquals(CapsuleConnection.NEXT,CapsuleConnection.NEXT.ended(scoped));
        }
        assertEquals(CapsuleConnection.NONE,CapsuleConnection.ATTACHED.ended(true));
        assertEquals(CapsuleConnection.NEXT,CapsuleConnection.ATTACHED.ended(false));
    }
}
