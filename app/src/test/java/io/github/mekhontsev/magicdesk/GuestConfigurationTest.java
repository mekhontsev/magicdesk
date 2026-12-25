package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class GuestConfigurationTest {
    @Test public void attachedPickerLoadsEachExecutorAndMethodOnce() throws Exception {
        RuntimeSourceFixture.verify("""
                enum DesktopExecBackend { APP, SHELL, TERMUX }
                static class LinuxLaunchRecipe { enum Kind { SCRIPT, MANAGED_GUEST, PROOT } }
                static class View { static final int VISIBLE=0,GONE=8; int visibility;
                    void setVisibility(int v) { visibility=v; } }
                boolean attached, active=true, graphical;
                DesktopExecBackend backend=DesktopExecBackend.APP, loadedBackend;
                LinuxLaunchRecipe.Kind kind=LinuxLaunchRecipe.Kind.MANAGED_GUEST, loadedKind;
                View keyboardFields=new View(); boolean canGraph;
                java.util.function.Consumer<Boolean> graphicalAvailable=v->canGraph=v;
                int loads, cancelled;
                boolean isAttachedToWindow(){return attached;}
                LinuxLaunchRecipe.Kind selectedKind(){return kind;}
                void cancel(){cancelled++; loadedBackend=null; loadedKind=null;}
                void load(LinuxLaunchRecipe.Kind k){loads++;}
                public static void verify() {
                    Fixture f=new Fixture(); f.refresh(); check(f.loads==0,"detached picker queried catalog");
                    f.attached=true; f.refresh(); f.refresh(); f.graphical=true; f.refresh();
                    check(f.loads==1 && f.canGraph && f.keyboardFields.visibility==View.GONE,"same catalog queried again");
                    f.backend=DesktopExecBackend.SHELL; f.refresh(); check(f.loads==2,"executor change ignored");
                    f.kind=LinuxLaunchRecipe.Kind.SCRIPT; f.refresh();
                    check(f.loads==3 && f.keyboardFields.visibility==View.VISIBLE,"keyboard not exposed for script");
                    f.graphical=false; f.refresh(); check(f.loads==3 && f.keyboardFields.visibility==View.GONE,"presentation reloaded catalog");
                    f.backend=DesktopExecBackend.TERMUX; f.kind=LinuxLaunchRecipe.Kind.MANAGED_GUEST; f.refresh();
                    check(!f.canGraph,"graphical presentation could replace the selected Termux environment");
                    f.active=false; f.refresh(); int n=f.cancelled; f.refresh();
                    check(f.loadedKind==null && f.cancelled==n,"inactive catalog retained or repeatedly cancelled");
                    f.active=true; f.refresh(); check(f.loads==5,"reactivation did not reload");
                    f.attached=false; f.refresh(); f.attached=true; f.refresh(); check(f.loads==6,"reattachment did not reload");
                }
                """ + RuntimeSourceFixture.methods("LinuxEnvironmentPicker","refresh"));
    }

    @Test public void resolverRequiresLiteralAddressesAndNeverInventsServers() {
        String text = GuestDnsConfiguration.servers(List.of("192.0.2.1", "2001:db8::1", "192.0.2.1"));
        assertTrue(text.contains("nameserver 192.0.2.1\n"));
        assertEquals(2, text.lines().filter(line -> line.startsWith("nameserver ")).count());
        for (String bad : List.of("example.org", "1.2.3", "256.1.1.1", "01.2.3.4", "127.1", "1.1.1.1\nsearch evil", "::1%lo"))
            assertThrows(IllegalArgumentException.class, () -> GuestDnsConfiguration.servers(List.of(bad)));
        assertThrows(IllegalArgumentException.class, () -> GuestDnsConfiguration.servers(List.of()));
    }

    @Test public void managedTerminalUsesImageAccountLoginAndStableStore() {
        var env = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.MANAGED_GUEST, "/library/instances/id", DesktopExecBackend.SHELL, "");
        var recipe = LinuxLaunchRecipe.build("Work", env, "", "", "", LinuxLaunchRecipe.Presentation.TERMINAL);
        var arguments = DesktopExecTemplate.expandArguments(recipe.exec, DesktopLaunchArguments.empty(), "Work", "", "");
        assertEquals("'shroot' 'login' '/library/instances/id' '--'", arguments);
    }

    @Test public void magicDeskShortcutsOnlyOfferInstalledShrootOrScript() {
        var shroot = LinuxLaunchRecipe.Kind.MANAGED_GUEST;
        for (var backend : List.of(DesktopExecBackend.APP, DesktopExecBackend.SHELL)) {
            for (boolean graphical : List.of(false, true))
                assertEquals(List.of(shroot, LinuxLaunchRecipe.Kind.SCRIPT), LinuxEnvironmentPicker.methods(backend, graphical));
            for (String invalid : List.of("", "debian", "./work", "/", "/a\0b"))
                assertThrows(IllegalArgumentException.class, () -> new LinuxLaunchRecipe.Environment(shroot, invalid, backend, ""));
            var env = new LinuxLaunchRecipe.Environment(shroot, "/custom library/work", backend, "");
            var launch = LinuxLaunchRecipe.build("Work", env, "", "", "1000:1000", LinuxLaunchRecipe.Presentation.TERMINAL);
            assertEquals(backend, launch.execBackend);
            assertEquals("'shroot' 'login' '/custom library/work' '--user' '1000:1000' '--'",
                    DesktopExecTemplate.expandArguments(launch.exec, DesktopLaunchArguments.empty(), "Work", "", ""));
        }
    }

    @Test public void graphicsGetsKeyboardFromItsStoreAndRetainsFileIdentity() {
        var env = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.MANAGED_GUEST, "/library/instances/id", DesktopExecBackend.SHELL, "");
        for (var protocol : GraphicalProtocol.values()) {
            var recipe = LinuxLaunchRecipe.build("Editor", env, "mousepad", "", "root", LinuxLaunchRecipe.Presentation.APPLICATION, protocol);
            assertEquals("guest:/library/instances/id", recipe.graphics.keyboardDirectory());
            assertEquals(GraphicalConnectionMode.ROUTED, recipe.graphics.connectionMode());
            assertTrue(recipe.exec.contains("libmagicdesk_guest_files.so"));
            assertTrue(recipe.exec.contains("MAGICDESK_GUEST_FILES_SOCKET"));
            assertFalse(recipe.exec.contains("proot"));
        }
        assertThrows(IllegalArgumentException.class, () -> HostedKeyboardSource.parse("guest:relative"));
    }

    @Test public void usbSelectionIsEitherAllAuthorizedOrSpecificModels() {
        var selected = new java.util.HashSet<String>();
        UsbSettings.select(selected, "*", true);
        UsbSettings.select(selected, "8564:4000", true);
        assertEquals(java.util.Set.of("8564:4000"), selected);
        UsbSettings.select(selected, "1234:5678", true);
        assertEquals(2, selected.size());
        UsbSettings.select(selected, "*", true);
        assertEquals(java.util.Set.of("*"), selected);
        UsbSettings.select(selected, "*", false);
        assertTrue(selected.isEmpty());
    }

    @Test public void standaloneUsbEndpointIsPassedExactlyOnceWithoutChangingTheAccount() {
        var entry = new GuestEnvironmentCatalog.Entry("guest", "id", "src", "/my store", DesktopExecBackend.TERMUX);
        var account = new GuestEnvironmentCatalog.Account(entry, "alice");
        for (boolean boot : new boolean[]{false,true}) {
            String plain = account.login(boot);
            String attached = account.login(boot, "endpoint 1");
            assertFalse(plain.contains("--usb-provider"));
            String option = " --usb-provider 'endpoint 1'";
            assertTrue(attached.contains(option));
            assertEquals(attached.indexOf(option), attached.lastIndexOf(option));
            assertEquals(plain, attached.replace(option, ""));
            assertEquals(plain, account.login(boot));
        }
        assertFalse(account.exec("probe").contains("--usb-provider"));
    }

    @Test public void pickerGroupsLiveOwnersStablyAcrossExecutorsWithoutChangingIdentity() throws Exception {
        String json = """
                [{"name":"a","source":"","store":"/a","id":"2178931c-dffa-4b0e-86cc-55a672dc7196","activeLaunches":0},
                 {"name":"b","source":"","store":"/b","id":"2178931c-dffa-4b0e-86cc-55a672dc7197","activeLaunches":1},
                 {"name":"c","source":"","store":"/c","id":"2178931c-dffa-4b0e-86cc-55a672dc7198","activeLaunches":null}]
                """;
        var active = new java.util.HashMap<GuestEnvironmentCatalog.Entry, Integer>();
        var app = GuestEnvironmentCatalog.parse(json, DesktopExecBackend.APP, active);
        var shell = GuestEnvironmentCatalog.parse(json.replace(":0}", ":4}"), DesktopExecBackend.SHELL, active);
        var termux = GuestEnvironmentCatalog.parse(json.replace(",\"activeLaunches\":1", ""),
                DesktopExecBackend.TERMUX, active);
        var entries = new java.util.ArrayList<>(app);
        entries.addAll(shell);
        entries.addAll(termux);
        var snapshot = new GuestEnvironmentCatalog.Snapshot(entries, active);
        active.clear();
        entries.clear();
        assertEquals(List.of(app.get(1), shell.get(0), shell.get(1), app.get(0), app.get(2),
                shell.get(2), termux.get(0), termux.get(1), termux.get(2)), snapshot.entries());
        assertEquals(java.util.Map.of(app.get(1), 1, shell.get(0), 4, shell.get(1), 1), snapshot.active());
        assertEquals(GuestEnvironmentCatalog.parse(json, DesktopExecBackend.APP), app);
    }

    @Test public void termuxShrootUsesStandaloneCliWithoutChangingExecutorOrSelectingByName() throws Exception {
        var backend = DesktopExecBackend.TERMUX;
        var root = "/termux/store with spaces";
        var entry = GuestEnvironmentCatalog.parse(new org.json.JSONArray().put(new org.json.JSONObject()
                .put("name", "debian").put("source", "debian:stable").put("store", root)
                .put("id", "2178931c-dffa-4b0e-86cc-55a672dc7196")).toString(), backend).get(0);
        assertEquals(backend, entry.backend());
        var account = new GuestEnvironmentCatalog.Account(entry, "");
        assertEquals("'shroot' 'login' '/termux/store with spaces'", account.login(false));
        assertEquals("'shroot' 'stop' '/termux/store with spaces' 'token'", GuestEnvironmentCatalog.storeCommand(entry, "stop", "token"));
        var env = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.MANAGED_GUEST, root, backend, "");
        var recipe = LinuxLaunchRecipe.build("Debian", env, "", "", "", LinuxLaunchRecipe.Presentation.TERMINAL);
        assertEquals(backend, recipe.execBackend);
        assertEquals(account.login(false) + " '--'",
                DesktopExecTemplate.expandArguments(recipe.exec, DesktopLaunchArguments.empty(), "Debian", "", ""));
        assertTrue(LinuxEnvironmentPicker.methods(backend, false).containsAll(
                List.of(LinuxLaunchRecipe.Kind.PROOT, LinuxLaunchRecipe.Kind.MANAGED_GUEST)));
        assertFalse(LinuxEnvironmentPicker.methods(backend, true).contains(LinuxLaunchRecipe.Kind.MANAGED_GUEST));
    }
}
