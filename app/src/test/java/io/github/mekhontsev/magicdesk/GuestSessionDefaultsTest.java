package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import org.junit.Test;
import java.util.List;

public final class GuestSessionDefaultsTest {
    private static final String STORE = "/library/instances/00000000-0000-0000-0000-000000000001";
    private static final GuestSessionOptions ALICE = new GuestSessionOptions("alice", true);

    @Test public void choicesAreIndependentAndExplicitOffIsNotInheritance() {
        var defaults = ALICE.over(GuestSessionOptions.DIRECT);
        assertSame(defaults, GuestSessionOptions.INHERIT.over(defaults));
        var direct = GuestSessionOptions.DIRECT.over(defaults);
        assertEquals(new GuestSessionOptions("alice", false), direct);
        var asBob = new GuestSessionOptions("bob", GuestSessionOptions.Services.INHERIT);
        assertEquals(new GuestSessionOptions("bob", false), asBob.over(direct));
        assertEquals(new GuestSessionOptions("bob", true), asBob.over(defaults));
        assertEquals(new GuestSessionOptions("0:0", false), new GuestSessionOptions("0:0", false).over(asBob.over(defaults)));
        assertThrows(IllegalStateException.class, GuestSessionOptions.INHERIT::boot);
        for (String invalid : List.of("root:", "-1", "x:y:z", "alice\0", "alice --cwd /"))
            assertThrows(IllegalArgumentException.class, () -> new GuestSessionOptions(invalid, false));
    }

    @Test public void changingAccountOrServicesInvalidatesApprovalBeforeReuse() {
        for (var protocol : GraphicalProtocol.values()) {
            var environment = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.MANAGED_GUEST, STORE,
                    DesktopExecBackend.APP, "");
            var program = LinuxLaunchRecipe.build("Editor", environment, "edit '%s'", "/work", "",
                    LinuxLaunchRecipe.Presentation.APPLICATION, protocol);
            assertSame(program, program.guest.apply(program, GuestSessionOptions.DIRECT));
            var selected = program.guest.apply(program, ALICE);
            var target = new LauncherTarget("guest", "/editor.desktop", "", -1, 10123, 0);
            var approval = new DisplayConnectionAction.LinuxApp("Editor", target,
                    ApplicationRecipeKey.of(selected, target.path(), ""));
            assertTrue(approval.accepts(selected));
            var direct = selected.guest.apply(selected, GuestSessionOptions.DIRECT.over(ALICE));
            assertFalse(approval.accepts(direct));
            assertFalse(direct.exec.contains("shrootkit-init"));
            assertEquals(selected.graphics.fileEnvironment(), direct.graphics.fileEnvironment());
            var changed = selected.guest.apply(selected, new GuestSessionOptions("bob", true));
            assertFalse(approval.accepts(changed));
            assertNotEquals(selected.graphics.fileEnvironment(), changed.graphics.fileEnvironment());
            assertFalse(changed.exec.contains("alice"));
            assertEquals(selected.icon, changed.icon);
            assertEquals(selected.graphics.protocol(), changed.graphics.protocol());
            assertEquals(program.exec, changed.guest.apply(changed, GuestSessionOptions.DIRECT).exec);
        }
    }

    @Test public void savedShortcutsKeepTheirGuestRequestWithoutReparsingExec() {
        for (var executor : DesktopExecBackend.values()) {
            var env = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.MANAGED_GUEST, STORE, executor, "");
            var original = LinuxLaunchRecipe.build("Login", env, "printf '%s' \"a b\"", "/work", "",
                    LinuxLaunchRecipe.Presentation.TERMINAL);
            String encoded = DesktopEntryFile.encodeApplication(original);
            var stored = executor == DesktopExecBackend.TERMUX
                    ? DesktopEntryFile.parseTermuxApplication(encoded + "X-MagicDesk-UserShortcut=true\n")
                    : (DesktopApplicationShortcut) DesktopEntryFile.parse(encoded);
            assertNotNull(stored.guest);
            assertEquals(original.exec, stored.guest.apply(stored, GuestSessionOptions.DIRECT).exec);
            var resolved = stored.guest.apply(stored, ALICE);
            assertEquals(executor, resolved.execBackend);
            assertTrue(resolved.exec.contains("alice"));
            assertTrue(resolved.exec.contains("shrootkit-init"));
            assertNull(DesktopEntryFile.parseGuestApplication(encoded).guest);
            assertNull(DesktopEntryFile.parseTermuxApplication(encoded).guest);
            String edited = encoded.replaceFirst("(?m)^Exec=.*", "Exec=/bin/true");
            var plain = (DesktopApplicationShortcut) DesktopEntryFile.parse(edited);
            assertNull(plain.guest);
            assertEquals("/bin/true", plain.exec);
        }
    }
}
