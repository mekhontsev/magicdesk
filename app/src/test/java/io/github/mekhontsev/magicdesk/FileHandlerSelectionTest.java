package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public final class FileHandlerSelectionTest {
    @Test public void onlyTheResolvedProfileDefaultCanSkipTheChooser() throws Exception {
        RuntimeSourceFixture.verify("""
                record ComponentName(String pkg, String activity) {
                    static ComponentName unflattenFromString(String value) { return new ComponentName(value, "View"); }
                }
                static class Intent { String getType(){return "text/plain";} String getDataString(){return "content://sample";} }
                static class ActivityInfo { String packageName, name = "View"; }
                static class ResolveInfo { ActivityInfo activityInfo = new ActivityInfo(); }
                static class PackageManager {
                    static final int MATCH_DEFAULT_ONLY=1;
                    static class ResolveInfoFlags { static int of(int flags){return flags;} }
                    ResolveInfo result = new ResolveInfo();
                    ResolveInfo resolveActivity(Intent source, int flags){return result;}
                }
                static class Target { ComponentName component = new ComponentName("editor", "View"); }
                static class ShellAccess {
                    static String getSelectedFileHandler(String type, String uri) throws IOException { return "editor"; }
                }
                public static void verify() {
                    var pm = new PackageManager(); var source = new Intent(); var app = new Target();
                    pm.result.activityInfo.packageName = "android";
                    check(preferredTarget(pm, source, List.of(app)) == null, "last choice became a default");
                    pm.result.activityInfo.packageName = "editor";
                    check(preferredTarget(pm, source, List.of(app)) == app, "profile default was ignored");
                }
                """ + RuntimeSourceFixture.methods("FileHandlerRepository", "preferredTarget"));
    }

    @Test public void preferredWriteBelongsToTheCallingProfile() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Binder { static int getCallingUid(){return 1010648;} }
                static class UserHandle { static int getUserHandleForUid(int uid){return uid / 100000;} }
                static class FrameworkUserApi { static int userId(int user){return user;} }
                static class PreferredFileHandlerCommand {
                    static int received = -1;
                    static void set(String mime, String[] candidates, String selected, int match) { received = 0; }
                    static void set(String mime, String[] candidates, String selected, int match, int user) { received = user; }
                }
                public static void verify() {
                    new Fixture().setPreferredFileHandler("text/plain", new String[]{"editor/View"}, "editor/View", 1);
                    check(PreferredFileHandlerCommand.received == 10, "wrote the shell profile instead of the caller's");
                }
                """ + RuntimeSourceFixture.methods("ShellCommandService", "setPreferredFileHandler"));
    }

    @Test public void commandHandlersNameTheActualExecutor() {
        assertEquals(R.string.console_app_title, FileHandlerRepository.commandLabel(DesktopExecBackend.APP));
        assertEquals(R.string.file_manager_shell_command, FileHandlerRepository.commandLabel(DesktopExecBackend.SHELL));
        assertEquals(R.string.file_manager_termux_command, FileHandlerRepository.commandLabel(DesktopExecBackend.TERMUX));
    }

    @Test
    public void preferredHandlerWinsWithoutShowingChooser() {
        final var first = target("First");
        final var preferred = target("Preferred");
        final var selection = new FileHandlerRepository.Selection(
                List.of(first, preferred), preferred);

        assertSame(preferred, selection.directTarget(false));
        assertNull(selection.directTarget(true));
    }

    @Test
    public void soleHandlerLaunchesDirectlyUnlessUserRequestedOpenWith() {
        final var only = target("Only");
        final var selection = new FileHandlerRepository.Selection(List.of(only), null);

        assertSame(only, selection.directTarget(false));
        assertNull(selection.directTarget(true));
    }

    @Test
    public void ambiguousHandlersRequireChoice() {
        final var selection = new FileHandlerRepository.Selection(
                List.of(target("One"), target("Two")), null);

        assertNull(selection.directTarget(false));
    }

    @Test
    public void emptySelectionHasNoLaunchTarget() {
        final var selection = new FileHandlerRepository.Selection(List.of(), null);

        assertNull(selection.directTarget(false));
        assertNull(selection.directTarget(true));
    }

    @Test
    public void publishedSelectionDoesNotChangeWithDiscoveryList() {
        final var only = target("Only");
        final var targets = new ArrayList<>(List.of(only));
        final var selection = new FileHandlerRepository.Selection(targets, null);
        targets.add(target("Later"));

        assertEquals(1, selection.targets.size());
        assertSame(only, selection.directTarget(false));
        assertThrows(UnsupportedOperationException.class, selection.targets::clear);
    }

    private static FileHandlerRepository.Target target(final String name) {
        final var shortcut = new DesktopApplicationShortcut(name, "", "viewer %f",
                null, "", DesktopLaunchMode.AUTO, false, DesktopExecBackend.SHELL, false);
        final var entry = new DesktopApplicationRepository.Entry(
                shortcut, "/desktop/" + name + ".desktop", null);
        return new FileHandlerRepository.Target(null, entry, name, "Shell", null, 0);
    }
}
